package j3.git

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** What one git command answered. [stdout] is kept as bytes because file contents and NUL-separated lists come through it. */
internal class GitRun(
  val ok: Boolean, val stdout: ByteArray, val errors: String,
  /** The exit code of the command; null when it did not end by itself, or its output or its errors were not read to their end. */
  val exit: Int? = null,
  /** Whether the output was cut at its limit, which [runProcess] was asked to do with `cutAtLimit`: [stdout] then is its start. */
  val cut: Boolean = false,
) {
  val output: String get() = stdout.decodeToString().trim()

  /** A NUL-separated answer (the `-z` forms), which is the only way paths with odd characters come through unchanged. */
  fun fields(): List<String> = stdout.decodeToString().split('\u0000').filter { it.isNotEmpty() }

  /** The fields of a NUL-separated answer as git wrote them: a path is bytes, and not every path is text. */
  fun rawFields(): List<ByteArray> {
    val fields = ArrayList<ByteArray>()
    var from = 0
    for (at in 0..stdout.size) {
      if (at < stdout.size && stdout[at] != 0.toByte()) continue
      if (at > from) fields += stdout.copyOfRange(from, at)
      from = at + 1
    }
    return fields
  }

  /** The last line of what went wrong, for showing to the user. */
  fun reason(): String = (errors.lines() + output.lines()).lastOrNull { it.isNotBlank() }?.removePrefix("fatal: ")?.removePrefix("error: ") ?: "git failed."
}

/**
 * The bytes of [bytes] from [from] on as text; null when they are not valid UTF-8. Text made from such bytes anyway
 * names no file, or another file: two names can become one.
 */
internal fun textOrNull(bytes: ByteArray, from: Int = 0): String? = try {
  Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
    .decode(java.nio.ByteBuffer.wrap(bytes, from, bytes.size - from)).toString()
}
catch (_: java.nio.charset.CharacterCodingException) {
  null
}

/** git is not installed, or could not be started. */
internal class GitUnavailable : Exception("git was not found.")

private const val GIT_TIMEOUT_SECONDS = 60L

/** The most a git command may print. A command that prints more is stopped, and counts as failed. */
internal const val GIT_MAX_OUTPUT_BYTES = 8 * 1024 * 1024

private class Gate {
  val lock = java.util.concurrent.locks.ReentrantLock()
  var users = 0
}

private val gates = HashMap<String, Gate>()

/**
 * Runs [block] while no other [block] given for the same [dir] runs. Whoever reads a thread's folder with git goes
 * through here, so the panel, the counts and the diff never run git on one folder at the same time. The same caller
 * may ask again inside its turn. A caller that is interrupted while it waits does not run.
 */
internal fun <T> oneGitAtATime(dir: String, block: () -> T): T {
  // One folder has one turn, however its path is written.
  val folder = try { j3.pathForm(Path.of(dir).toRealPath().toString()) } catch (_: Exception) { dir }
  val gate = synchronized(gates) { gates.getOrPut(folder) { Gate() }.also { it.users++ } }
  try {
    gate.lock.lockInterruptibly()
    try {
      return block()
    }
    finally {
      gate.lock.unlock()
    }
  }
  finally {
    synchronized(gates) { if (--gate.users == 0) gates.remove(folder) }
  }
}

/**
 * Runs a git command in [dir]. The caller must already know that [dir] is the top of a checkout: git happily answers
 * for whatever repository surrounds a folder, which is how a command meant for one repository ends up acting on another.
 *
 * A command that prints more than [maxOutputBytes] is stopped and counts as failed: no caller gets a part of an
 * answer. Each command waits for the folder's turn ([oneGitAtATime]): no two git commands of j3 run in one folder at once.
 *
 * `GIT_OPTIONAL_LOCKS=0`: commands that only read (`status`, `diff`) otherwise refresh the index and take its lock
 * while they do. An agent runs git in the same repository at the same time, and one of the two would fail with
 * "Unable to create index.lock".
 */
internal fun runGit(
  dir: String, vararg args: String, timeoutSeconds: Long = GIT_TIMEOUT_SECONDS, extraEnvironment: Map<String, String> = emptyMap(),
  maxOutputBytes: Int = GIT_MAX_OUTPUT_BYTES,
  /** Variables the command must not get from this process. */
  unset: Set<String> = emptySet(),
  /** What the command reads as its input; null for none. */
  stdin: ByteArray? = null,
  /** A file that gets what the command prints, of any size. The answer's [GitRun.stdout] is then empty. */
  stdoutTo: Path? = null,
  /** The command may start no process ([startsNothing]). */
  alone: Boolean = false,
  /** For such a command: the folder that its git must not be a file of ([displayGit]). */
  folder: String = dir,
  /** For a command that writes: how long it gets to end by itself when it is stopped ([runProcess]). */
  gentleStopMs: Long = 0,
): GitRun = oneGitAtATime(dir) {
  runProcess(
    dir, listOf("git") + args, timeoutSeconds, mapOf("GIT_TERMINAL_PROMPT" to "0", "GIT_OPTIONAL_LOCKS" to "0") + extraEnvironment, maxOutputBytes, unset,
    stdin = stdin, stdoutTo = stdoutTo, alone = alone, folder = folder, gentleStopMs = gentleStopMs,
  )
}

/** The names of the filters in a list of git configuration keys: `filter.<name>.<setting>`. */
internal fun filterNamesIn(keys: List<String>): Set<String> =
  keys.mapNotNull { key -> key.removePrefix("filter.").takeIf { it != key && '.' in it }?.substringBeforeLast('.')?.takeIf { it.isNotEmpty() } }.toSet()

/** The settings that switch every filter in [names] off: a file is then taken as it is, and no command converts it. */
internal fun filtersOff(names: Set<String>): List<Pair<String, String>> =
  names.sorted().flatMap { name -> listOf("smudge" to "", "process" to "", "clean" to "", "required" to "false").map { (setting, value) -> "filter.$name.$setting" to value } }

/** A seam for tests: lists the filters of a folder in place of j3, with the listing of j3 to call. */
@Volatile
internal var listingFilters: ((dir: String, list: () -> GitRun) -> GitRun)? = null

/**
 * Whether a command that only shows something is kept from starting a process on this system. Where it is, no
 * filter, hook or other program runs, whatever the repository names and whenever it was written there.
 */
internal fun startsNothing(): Boolean = ALONE_HERE && aloneLauncherNow() != null

