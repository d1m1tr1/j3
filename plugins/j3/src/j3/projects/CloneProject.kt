package j3.projects

import j3.git.GitUnavailable
import j3.git.runProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** Where a repository is cloned from and the folder it becomes, or why the address is not taken. */
sealed interface CloneTarget {
  data class Ok(val url: String, val folder: Path) : CloneTarget
  data class Refused(val reason: String) : CloneTarget
}

/** Where cloned projects go when nothing else is said. */
fun cloneRoot(): Path = Path.of(System.getProperty("user.home"), "j3-projects")

private const val FORMS = "Use an address that starts with https:// or ssh://, the form git@host:path, or file:// with a full path."
private const val NO_CREDENTIALS = "j3 does not take a user name or a password in an address. Sign in with git's own credential helper, or use an SSH address."
private val HOST = Regex("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?")
private val USER = Regex("[A-Za-z0-9_][A-Za-z0-9._-]*")

/** `user@host:path`, the short form of an SSH address. The user and the host cannot begin like an option. */
private val SCP_FORM = Regex("(${USER.pattern})@(${HOST.pattern}):([^-/:][^:]*|/[^:]+)")

/**
 * Accepts https://, ssh://, git@host:path and file:// URLs only; the folder is `<root>/<name>`, numbered if taken.
 * Nothing else is an address: not a path, not an option, not one of git's other transports (`ext::`, `fd::`, any
 * `name::address`), not an address with a blank or a line break in it. It asks the file system which names are
 * taken: not for the UI thread.
 */
fun cloneTarget(url: String, root: Path = cloneRoot()): CloneTarget {
  val typed = url.trim()
  if (typed.isEmpty()) return CloneTarget.Refused("Type the address of a repository.")
  if (typed.any { it.isWhitespace() || it.isISOControl() }) return CloneTarget.Refused("An address has no blanks or line breaks in it. $FORMS")
  // git reads `<name>::<address>` as "run the helper <name>": never one of the forms below, and refused by name.
  if (typed.startsWith("-") || typed.substringBefore('/').contains("::")) return CloneTarget.Refused(FORMS)
  val path = when {
    typed.startsWith("https://") || typed.startsWith("ssh://") -> {
      val uri = try { URI(typed) } catch (_: URISyntaxException) { return CloneTarget.Refused(FORMS) }
      val host = uri.host
      if (host == null || !HOST.matches(host) || uri.rawQuery != null || uri.rawFragment != null) return CloneTarget.Refused(FORMS)
      val user = uri.rawUserInfo
      if (uri.scheme == "https" && user != null) return CloneTarget.Refused(NO_CREDENTIALS)
      // An SSH address names the account to sign in as, and never a password.
      if (user != null && !USER.matches(user)) return CloneTarget.Refused(if (':' in user) NO_CREDENTIALS else FORMS)
      uri.path.orEmpty()
    }
    typed.startsWith("file://") -> {
      val uri = try { URI(typed) } catch (_: URISyntaxException) { return CloneTarget.Refused(FORMS) }
      if (!uri.host.isNullOrEmpty() || uri.rawAuthority?.isNotEmpty() == true || uri.rawQuery != null || uri.rawFragment != null) return CloneTarget.Refused(FORMS)
      uri.path.orEmpty()
    }
    else -> SCP_FORM.matchEntire(typed)?.groupValues?.last() ?: return CloneTarget.Refused(FORMS)
  }
  if (path.trim('/').isEmpty()) return CloneTarget.Refused("The address does not name a repository. $FORMS")
  return CloneTarget.Ok(typed, freeFolder(root, folderName(path)))
}

/** A folder name from the last part of [path]: letters, digits, `.`, `_` and `-`, not hidden and not like an option. */
private fun folderName(path: String): String {
  val last = path.trimEnd('/').substringAfterLast('/').substringAfterLast(':').removeSuffix(".git")
  val safe = last.map { if (it.isLetterOrDigit() && it.code < 128 || it in "._-") it else '-' }.joinToString("").trim('-', '.')
  return safe.ifEmpty { "project" }
}