/**
 * Whether this is a system where a command can be kept from starting a process. Only macOS: there the limit counts
 * processes. Linux counts threads too, and git starts threads. On another system a command that only shows
 * something runs without the limit.
 */
private val ALONE_HERE = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)

/** A seam for tests: told each command just before it is started, with the folder it runs in and the environment it gets. */
@Volatile
internal var processStarting: ((dir: String, command: List<String>, environment: Map<String, String>) -> Unit)? = null

/** A seam for tests: the launcher counts as one that could not be made. */
@Volatile
internal var noAloneLauncher = false

/**
 * What a command that only shows something answers when it is not run: the limit should hold and could not be set,
 * or the only git on the search path is a file of the folder the command looks at.
 */
internal const val NOT_ALONE = "j3 could not keep git from starting a program here, so it did not run git."

@Volatile
private var aloneLauncherMade: List<String>? = null

/**
 * What a command is started through so that it can start no process; null when that could not be done. The shell
 * sets the number of processes the user may have to zero for itself and becomes the command. The system then
 * refuses every process the command asks for. The command cannot raise the number again.
 *
 * The user `root` has no such limit: [aloneLauncher] finds that out and gives null. A launcher that could not be
 * made is tried again the next time.
 */
private fun aloneLauncherNow(): List<String>? {
  if (noAloneLauncher) return null
  aloneLauncherMade?.let { return it }
  return synchronized(ALONE_LOCK) { aloneLauncherMade ?: aloneLauncher(Path.of("/bin/sh"), Path.of("/usr/bin/perl")).also { aloneLauncherMade = it } }
}

private val ALONE_LOCK = Any()

/** The launcher that [sh] makes, when a command started through it runs and can start nothing; null otherwise. [perl] is the command it is tried with. */
internal fun aloneLauncher(sh: Path, perl: Path): List<String>? {
  if (!Files.isExecutable(sh) || !Files.isExecutable(perl)) return null
  // A command that is not there is told apart from one that failed, as for the group launcher.
  val script = "command -v \"\$1\" >/dev/null 2>&1 || { echo '$NOT_STARTED' >&2; exit $NOT_STARTED_EXIT; }; ulimit -u 0 || exit $NO_LIMIT_EXIT; exec \"\$@\""
  val launcher = listOf(sh.toString(), "-c", script, "sh")
  // With a time limit for the command and for what it prints.
  fun says(command: List<String>): String? = try {
    runProcess("/", launcher + command, PROBE_SECONDS, maxOutputBytes = 1024).takeIf { it.ok }?.output
  }
  catch (_: GitUnavailable) {
    null
  }
  // The command itself runs, and a process it asks for is refused.
  val asks = "my \$child = fork(); if (!defined \$child) { print 'refused' } elsif (\$child) { waitpid(\$child, 0); print 'started' }"
  return launcher.takeIf { says(listOf(perl.toString(), "-e", "print 'ran'")) == "ran" && says(listOf(perl.toString(), "-e", asks)) == "refused" }
}

private const val PROBE_SECONDS = 10L

/** The program at `/usr/bin/git` on macOS: it finds the developer tools and becomes their git. To find them it may start a program. */
private val GIT_SHIM = Path.of("/usr/bin/git")

private val GIT_NAMES = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) listOf("git.exe", "git") else listOf("git")

/** A seam for tests: the search path that git is looked for on, in place of the one of this process. */
@Volatile
internal var searchPathForGit: String? = null

/**
 * A `git` of the search path. [written] is its path as the search path names it, and [real] the same with every
 * link followed and no step back in it. [links] has the folders that the way from the one to the other leaves: the
 * folder of each link, and the folder that each `..` steps back from, with every link followed.
 * [from]: the system's own git of the search path that this git stands for.
 */
private class GitOnPath(val written: Path, val real: Path, val links: List<Path>, val from: GitOnPath? = null)

/** More links than this on one way lead round in a circle. */
private const val MAX_LINKS = 40

/**
 * Where [written] leads, one name at a time: the file, and each folder that the way left through a link or a step
 * back. Null when it leads to no file.
 */
private fun followed(written: Path): GitOnPath? {
  val links = ArrayList<Path>()
  var at = written.root ?: return null
  val names = ArrayDeque(written.toList())
  while (names.isNotEmpty()) {
    val name = names.removeFirst()
    if (name.toString() == ".") continue
    if (name.toString() == "..") {
      // Whoever owns the folder that is stepped back from can make it a link, and the step then leads elsewhere.
      links.add(at.toRealPath())
      at = at.parent ?: at
      continue
    }
    val next = at.resolve(name)
    if (!j3.disk.isLink(next)) {
      at = next
      continue
    }
    if (links.size >= MAX_LINKS) return null
    // No link is left in [at]: this only gives it the letters the disk has.
    links.add(at.toRealPath())
    val place = j3.disk.placeOfLink(next)
    if (place == null) {
      at = next
      continue
    }
    place.root?.let { at = it }
    names.addAll(0, place.toList())
  }
  return GitOnPath(written, at.toRealPath(), links)
}

/** Every git of [searchPath], first to last. [unsure]: the search path has an entry that is not a whole path, and what lies there is not known. */
private class GitsOnPath(val searchPath: String?, val xcrun: Path, val gits: List<GitOnPath>, val unsure: Boolean)

/** What was last found on a search path. */
@Volatile
private var gitsFound: GitsOnPath? = null

/** The git that [GIT_SHIM] becomes, as [xcrun] names it; null when it cannot be told. */
private fun toolsGit(xcrun: Path): Path? {
  if (!Files.isExecutable(xcrun)) return null
  return try {
    runProcess("/", listOf(xcrun.toString(), "-f", "git"), 30, maxOutputBytes = 4096).takeIf { it.ok }?.output?.takeIf { it.startsWith("/") }?.let { Path.of(it) }?.takeIf { Files.isExecutable(it) }
  }
  catch (_: GitUnavailable) {
    null
  }
  catch (_: java.nio.file.InvalidPathException) {
    null
  }
}

private fun gitOnPath(written: Path): GitOnPath? {
  if (!Files.isExecutable(written) || Files.isDirectory(written)) return null
  return try {
    followed(written)
  }
  catch (_: IOException) {
    null
  }
}

/**
 * The gits of [searchPath]. Only an entry that is a whole path counts: any other entry names a folder by where the
 * command runs. The system's own git of macOS ([GIT_SHIM]) is listed as the git it becomes, when [xcrun] can say
 * which that is: under the limit the shim could not look for it.
 *
 * What was found is kept for as long as the search path is the same and each git leads to the same file through
 * the same links. A git that comes to lie earlier on the search path is found when one of these changes.
 */
private fun gitsOnPath(searchPath: String?, xcrun: Path, home: String = System.getProperty("user.home")): GitsOnPath {
  // Kept only while each git still leads to the file it led to, the same way: a link can be given another place.
  fun asFound(git: GitOnPath): Boolean = Files.isExecutable(git.real) && (git.from == null || asFound(git.from)) &&
                                         try { followed(git.written)?.let { it.real == git.real && it.links == git.links } == true } catch (_: IOException) { false }
  gitsFound?.let { kept -> if (kept.searchPath == searchPath && kept.xcrun == xcrun && kept.gits.isNotEmpty() && kept.gits.all(::asFound)) return kept }
  val entries = if (searchPath.isNullOrEmpty()) emptyList() else searchPath.split(java.io.File.pathSeparatorChar)
  val shim = try { GIT_SHIM.toRealPath() } catch (_: IOException) { null }
  val gits = ArrayList<GitOnPath>()
  var unsure = false
  // A shim whose git could not be told is asked about again the next time.
  var keep = true
  for (entry in entries) {
    val folder = try { Path.of(entry) } catch (_: java.nio.file.InvalidPathException) { continue }
    if (entry.isEmpty() || !folder.isAbsolute) {
      unsure = true
      continue
    }
    // A network volume or a guarded folder of the home folder: macOS would ask to let j3 in. Decided before any read.
    if (j3.agents.skippedPathEntry(entry, home)) continue
    val git = GIT_NAMES.firstNotNullOfOrNull { gitOnPath(folder.resolve(it)) } ?: continue
    val tools = if (git.real == shim) toolsGit(xcrun)?.let { gitOnPath(it) } else null
    if (git.real == shim && tools == null) keep = false
    gits += tools?.let { GitOnPath(it.written, it.real, it.links, from = git) } ?: git
  }
  return GitsOnPath(searchPath, xcrun, gits, unsure).also { if (keep) gitsFound = it }
}

/** The git for a command that only shows something. [path] is null when there is none. [refused]: a git was passed over, or may have been. */
internal class DisplayGit(val path: String?, val refused: Boolean)

/**
 * The git that a command which only shows something in [dir] is started as: always a whole path, and never a file
 * of [dir]. It is the first git of [searchPath] that does not lie in [dir], with links followed on both sides. A
 * repository can hold a file called `git`, and a search path can name the folder a command runs in: looking at a
 * folder must not run that file.
 *
 * A git that is reached through a link of [dir], or by a step back from a folder of [dir], is passed over too:
 * [dir] can give that link or folder another place at any time.
 *
 * The path is always the one with every link followed and no step back in it. That is the file that was checked:
 * the path the search path names can lead elsewhere a moment later.
 */
internal fun displayGit(
  dir: String, searchPath: String? = searchPathForGit ?: System.getenv("PATH"), xcrun: Path = Path.of("/usr/bin/xcrun"), home: String = System.getProperty("user.home"),
): DisplayGit {
  val work = try { Path.of(dir).toRealPath() } catch (_: Exception) { return DisplayGit(null, true) }
  val found = gitsOnPath(searchPath, xcrun, home)
  var refused = found.unsure
  for (git in found.gits) {
    if (git.real.startsWith(work) || (git.links + git.from?.links.orEmpty()).any { it.startsWith(work) }) {
      refused = true
      continue
    }
    return DisplayGit(git.real.toString(), false)
  }
  return DisplayGit(null, refused)
}

/**
 * [command] as a command that only shows something in [dir] is started: git by a whole path ([displayGit]), and
 * on macOS so that it can start no process. Null when the command is not run: the limit should hold and could not
 * be set, or the only git there is was passed over. Fails with [GitUnavailable] when there is no git.
 */
private fun aloneCommand(dir: String, command: List<String>): List<String>? {
  val launcher = if (ALONE_HERE) aloneLauncherNow() ?: return null else emptyList()
  if (command.firstOrNull() != "git") return launcher + command
  val git = displayGit(dir)
  return launcher + (git.path ?: if (git.refused) return null else throw GitUnavailable()) + command.drop(1)
}

/** The shell could not set the limit: the command was not started. */
private const val NO_LIMIT_EXIT = 125

/** Variables a command that only shows something does not get: they bring settings or a program of their own. */
private val SHOW_UNSET = setOf("GIT_CONFIG_PARAMETERS", "GIT_CONFIG", "GIT_EXTERNAL_DIFF")

/**
 * The settings, as environment, for a git command in [dir] that only shows something: no file-system monitor, no
 * hooks, no fetch of what the repository lacks, and every filter that is configured switched off. A repository or the user's configuration can name a
 * program for each of these, and looking at a folder must not run it. Null when git could not list the filters:
 * the command is then not run.
 *
 * The filters are listed and then switched off by name. git has no setting that switches off a filter it was not
 * told the name of. A filter that is written into the settings after the listing is not switched off: it is
 * not started all the same, because the command can start no process ([startsNothing]). git then takes the file
 * as it is, or fails when the filter says it must not fail. On macOS a command that cannot be kept from starting a
 * process is not run ([NOT_ALONE]).
 */
private fun showSettings(dir: String, environment: Map<String, String>, folder: String = dir): Map<String, String>? {
  fun list() = runGit(dir, "config", "--name-only", "--list", "-z", extraEnvironment = environment - "GIT_CONFIG_COUNT", unset = SHOW_UNSET, alone = true, folder = folder)
  val keys = listingFilters?.invoke(dir, ::list) ?: list()
  if (!keys.ok) return null
  val pairs = listOf("core.fsmonitor" to "false", "core.hooksPath" to "/dev/null") + filtersOff(filterNamesIn(keys.fields()))
  val settings = HashMap<String, String>()
  // Nothing is fetched: a repository can say that what it lacks comes from a remote, and reaching one runs a program.
  settings["GIT_NO_LAZY_FETCH"] = "1"
  settings["GIT_ALLOW_PROTOCOL"] = "none"
  settings["GIT_CONFIG_COUNT"] = pairs.size.toString()
  pairs.forEachIndexed { index, (key, value) ->
    settings["GIT_CONFIG_KEY_$index"] = key
    settings["GIT_CONFIG_VALUE_$index"] = value
  }
  return settings
}