/** `<root>/<name>`, or the first of `<name>-2`, `<name>-3`, … that nothing has yet. */
private fun freeFolder(root: Path, name: String): Path {
  var folder = root.resolve(name)
  var number = 2
  while (Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) folder = root.resolve("$name-${number++}")
  return folder
}

/**
 * git's arguments for the clone. Hooks are off for the run and no template is copied, so nothing a template or the
 * repository brings is run; the transports that run a command are off; submodules are not fetched; the address
 * comes after `--`, so nothing in it is read as an option. No file is checked out by it: that is done by
 * [checkoutCommand], with every filter off. [credentialHelpers] are the user's own, passed one by one: the clone
 * reads nothing else of the user's configuration ([CLONE_ENVIRONMENT]).
 */
fun cloneCommand(target: CloneTarget.Ok, credentialHelpers: List<String> = emptyList()): List<String> =
  listOf("-c", "core.hooksPath=/dev/null", "-c", "protocol.ext.allow=never", "-c", "protocol.fd.allow=never", "-c", "core.fsmonitor=false", "-c", "submodule.recurse=false") +
  // An empty value first empties the list, so only the helpers named here are asked.
  (if (credentialHelpers.isEmpty()) emptyList() else (listOf("") + credentialHelpers).flatMap { listOf("-c", "credential.helper=$it") }) +
  // `--progress`: git says how far it is even with no terminal, on its error stream ([cloneProgress]).
  listOf("clone", "--template=", "--no-checkout", "--no-recurse-submodules", "--progress", "--", target.url, target.folder.toString())

/**
 * What every git command of a clone runs with: no question on a terminal, no transport but those of the accepted
 * forms, whatever the address leads to, and neither the user's configuration nor the machine's. A configuration can
 * name a program to run and can send an address somewhere else; a clone takes nothing from it.
 */
val CLONE_ENVIRONMENT: Map<String, String> = mapOf(
  "GIT_TERMINAL_PROMPT" to "0", "GIT_ALLOW_PROTOCOL" to "https:ssh:file",
  "GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_SYSTEM" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1",
)

/**
 * Variables no git command of a clone gets, whoever set them: a template folder would bring hooks, a configuration
 * given through the environment would undo [CLONE_ENVIRONMENT], and the rest would point git at another folder or
 * at other programs. What the user set for signing in (`GIT_SSH_COMMAND`, `GIT_ASKPASS`) stays: it is the user's
 * own environment, not something a configuration file or a repository can set.
 */
val CLONE_UNSET: Set<String> = setOf(
  "GIT_TEMPLATE_DIR", "GIT_CONFIG_COUNT", "GIT_CONFIG_PARAMETERS", "GIT_CONFIG", "GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_OBJECT_DIRECTORY",
  "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_COMMON_DIR", "GIT_NAMESPACE", "GIT_EXEC_PATH", "GIT_PROXY_COMMAND", "GIT_EXTERNAL_DIFF",
)

/**
 * The credential helpers of the user's own git configuration, in its order. They are the one thing a clone takes
 * from that configuration: without them a private repository could not be cloned over https. Run in [dir] with
 * [environment], which is for tests: this is the one command that reads the user's configuration.
 */
internal fun credentialHelpers(dir: String, environment: Map<String, String> = emptyMap()): List<String> {
  // NUL between the values: a value can hold spaces and line breaks, and an empty one means something.
  val listed = runProcess(dir, listOf("git", "config", "--global", "-z", "--get-all", "credential.helper"), 10, environment + mapOf("GIT_TERMINAL_PROMPT" to "0"), unset = CLONE_UNSET)
  return if (listed.ok) helpersOf(listed.stdout.decodeToString()) else emptyList()
}

/**
 * The helpers in git's NUL-separated list of `credential.helper` values. An empty value takes back every helper
 * before it, as it does for git: only the ones after the last empty value count.
 */