/**
 * Runs a git command in [dir] that only reads, to show something or to decide something. Unlike [runGit] it runs
 * nothing that the repository or the user's configuration names ([showSettings]), and it can start no process
 * ([startsNothing]). A `diff` or a `show` among
 * these also needs `--no-ext-diff` and `--no-textconv` from its caller. What the user asks git to do (a worktree, a
 * push) goes through [runGit] or [runProcess], with the user's configuration.
 */
internal fun showGit(
  dir: String, vararg args: String, extraEnvironment: Map<String, String> = emptyMap(), maxOutputBytes: Int = GIT_MAX_OUTPUT_BYTES,
  /** What the command reads as its input; null for none. */
  stdin: ByteArray? = null,
  /**
   * The folder that the git of this command must not be a file of ([displayGit]). For a command in a folder inside
   * a work folder, such as a submodule, it is the work folder: a file of the work folder must not run as git there either.
   */
  folder: String = dir,
  /**
   * The turn that the command is a part of ([gitTurn]). The command uses the settings that the turn listed when
   * [GitTurn.covers] says so. Otherwise it lists the settings itself.
   */
  turn: GitTurn? = null,
): GitRun = oneGitAtATime(dir) {
  if (ALONE_HERE && aloneLauncherNow() == null) return@oneGitAtATime GitRun(false, ByteArray(0), NOT_ALONE)
  // Said here: the listing of the settings below would fail for the same reason, and say less.
  if (displayGit(folder).let { it.path == null && it.refused }) return@oneGitAtATime GitRun(false, ByteArray(0), NOT_ALONE)
  val inTurn = turn?.takeIf { it.covers(dir, folder, extraEnvironment) }
  val listed = if (inTurn != null) inTurn.settings() else showSettings(dir, extraEnvironment, folder)
  val settings = listed ?: return@oneGitAtATime GitRun(false, ByteArray(0), "git could not list its settings.")
  runGit(dir, *args, extraEnvironment = extraEnvironment + settings, maxOutputBytes = maxOutputBytes, unset = SHOW_UNSET, stdin = stdin, alone = true, folder = folder)
}

/**
 * One short read of [folder] with git, made by [gitTurn]. The turn holds the turn of the folder ([oneGitAtATime])
 * for its whole length, so no other git command of j3 runs in the folder while it is open. The turn lists the
 * filters at most once ([showSettings]), and asks once whether [folder] is the top of a checkout. Nothing of a turn is
 * kept after it: the next turn lists the filters again, and an answer asked of a turn that is over is an error.
 *
 * The turn holds off only the git commands of j3. Another program can write a filter into the settings while the
 * turn is open, and the filters of the turn do not name it. So the commands of a turn use its filters only where
 * a command can start no process ([startsNothing]). Elsewhere each command lists the filters itself.
 */
internal class GitTurn(val folder: String) {
  /** True while [gitTurn] runs the work of this turn. */
  @Volatile
  internal var open = false

  private var listed: Map<String, String>? = null

  private var asked = false
  private var top: String? = null

  /**
   * Whether a [showGit] command in [dir] can use the settings of this turn: the turn is open, the command runs in
   * [folder] with no settings of its own, and it can start no process ([contained]).
   */
  internal fun covers(dir: String, folder: String, extraEnvironment: Map<String, String>, contained: Boolean = startsNothing()): Boolean =
    open && contained && dir == this.folder && folder == this.folder && extraEnvironment.isEmpty()

  /** The settings of [showSettings] for [folder], listed at the first command of the turn. A listing that failed is tried again. */
  internal fun settings(): Map<String, String>? {
    checkOpen()
    return listed ?: showSettings(folder, emptyMap()).also { listed = it }
  }

  private fun checkOpen() = check(open) { "git turn used after it ended" }

  /**
   * The top folder of the checkout around [folder], as git says it. Null when git does not say. Asked once in the
   * turn. Fails with [GitUnavailable] when there is no git.
   */
  val topLevel: String?
    get() {
      checkOpen()
      if (!asked) {
        top = showGit(folder, "rev-parse", "--show-toplevel", turn = this).takeIf { it.ok }?.output?.takeIf { it.isNotEmpty() }
        asked = true
      }
      return top
    }

  /**
   * True when [folder] is the top folder of a git checkout. A folder inside a repository does not count: git would
   * answer for the repository around it. False also when there is no git.
   */
  val isRepository: Boolean
    get() {
      checkOpen()
      return repository ?: isTop().also { repository = it }
    }

  private var repository: Boolean? = null

  private fun isTop(): Boolean {
    val path = Path.of(folder)
    if (!Files.isDirectory(path)) return false
    val top = try { topLevel } catch (_: GitUnavailable) { null } ?: return false
    return try {
      Path.of(top).toRealPath() == path.toRealPath()
    }
    catch (_: IOException) {
      false
    }
  }
}

/**
 * Runs [work] in one [GitTurn] of [folder]. No other git command of j3 runs in [folder] until [work] ends. Give the
 * turn to each [showGit] of [work] in [folder]: the filters are then listed once for all of them, where
 * [GitTurn.covers] allows it.
 */
internal fun <T> gitTurn(folder: String, work: (GitTurn) -> T): T = oneGitAtATime(folder) {
  val turn = GitTurn(folder)
  turn.open = true
  try {
    work(turn)
  }
  finally {
    turn.open = false
  }
}

/**
 * Whether [name] is the plain name of a branch, by git's own rules for the name of a ref. Such a name cannot be read
 * as an option of a command or as an expression: it does not start with `-`, and it has no `..`, `~`, `^`, `:` or `@{`.
 */
internal fun isBranchName(name: String): Boolean {
  if (name.isEmpty() || name.length > MAX_BRANCH_NAME || name == "@") return false
  if (name.startsWith("-") || name.startsWith("/") || name.endsWith("/") || name.endsWith(".")) return false
  if (".." in name || "//" in name || "@{" in name) return false
  if (name.any { it.code < 0x20 || it.code == 0x7f || it in " ~^:?*[\\" }) return false
  return name.split('/').none { it.startsWith(".") || it.endsWith(".lock") }
}

/** The longest name of a branch that j3 gives to git. A file system holds no longer name of a file. */
private const val MAX_BRANCH_NAME = 250