fun helpersOf(listed: String): List<String> {
  val values = listed.split('\u0000').let { if (it.lastOrNull() == "") it.dropLast(1) else it }
  return values.subList(values.lastIndexOf("") + 1, values.size)
}

/** The names of the filters in a list of git configuration keys, one key on a line: `filter.<name>.<setting>`. */
fun filterNames(configKeys: String): Set<String> = j3.git.filterNamesIn(configKeys.lines())

/**
 * git's arguments for putting the files of a fresh clone in place. A repository can ask, in its `.gitattributes`,
 * for any filter the user has configured (git-lfs is one), and a filter is a command. For this one checkout every
 * filter in [filters] is switched off, and so are hooks and the file-system monitor: the files come out as they are
 * stored.
 */
fun checkoutCommand(filters: Set<String>): List<String> =
  listOf("-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false", "-c", "protocol.ext.allow=never", "-c", "protocol.fd.allow=never", "-c", "submodule.recurse=false") +
  j3.git.filtersOff(filters).flatMap { (key, value) -> listOf("-c", "$key=$value") } +
  listOf("reset", "--hard", "--quiet")

sealed interface CloneOutcome {
  data class Done(val folder: Path) : CloneOutcome

  /** [reason] is what git said was wrong. */
  data class Failed(val reason: String) : CloneOutcome
}

private const val CLONE_TIMEOUT_SECONDS = 600L

/**
 * Why a clone failed, from what git wrote: its first `fatal:` line, which names the cause. The lines after it are
 * general advice. Null when git wrote no such line.
 */
fun cloneFailure(errors: String): String? = errors.lines().firstOrNull { it.startsWith("fatal: ") }?.removePrefix("fatal: ")?.trim()?.takeIf { it.isNotEmpty() }

/** A folder j3 made for a clone, and what tells it from a folder somebody put in its place. */
private class MadeFolder(val path: Path, val key: Any?) {
  /** Whether [path] is still the folder that was made: a directory, not a link, with the same identity. */
  fun isStillThere(): Boolean = try {
    val now = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    now.isDirectory && key != null && now.fileKey() == key
  }
  catch (_: java.io.IOException) {
    false
  }
}

/** Makes [path] as a new folder; null when something is there already. The folder is then this caller's, and nobody else's. */
private fun make(path: Path): MadeFolder? = try {
  Files.createDirectory(path)
  MadeFolder(path, Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey())
}
catch (_: FileAlreadyExistsException) {
  null
}

/** The folders a clone made, to be removed when it does not end well. */
private class CloneFolders {
  @Volatile var root: MadeFolder? = null
  @Volatile var folder: MadeFolder? = null
  @Volatile var outcome: CloneOutcome? = null

  /** Removes what was made, as far as it is still what was made. */
  fun remove() {
    folder?.takeIf { it.isStillThere() }?.let { removeTree(it.path) }
    root?.takeIf { it.isStillThere() }?.let { removeIfEmpty(it.path) }
  }
}

/**
 * Clones [target]. j3 makes the folder itself, so the folder is j3's to remove: when the clone fails, takes longer
 * than [timeoutSeconds], or is cancelled, git is stopped and the half-made folder removed. A folder that was there
 * already is never cloned into and never removed, and neither is one that took the place of j3's. Nothing from the
 * repository is run, and no filter of the user's configuration is run on its files. [command] and [environment] are
 * for tests.
 */
suspend fun cloneProject(
  target: CloneTarget.Ok, environment: Map<String, String> = emptyMap(),
  command: List<String>? = null, timeoutSeconds: Long = CLONE_TIMEOUT_SECONDS,
  listConfig: List<String> = LIST_CONFIG,
  /** Gives the user's credential helpers, asked in the folder given. It is never handed [environment]. */
  helpers: (dir: String) -> List<String> = { credentialHelpers(it) },
  /** Told how far the clone is, from what git writes ([cloneProgress]), on the thread that reads it. */
  progress: (CloneProgress) -> Unit = {},
): CloneOutcome {
  val folders = CloneFolders()
  try {
    return runInterruptible(Dispatchers.IO) { cloneBlocking(target, environment, command, timeoutSeconds, folders, listConfig, helpers, progress).also { folders.outcome = it } }
  }
  catch (e: kotlinx.coroutines.CancellationException) {
    // Cancelled in the moment the clone was done: nobody will get the folder, so it goes like any cancelled clone's.
    if (folders.outcome is CloneOutcome.Done) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { folders.remove() }
    throw e
  }
}