/** [path] as git reads a path with any byte in it from a list of paths: in quotes, every odd byte as its number. */
internal fun gitQuoted(path: String): String {
  val out = StringBuilder("\"")
  for (byte in path.toByteArray()) {
    val code = byte.toInt() and 0xff
    if (code < 0x20 || code >= 0x7f || code == '"'.code || code == '\\'.code) out.append('\\').append(code.toString(8).padStart(3, '0')) else out.append(code.toChar())
  }
  return out.append('"').toString()
}

/**
 * Runs [command] and waits at most [timeoutSeconds]; a command that is still going then is killed and reported as
 * failed. When the calling thread is interrupted the command is killed and the interruption is passed on.
 */
internal fun runProcess(
  dir: String, command: List<String>, timeoutSeconds: Long, environment: Map<String, String> = emptyMap(), maxOutputBytes: Int = GIT_MAX_OUTPUT_BYTES,
  /** Variables the command must not get, whatever this process has and whatever [environment] says. */
  unset: Set<String> = emptySet(),
  /** How long the end of the output is waited for after the command ended. */
  readerWaitMs: Long = 10_000,
  /** What the command reads as its input; null for none. */
  stdin: ByteArray? = null,
  /** A file that gets what the command prints, of any size. The answer's [GitRun.stdout] is then empty. */
  stdoutTo: Path? = null,
  /** How long after its start the command is first asked what it started. Each later look comes after twice the time, up to [LOOK_MAX_MS]. */
  firstLookMs: Long = 5,
  /** The command may start no process, where the system can refuse that ([startsNothing]). */
  alone: Boolean = false,
  /** For such a command: the folder that its git must not be a file of ([displayGit]). */
  folder: String = dir,
  /**
   * How long a command that is stopped, by its time limit or by an interruption, gets to end by itself before it is
   * killed. A git that writes is asked to end first: it then removes the lock files it holds. Zero kills at once.
   */
  gentleStopMs: Long = 0,
  /** Told each piece of what the command writes to its error stream as it comes, on the thread that reads it. */
  onErrors: ((ByteArray, Int) -> Unit)? = null,
  /** An output over [maxOutputBytes] is cut there, at the end of a whole character, and the command is stopped: the run is [GitRun.cut], not failed. */
  cutAtLimit: Boolean = false,
): GitRun {
  run {
    val limited = alone && ALONE_HERE
    val started = if (alone) aloneCommand(folder, command) ?: return GitRun(false, ByteArray(0), NOT_ALONE) else command
    val builder = ProcessBuilder((GROUP_LAUNCHER ?: emptyList()) + started).directory(Path.of(dir).toFile())
    val grouped = GROUP_LAUNCHER != null
    // By its name: a path that is not of the default file system has no `toFile`, and a restore works with such paths in the app.
    if (stdoutTo != null) builder.redirectOutput(java.io.File(stdoutTo.toString()))
    builder.environment().putAll(environment)
    for (name in unset) builder.environment().remove(name)
    processStarting?.invoke(dir, command, builder.environment())
    val process = try {
      builder.start()
    }
    catch (_: IOException) {
      throw GitUnavailable()
    }
    // Asked now: a process that has ended does not say when it began.
    val family = Family(process, grouped, process.info().startInstant().orElse(null))
    // What the command started is asked for while it runs: once it has ended, nothing says whose a process is.
    fun waitAndLook(): Boolean {
      val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
      var pause = firstLookMs.coerceAtLeast(1)
      while (true) {
        val left = until - System.nanoTime()
        if (left <= 0) return false
        if (process.waitFor(minOf(TimeUnit.MILLISECONDS.toNanos(pause), left), TimeUnit.NANOSECONDS)) return true
        family.look()
        pause = minOf(pause * 2, LOOK_MAX_MS)
      }
    }
    if (stdin == null) process.outputStream.close()
    else {
      // Written on the side: a command that prints before it has read everything must not block the writer and itself.
      val writer = Thread({
        try {
          process.outputStream.use { it.write(stdin) }
        }
        catch (_: IOException) {
        }
      }, "j3-git-input")
      writer.isDaemon = true
      writer.start()
    }
    // Read on the side, so that the time limit below applies. No read waits: [pollPipe] reads what is there and sleeps between.
    // No more than the cap is kept: a command that prints more is stopped where it is.
    val kept = java.io.ByteArrayOutputStream()
    val overflow = java.util.concurrent.atomic.AtomicBoolean()
    val gaveUp = java.util.concurrent.atomic.AtomicBoolean()
    val reader = Thread({
      val chunk = ByteArray(64 * 1024)
      pollPipe(process, process.inputStream, gaveUp, chunk, { if (cutAtLimit) maxOutputBytes - kept.size() else chunk.size }) { read ->
        // A cut is made at the cap itself: no read asks for more than the room left.
        if (cutAtLimit && maxOutputBytes - kept.size() <= 0 || kept.size() + read > maxOutputBytes) {
          overflow.set(true)
          for (handle in family.members()) handle.destroyForcibly()
          false
        }
        else {
          kept.write(chunk, 0, read)
          true
        }
      }
    }, "j3-git-output")
    reader.isDaemon = true
    reader.start()
    // Errors are read on the side too. The start of them is kept; the rest is read and dropped, so the command never
    // waits for a reader and a command that complains without end costs no memory.
    val keptErrors = java.io.ByteArrayOutputStream()
    val errorReader = Thread({
      val chunk = ByteArray(8 * 1024)
      pollPipe(process, process.errorStream, gaveUp, chunk, { chunk.size }) { read ->
        val room = MAX_ERROR_BYTES - keptErrors.size()
        if (room > 0) keptErrors.write(chunk, 0, minOf(read, room))
        onErrors?.let { told -> try { told(chunk, read) } catch (_: Exception) {} }
        true
      }
    }, "j3-git-errors")
    errorReader.isDaemon = true
    errorReader.start()
    /** Asks the command and what it started to end, waits [gentleStopMs] for the command, and then kills what is left. */
    fun stop() {
      if (gentleStopMs > 0) {
        for (handle in family.members()) handle.destroy()
        // The wait is not cut short by the interruption that asked for the stop: the flag is put back after it.
        val interrupted = Thread.interrupted()
        try { process.waitFor(gentleStopMs, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        if (interrupted) Thread.currentThread().interrupt()
      }
      killAndWait(family)
    }
    /** Closes both streams of the command, so that a reader that something else holds open ends and does not stay as a thread. */
    fun closePipes() {
      gaveUp.set(true)
      try { process.inputStream.close() } catch (_: IOException) {}
      try { process.errorStream.close() } catch (_: IOException) {}
    }
    val finished = try {
      waitAndLook()
    }
    catch (e: InterruptedException) {
      // Whoever asked was told to stop: the command is not left running behind them.
      stop()
      closePipes()
      throw e
    }
    // Every wait below may be interrupted: the command is then stopped and the pipes are closed before the interruption goes on.
    try {
      if (!finished) {
        stop()
        reader.join(2_000)
        closePipes()
        return GitRun(false, ByteArray(0), "${command.take(2).joinToString(" ")} did not finish within $timeoutSeconds seconds.")
      }
      reader.join(readerWaitMs)
      if (overflow.get()) {
        killAndWait(family)
        closePipes()
        if (cutAtLimit) return GitRun(false, kept.toByteArray().let { it.copyOf(utf8Prefix(it, it.size)) }, "", null, cut = true)
        return GitRun(false, ByteArray(0), "${command.take(2).joinToString(" ")} printed more than ${maxOutputBytes / 1024} KB.")
      }
      // The command is over and the end of its output did not come: something it started holds the output open. What
      // was read may be a part of the answer, and a part is never given out as an answer. The command is its parent
      // no more: only what the command was seen to start while it ran is stopped. A process that was not seen then
      // cannot be told from a process of another program, and is left alone.
      if (reader.isAlive || family.held().any { it.pid() != process.pid() && it.isAlive }) {
        killAndWait(family)
        closePipes()
        return GitRun(false, ByteArray(0), "The output of ${command.take(2).joinToString(" ")} could not be read to its end. $LEFT_BEHIND")
      }
      val stdout = kept.toByteArray()
      errorReader.join(readerWaitMs)
      // Something that the command started holds its errors open: they are not known, and neither is how it ended.
      val unheard = errorReader.isAlive
      if (unheard) closePipes()
      val errors = if (unheard) "" else keptErrors.toString(Charsets.UTF_8).trim()
      if ((grouped || limited) && process.exitValue() == NOT_STARTED_EXIT && errors.endsWith(NOT_STARTED)) throw GitUnavailable()
      return GitRun(process.exitValue() == 0, stdout, errors, if (unheard) null else process.exitValue())
    }
    catch (e: InterruptedException) {
      stop()
      closePipes()
      throw e
    }
  }
}

/**
 * Reads [stream] of [process] without a read that waits. On Linux a read that waits on a pipe cannot be ended when
 * something that the command started holds the pipe open, and its thread would stay.
 *
 * Only what [java.io.InputStream.available] says is there is read, up to [room] bytes. [take] is told how many bytes
 * are in [chunk], and returns false to stop. At no room, [take] gets 0 and the reading ends. The reading also ends when
 * [gaveUp] is set, or when the command has ended and nothing more is there.
 */
private fun pollPipe(process: Process, stream: java.io.InputStream, gaveUp: java.util.concurrent.atomic.AtomicBoolean, chunk: ByteArray, room: () -> Int, take: (Int) -> Boolean) {
  var pause = 1L
  var settled = false
  try {
    while (!gaveUp.get()) {
      // At the cap no read is made and none waits: [take] is told of it with no bytes.
      if (room() <= 0) {
        take(0)
        return
      }
      val ready = stream.available()
      if (ready > 0) {
        val read = stream.read(chunk, 0, minOf(ready, chunk.size, room()))
        if (read < 0 || !take(read)) return
        pause = 1
        settled = false
        continue
      }
      if (!process.isAlive) {
        // The Java process class takes what is left in the pipe when the command ends: it is there a moment later.
        if (settled) return
        settled = true
        Thread.sleep(2)
        continue
      }
      Thread.sleep(pause)
      pause = minOf(pause * 2, 10)
    }
  }
  catch (_: IOException) {
  }
  catch (_: InterruptedException) {
  }
}

/** How many of the first [length] bytes of [bytes] end at the end of a whole UTF-8 character: a started character at the end is left out. */
private fun utf8Prefix(bytes: ByteArray, length: Int): Int {
  var start = length
  // The lead byte of the last character: at most three bytes back.
  while (start > 0 && length - start < 4 && (bytes[start - 1].toInt() and 0xC0) == 0x80) start--
  if (start == 0) return length
  val lead = bytes[start - 1].toInt() and 0xff
  val size = when {
    lead < 0x80 -> 1
    lead >= 0xF0 -> 4
    lead >= 0xE0 -> 3
    lead >= 0xC0 -> 2
    else -> 1
  }
  return if (length - (start - 1) < size) start - 1 else length
}

private const val MAX_ERROR_BYTES = 64 * 1024

private const val NOT_STARTED = "j3: the command could not be started"
private const val NOT_STARTED_EXIT = 127

/** Said when a command ended and something still held its output: j3 stops only what it saw the command start. */
internal const val LEFT_BEHIND = "A process that it started and that j3 did not see may still run."

private const val LOOK_MAX_MS = 200L

/**
 * What a command is started through, so that it leads a process group of its own; null where that cannot be done,
 * and the command is then started as it is. While the command runs, its group holds what it started, also a process
 * that is no longer its descendant.
 */
private val GROUP_LAUNCHER: List<String>? = groupLauncher(Path.of("/usr/bin/perl"), Path.of(PS))

/** [command] as it is started to lead a process group of its own, and whether it does: see [Family]. */
internal fun inOwnGroup(command: List<String>): Pair<List<String>, Boolean> = GROUP_LAUNCHER?.let { (it + command) to true } ?: (command to false)

/** How often the group of a stopped command is listed and what is in it killed, and how long each round waits for the ends. */
private const val GROUP_ROUNDS = 5
private const val GROUP_ROUND_MS = 400L

internal fun groupLauncher(perl: Path, ps: Path): List<String>? =
  if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true) || !Files.isExecutable(perl) || !Files.isExecutable(ps)) null
  else listOf(perl.toString(), "-e", "setpgrp(0,0); exec { \$ARGV[0] } @ARGV; print STDERR \"$NOT_STARTED\"; exit $NOT_STARTED_EXIT;", "--")