/** What lists the configuration keys of the fresh clone: it never fails because there is nothing to list. */
private val LIST_CONFIG = listOf("git", "config", "--name-only", "--list")

/** [given] is the environment of the caller. The clone's own settings come after it and win: nothing in [given] can undo them. */
private fun cloneBlocking(
  target: CloneTarget.Ok, given: Map<String, String>, command: List<String>?, timeoutSeconds: Long, folders: CloneFolders, listConfig: List<String>,
  helpers: (String) -> List<String>, progress: (CloneProgress) -> Unit,
): CloneOutcome {
  val environment = given + CLONE_ENVIRONMENT
  val root = target.folder.parent
  try {
    // The root is j3's only if this call made it; one that anybody else made, in this moment too, is theirs.
    if (!Files.exists(root)) {
      root.parent?.let { Files.createDirectories(it) }
      folders.root = make(root)
    }
    folders.folder = make(target.folder) ?: return CloneOutcome.Failed("${target.folder} is there already.").also { folders.remove() }
  }
  catch (e: java.io.IOException) {
    folders.remove()
    return CloneOutcome.Failed("${target.folder} could not be made: ${e.message}")
  }
  var done = false
  try {
    fun failed(run: j3.git.GitRun) = CloneOutcome.Failed(cloneFailure(run.errors) ?: run.reason())
    val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(timeoutSeconds)
    fun left() = ((deadline - System.nanoTime()) / 1_000_000_000).coerceAtLeast(1)
    val folder = target.folder.toString()
    // The helpers are read from the user's own configuration, by a command of its own; the clone does not see that
    // configuration, and what the caller passed has no say in where it is.
    // The newest few hundred characters of git's error stream are enough for its last progress line.
    val heard = StringBuilder()
    val clone = runProcess(
      root.toString(), command ?: (listOf("git") + cloneCommand(target, helpers(root.toString()))), timeoutSeconds, environment, unset = CLONE_UNSET,
      onErrors = { bytes, count ->
        heard.append(String(bytes, 0, count, Charsets.UTF_8))
        if (heard.length > 2_000) heard.delete(0, heard.length - 1_000)
        cloneProgress(heard.toString())?.let(progress)
      },
    )
    if (!clone.ok) return failed(clone)
    // A stand-in command (tests, the dev command) has made no repository to check out.
    if (command == null) {
      // A repository without a commit has no files to put in place.
      if (runProcess(folder, listOf("git", "rev-parse", "--verify", "--quiet", "HEAD^{commit}"), left(), environment, unset = CLONE_UNSET).ok) {
        val keys = runProcess(folder, listConfig, left(), environment, unset = CLONE_UNSET)
        // Without the list a filter could run on the files: no file is put in place, and the clone goes.
        if (!keys.ok) return CloneOutcome.Failed("The clone's filters could not be listed, so no file was checked out: ${keys.reason()}")
        val checkout = runProcess(folder, listOf("git") + checkoutCommand(filterNames(keys.output)), left(), environment, unset = CLONE_UNSET)
        if (!checkout.ok) return failed(checkout)
      }
    }
    done = true
    return CloneOutcome.Done(target.folder)
  }
  catch (_: GitUnavailable) {
    return CloneOutcome.Failed("git was not found.")
  }
  finally {
    // Also when this was interrupted: git has been stopped, and is gone, by then.
    if (!done) folders.remove()
  }
}