private const val PS = "/bin/ps"

private val PS_LIST = listOf(PS, "-A", "-o", "pid=,pgid=")

/** How long a listing of the processes may take. */
private const val PS_LIMIT_MS = 2_000L

/**
 * The ids of the processes whose group has the number [group], as [ps] lists them now. Null when the listing failed
 * or took longer than [PS_LIMIT_MS]: the lister is then stopped.
 */
internal fun pidsInGroup(group: Long, ps: List<String> = PS_LIST): Set<Long>? {
  val lister = try {
    ProcessBuilder(ps).redirectError(ProcessBuilder.Redirect.DISCARD).start()
  }
  catch (_: IOException) {
    return null
  }
  try {
    try { lister.outputStream.close() } catch (_: IOException) {}
    val text = java.util.concurrent.atomic.AtomicReference<String>()
    // Read on the side: a read here would have no time limit.
    val reader = Thread({
      try { text.set(lister.inputStream.bufferedReader().readText()) } catch (_: IOException) {}
    }, "j3-ps-output")
    reader.isDaemon = true
    reader.start()
    val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PS_LIMIT_MS)
    if (!lister.waitFor(PS_LIMIT_MS, TimeUnit.MILLISECONDS)) return null
    reader.join(maxOf(1, TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime())))
    val listed = text.get() ?: return null
    if (lister.exitValue() != 0) return null
    return listed.lines().mapNotNull { line ->
      val (pid, pgid) = line.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }.takeIf { it.size == 2 } ?: return@mapNotNull null
      pid.takeIf { pgid == group }
    }.toSet()
  }
  catch (e: InterruptedException) {
    Thread.currentThread().interrupt()
    return null
  }
  finally {
    lister.descendants().forEach { it.destroyForcibly() }
    lister.destroyForcibly()
    try { lister.inputStream.close() } catch (_: IOException) {}
  }
}

/**
 * How [Family.killGroup] ended: whether the group was listed as empty, and how many listed processes were left alone
 * and still run. [left] are the listed processes that were left alone. [whole]: the last listing was made, and
 * [left] has every process that it named.
 */
internal class GroupEnd(val empty: Boolean, val untied: Int, val left: List<ProcessHandle> = emptyList(), val whole: Boolean = false)

/** The time [Family.members] takes at most: it lists the group twice. */
internal const val MEMBERS_LIMIT_MS = 2 * PS_LIMIT_MS

/** The time [Family.killGroup] takes at most. */
internal const val GROUP_END_LIMIT_MS = GROUP_ROUNDS * (PS_LIMIT_MS + GROUP_ROUND_MS)

/** How far up from a process its parents are followed. */
private const val MAX_ANCESTORS = 64

/**
 * A command and what it was seen to start. A process counts as started by the command only when that was seen while
 * the command ran: it was a descendant of the command, or in the group the command leads ([grouped]). A handle
 * taken then is of that one process: it knows when the process began, and a later process with the same number
 * is not it. After the command has ended nothing is looked for: a number of a process or of a group can by then
 * belong to another program.
 */
internal open class Family(
  val process: Process, private val grouped: Boolean = false, private val began: java.time.Instant? = null,
  /** The command that lists every process with its group. */
  private val ps: List<String> = PS_LIST,
  /** The process that has a number now. For tests. */
  private val handleOf: (Long) -> ProcessHandle? = { ProcessHandle.of(it).orElse(null) },
  private val now: () -> java.time.Instant = java.time.Instant::now,
) {
  private val seen = LinkedHashSet<ProcessHandle>()

  /** The command leads a group that [killGroup] lists. */
  val leadsGroup: Boolean get() = grouped && began != null

  /**
   * The command still runs. Asked of the process and of the system: the process can say "running" for a moment
   * after the command has ended, and the system then says that the process of that number began at another time.
   */
  private fun runs(): Boolean = process.isAlive && process.toHandle().isAlive

  /** Notes what the command has started by now. Nothing is noted once the command has ended. */
  open fun look() {
    if (!runs()) return
    val found = ArrayList<ProcessHandle>()
    process.descendants().forEach { found += it }
    // The list was taken while the command ran: only then is it a list of what this command started.
    if (!runs()) return
    synchronized(seen) { seen += found }
  }

  /**
   * The processes of the group the command leads, itself left out. The group is listed twice with the command
   * running before, between and after: a process counts when both lists have it and it began no earlier than the
   * command. The number of a process that ended between the lists can pass to another program, and the second
   * list does not have that one.
   */
  private fun inGroup(): List<ProcessHandle> {
    if (!grouped || began == null || !runs()) return emptyList()
    val leader = process.pid()
    val first = pidsInGroup(leader, ps) ?: return emptyList()
    val handles = first.filter { it != leader }.mapNotNull { pid ->
      ProcessHandle.of(pid).orElse(null)?.takeIf { member -> member.info().startInstant().map { !it.isBefore(began) }.orElse(false) }
    }
    if (handles.isEmpty() || !runs()) return emptyList()
    val second = pidsInGroup(leader, ps) ?: return emptyList()
    if (!runs()) return emptyList()
    return handles.filter { it.pid() in second }
  }

  /**
   * Kills what is left of the group the command leads and what is tied to the command: also a process that was
   * started after the last look. For the end of a stop, when the command is gone or about to be.
   *
   * No signal goes to the group by its number, and a number alone ends no process: once the command has ended,
   * the number of a process or of the group can pass to another program. A listed process is killed only when both
   * hold. It began no earlier than the command and no later than the listing that named it. And it is tied to the
   * command: it, or a process above it, is the command or one that was seen while the command ran. Every other
   * process is left alone and counted. The rounds end at the first listing that is empty.
   */
  open fun killGroup(): GroupEnd {
    if (!grouped || began == null) return GroupEnd(false, 0)
    val leader = process.pid()
    val left = LinkedHashSet<ProcessHandle>()
    fun end(empty: Boolean, whole: Boolean = false) = GroupEnd(empty, left.count { it.isAlive }, ArrayList(left), whole)
    repeat(GROUP_ROUNDS) {
      val listed = pidsInGroup(leader, ps) ?: return end(false)
      val listedAt = now()
      if (listed.isEmpty()) return end(true)
      // One that ended since the list was made is nobody's by now.
      val handles = listed.mapNotNull(handleOf)
      val (own, other) = handles.partition { tied(it, began, listedAt) }
      left += other
      if (own.isEmpty() && other.isNotEmpty()) return end(false, whole = true)
      for (handle in own) handle.destroyForcibly()
      try {
        java.util.concurrent.CompletableFuture.allOf(*own.map { it.onExit() }.toTypedArray()).get(GROUP_ROUND_MS, TimeUnit.MILLISECONDS)
      }
      catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        return end(false)
      }
      catch (_: java.util.concurrent.TimeoutException) {
      }
      catch (_: java.util.concurrent.ExecutionException) {
      }
    }
    return end(false)
  }

  /**
   * What is listed under the command now, for a command that nothing watched while it ran: first the processes that
   * are the command's by the rule of [killGroup], then the rest, which nobody may end. A listing that failed part
   * way counts for what it named. Nothing is the command's when it is not known when the command began.
   */
  fun below(): Pair<List<ProcessHandle>, List<ProcessHandle>> {
    val found = ArrayList<ProcessHandle>()
    try { process.descendants().forEach { found += it } } catch (_: Exception) {}
    val listedAt = now()
    return found.partition { began != null && try { tied(it, began, listedAt) } catch (_: Exception) { false } }
  }

  /** Whether [handle], named by a listing made no later than [listedAt], is a process the command started. */
  private fun tied(handle: ProcessHandle, began: java.time.Instant, listedAt: java.time.Instant): Boolean {
    val start = handle.info().startInstant().orElse(null) ?: return false
    if (start.isBefore(began) || start.isAfter(listedAt)) return false
    val held = synchronized(seen) { HashSet(seen) }
    val command = process.toHandle()
    var at: ProcessHandle? = handle
    repeat(MAX_ANCESTORS) {
      val here = at ?: return false
      if (here == command || here in held) return true
      at = here.parent().orElse(null)
    }
    return false
  }

  /**
   * Notes what the processes seen so far have started by now. Also after the command has ended: a process under
   * one that was seen and still runs is the command's. Asked before such a process is killed: after that nothing
   * ties what it started to the command.
   */
  open fun lookUnder() {
    val held = synchronized(seen) { ArrayList(seen) }
    val found = ArrayList<ProcessHandle>()
    for (handle in held) {
      if (!handle.isAlive) continue
      val below = ArrayList<ProcessHandle>()
      handle.descendants().forEach { below += it }
      // The list was taken while the process ran: only then is it a list of what that process started.
      if (handle.isAlive) found += below
    }
    synchronized(seen) { seen += found }
  }

  /** What was seen by now, then the command itself. Nothing is looked for. */
  open fun held(): List<ProcessHandle> = synchronized(seen) { ArrayList(seen) + process.toHandle() }

  /** What the command was seen to start, by now and before, then the command itself. */
  open fun members(): List<ProcessHandle> {
    look()
    val group = inGroup()
    synchronized(seen) { seen += group }
    // Once more after the group listing, so a child started during it is seen before anything is ended.
    look()
    lookUnder()
    return synchronized(seen) { ArrayList(seen) + process.toHandle() }
  }
}