/** Removes a folder j3 made, without following links out of it. A process that was just stopped may still be letting go of files. */
@OptIn(ExperimentalPathApi::class)
private fun removeTree(folder: Path) {
  // The thread may carry an interruption, and file calls refuse to work while it does.
  val interrupted = Thread.interrupted()
  try {
    repeat(5) {
      try {
        folder.deleteRecursively()
        return
      }
      catch (_: java.io.IOException) {
        try { Thread.sleep(100) } catch (_: InterruptedException) {}
      }
    }
  }
  finally {
    if (interrupted) Thread.currentThread().interrupt()
  }
}

private fun removeIfEmpty(folder: Path) {
  val interrupted = Thread.interrupted()
  try {
    Files.deleteIfExists(folder)
  }
  catch (_: java.io.IOException) {
    // Not empty, or not removable: it stays.
  }
  finally {
    if (interrupted) Thread.currentThread().interrupt()
  }
}

/** The line at the foot of the thread list about a clone: running, or failed with [problem]. */
data class CloneNotice(val name: String, val problem: String? = null) {
  val text: String get() = if (problem == null) "Cloning $name…" else "$name was not cloned: $problem"
  val button: String get() = if (problem == null) "Cancel" else "Dismiss"
}

/**
 * Runs one clone at a time on the side and keeps the line about it. A clone that was cancelled keeps its place
 * until it has removed its folder: the next one starts after that.
 */
class ProjectCloner(private val scope: kotlinx.coroutines.CoroutineScope) {
  private val _notice = kotlinx.coroutines.flow.MutableStateFlow<CloneNotice?>(null)

  /** The clone that is running, or the one that failed last. */
  val notice: kotlinx.coroutines.flow.StateFlow<CloneNotice?> = _notice
  private val lock = Any()
  private var job: kotlinx.coroutines.Job? = null

  /** Counts the clones, so a clone writes the line only while it is the one the line is about. */
  private var number = 0L

  /**
   * Starts [clone] for [target] with its line on show. When it is done, [onDone] makes the folder a project; a
   * cancel that comes after that point is too late. False, and nothing starts, while another clone is not over.
   */
  fun start(
    target: CloneTarget.Ok, clone: suspend () -> CloneOutcome = { cloneProject(target) },
    /** Told why the clone failed, or that it was cancelled ([CLONE_CANCELLED]). */
    onFailed: (String) -> Unit = {},
    onDone: suspend (Path) -> Unit,
  ): Boolean = synchronized(lock) {
    if (job?.isCompleted == false) return false
    val mine = ++number
    val name = target.folder.fileName.toString()
    fun say(notice: CloneNotice?) = synchronized(lock) { if (number == mine) _notice.value = notice }
    _notice.value = CloneNotice(name)
    // Started even when it is cancelled at once: the line about it is taken away by the clone itself, below.
    job = scope.launch(Dispatchers.IO, kotlinx.coroutines.CoroutineStart.ATOMIC) {
      try {
        when (val outcome = clone()) {
          // The folder is there and is the user's now: it is made a project whatever is cancelled meanwhile.
          is CloneOutcome.Done -> kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            onDone(outcome.folder)
            say(null)
          }
          is CloneOutcome.Failed -> {
            say(CloneNotice(name, safeLine(outcome.reason)))
            onFailed(outcome.reason)
          }
        }
      }
      catch (e: kotlinx.coroutines.CancellationException) {
        // Cancelled: git was stopped and the folder removed before this.
        say(null)
        onFailed(CLONE_CANCELLED)
        throw e
      }
      catch (e: Exception) {
        say(CloneNotice(name, safeLine(e.message ?: e.javaClass.simpleName)))
        onFailed(e.message ?: e.javaClass.simpleName)
      }
    }
    true
  }

  /** Stops the clone that is running, or takes away the line about one that failed. */
  fun cancel() {
    synchronized(lock) {
      val running = job?.takeIf { it.isActive }
      if (running != null) running.cancel() else if (job?.isCompleted != false) _notice.value = null
    }
  }
}

/** The ways "Add Project…" offers, in the order shown. */
val ADD_PROJECT_WAYS = listOf("Choose a folder…", "Clone from a URL…", "No project")