/**
 * Kills [process] and everything it started, and waits until they are gone, for a few seconds at most. Whoever
 * goes on after this may remove the files the command was writing. An interruption of the caller is kept for it.
 */
internal fun killAndWait(process: Process) = killAndWait(Family(process))

internal fun killAndWait(family: Family) {
  val handles = family.members()
  for (handle in handles) handle.destroyForcibly()
  var interrupted = Thread.interrupted()
  val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(KILL_WAIT_SECONDS)
  for (handle in handles) {
    while (handle.isAlive && System.nanoTime() < until) {
      try {
        handle.onExit().get(maxOf(1, until - System.nanoTime()), TimeUnit.NANOSECONDS)
      }
      catch (_: InterruptedException) {
        interrupted = true
      }
      catch (_: java.util.concurrent.TimeoutException) {
      }
      catch (_: java.util.concurrent.ExecutionException) {
      }
    }
  }
  if (interrupted) Thread.currentThread().interrupt()
}

private const val KILL_WAIT_SECONDS = 5L

/**
 * The first [limit] entries of a NUL-separated git list (the `-z` forms). The output is read entry by entry and git is
 * stopped once the limit is reached, so a checkout of any size costs no more than the limit. Null when git failed.
 * As for [runGit], [dir] must be the top of a checkout. The command only shows something: it runs as [showGit] does.
 */
internal fun gitFields(dir: String, limit: Int, vararg args: String): List<String>? = oneGitAtATime(dir) {
  val settings = showSettings(dir, emptyMap()) ?: return@oneGitAtATime null
  val command = aloneCommand(dir, listOf("git") + args) ?: return@oneGitAtATime null
  // A checkout that git cannot read is a failure: without the ceiling git would look further up, and answer for a repository around it.
  val ceiling = Path.of(dir).toAbsolutePath().parent?.let { mapOf("GIT_CEILING_DIRECTORIES" to it.toString()) }.orEmpty()
  runFields(dir, command, limit, GIT_TIMEOUT_SECONDS, mapOf("GIT_TERMINAL_PROMPT" to "0", "GIT_OPTIONAL_LOCKS" to "0") + ceiling + settings, SHOW_UNSET)
}

/** Runs [command] and returns the first [limit] NUL-separated fields it prints; null when it failed or took longer than [timeoutSeconds]. */
internal fun runFields(
  dir: String, command: List<String>, limit: Int, timeoutSeconds: Long, environment: Map<String, String> = emptyMap(), unset: Set<String> = emptySet(),
): List<String>? {
  val builder = ProcessBuilder(command).directory(Path.of(dir).toFile()).redirectError(ProcessBuilder.Redirect.DISCARD)
  builder.environment().putAll(environment)
  for (name in unset) builder.environment().remove(name)
  val process = try {
    builder.start()
  }
  catch (_: IOException) {
    throw GitUnavailable()
  }
  fun stop() {
    process.descendants().forEach { it.destroyForcibly() }
    process.destroyForcibly()
  }
  try {
    process.outputStream.close()
    val fields = ArrayList<String>()
    // Read on the side, as in [runProcess]: reading here could not be given a time limit.
    val reader = Thread({
      try {
        process.inputStream.buffered().use { input ->
          val field = java.io.ByteArrayOutputStream()
          while (fields.size < limit) {
            val byte = input.read()
            if (byte < 0) break
            if (byte == 0) {
              fields += field.toString(Charsets.UTF_8)
              field.reset()
            }
            else field.write(byte)
          }
        }
      }
      catch (_: IOException) {
      }
    }, "j3-git-output")
    reader.isDaemon = true
    reader.start()
    reader.join(timeoutSeconds * 1000)
    // Still reading: the list is not looked at, the reader may be writing to it.
    if (reader.isAlive) return null
    // Enough was read. Whatever git still had to say is not waited for.
    if (fields.size >= limit) return fields
    if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) return null
    return fields
  }
  finally {
    stop()
  }
}
