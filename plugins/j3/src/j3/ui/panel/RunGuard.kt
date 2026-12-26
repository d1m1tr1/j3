package j3.ui.panel

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** The exit code of the guard when the folder is not the one that was looked at: nothing was run. */
const val RUN_GONE_EXIT = 97

/** The exit code of the guard when the command could not be read, or its file could not be removed: nothing was run. */
const val RUN_UNREAD_EXIT = 98

/** What the card and the terminal say for [RUN_GONE_EXIT]. */
const val RUN_GONE = "The folder is gone; nothing was run"

/** What is said for a folder the guard could not compare by its name ([guardCannotCheck]). */
const val RUN_FOLDER_NAME = "The name of the folder ends in a line break, so j3 cannot check it; nothing was run"

/**
 * Why the guard cannot check [realFolder], or null: it asks its shell where it is, and a shell drops the line breaks
 * at the end of what it is told. A folder with such a name is refused before anything is started, and is never
 * compared with a name that lost its end. On [windows] a folder of another computer is refused too ([RUN_SHARE]).
 */
fun guardCannotCheck(realFolder: String, windows: Boolean = j3.agents.ON_WINDOWS): String? = when {
  realFolder.endsWith("\n") || realFolder.endsWith("\r") -> RUN_FOLDER_NAME
  windows && isShare(realFolder) -> RUN_SHARE
  else -> null
}

const val RUN_FOLDER_ENV = "J3_RUN_FOLDER"
const val RUN_INODE_ENV = "J3_RUN_INODE"
const val RUN_FILE_ENV = "J3_RUN_FILE"
const val RUN_SHELL_ENV = "J3_RUN_SHELL"

/** For how long the file of a command that never started is kept: a start takes seconds. */
const val RUN_FILE_KEPT_MS = 10 * 60_000L

/** How many things of the environment were put aside for the command ([guardEnvironment]); each is in `J3_KEPT_<n>`, as `NAME=value`. */
const val RUN_KEPT_COUNT_ENV = "J3_KEPT_N"
const val RUN_KEPT_ENV = "J3_KEPT_"

/** What a shell acts on before the first word of its script, or in the middle of it: never in the environment of the guard, never given back. */
val GUARD_NEVER_RESTORED: Set<String> = setOf("SHELLOPTS", "BASHOPTS", "PS4", "ENV", "BASH_ENV")

/** What would change how the guard reads its own words, and is the user's to have in the command: put aside, and given back to the command. */
val GUARD_PUT_ASIDE: Set<String> = setOf("CDPATH", "IFS")

/**
 * Whether the variable [name] may not be in the environment of the guard: an option or a start-up file of the
 * shell, the prompt of its trace (`PS4` is run as a command by a shell that traces), a path or a separator that
 * changes how words are read, or a function that the environment brings (`BASH_FUNC_name%%`, `name()`, and every
 * other name with `%%` or `()` in it).
 */
fun guardRemoves(name: String): Boolean =
  name in GUARD_NEVER_RESTORED || name in GUARD_PUT_ASIDE || name.startsWith("BASH_FUNC_") || "%%" in name || "()" in name

/**
 * The environment for the guard, made of [environment]: [clean] has none of the names that [guardRemoves] names, and
 * has, under j3's own names ([RUN_KEPT_COUNT_ENV], [RUN_KEPT_ENV]), those of them that the command gets back:
 * all but [GUARD_NEVER_RESTORED]. [removed] are the names taken out. The names j3 uses itself are taken out of what
 * comes in first: nobody else says what is given back.
 */
class GuardEnvironment(val clean: Map<String, String>, val removed: Set<String>)

fun guardEnvironment(environment: Map<String, String>): GuardEnvironment {
  val own = environment.filterKeys { !it.startsWith(RUN_KEPT_ENV) }
  val removed = (own.keys.filter(::guardRemoves) + environment.keys.filter { it.startsWith(RUN_KEPT_ENV) }).toSortedSet()
  val kept = removed.filter { it in own && it !in GUARD_NEVER_RESTORED && '=' !in it && it.isNotEmpty() }
  val clean = LinkedHashMap(own.filterKeys { it !in removed })
  clean[RUN_KEPT_COUNT_ENV] = kept.size.toString()
  kept.forEachIndexed { index, name -> clean["$RUN_KEPT_ENV${index + 1}"] = "$name=${own.getValue(name)}" }
  return GuardEnvironment(clean, removed)
}

/**
 * The guard, in the words of `/bin/sh`: j3's own, the same for every command. Its shell is started without the
 * variables that [guardRemoves] names: j3 takes them out of the environment before the start ([guardEnvironment],
 * [guardedRun]), because a shell acts on them before it reads the first word. The first words turn a trace off
 * and put away every function under a name the guard uses, and every program is called by its full path. It goes
 * to the folder that was looked at and asks where it is, with every link resolved, and which folder it is, by the
 * number of its disk and its number on it: anywhere else, or in another folder that was put under the same name, it
 * says so and ends with [RUN_GONE_EXIT], and the file of the command is left. Then it reads the command from its
 * file into a variable that is not exported, removes the file, and becomes the user's shell with that command,
 * started so that it reads no start-up file of the user: such a file could go to another folder after the check.
 * The login shell before the guard has read the user's files already. A shell j3 does not know how to start so is
 * replaced by `/bin/sh`. A command that cannot be read, or whose file stays, is not run. The command gets the
 * user's path back, and what j3 put aside of the environment (`J3_KEPT_<n>`, given to `/usr/bin/env` as they are:
 * no word of them is read by the guard's shell); never a trace or a start-up file. No single quote and no
 * backslash: it is handed over in single quotes by a shell that may be any.
 */
const val RUN_GUARD = "set +x; unset -f cd pwd stat cat rm command test echo printenv env 2>/dev/null; unset c s p i v; p=${'$'}PATH; PATH=/usr/bin:/bin; " +
                      "cd -- \"${'$'}$RUN_FOLDER_ENV\" 2>/dev/null && test \"${'$'}(pwd -P)\" = \"${'$'}$RUN_FOLDER_ENV\" && test \"${'$'}(/usr/bin/stat -c %d:%i . 2>/dev/null || /usr/bin/stat -f %d:%i . 2>/dev/null)\" = \"${'$'}$RUN_INODE_ENV\" || { echo \"$RUN_GONE\"; exit $RUN_GONE_EXIT; }; " +
                      "c=${'$'}(/bin/cat -- \"${'$'}$RUN_FILE_ENV\") || exit $RUN_UNREAD_EXIT; /bin/rm -f -- \"${'$'}$RUN_FILE_ENV\"; test -e \"${'$'}$RUN_FILE_ENV\" && exit $RUN_UNREAD_EXIT; " +
                      "PATH=${'$'}p; unset p; s=${'$'}$RUN_SHELL_ENV; set --; " +
                      "i=0; while test \"${'$'}i\" -lt \"${'$'}{$RUN_KEPT_COUNT_ENV:-0}\"; do i=${'$'}((i+1)); set -- \"${'$'}@\" -u \"$RUN_KEPT_ENV${'$'}i\"; done; set -- \"${'$'}@\" --; " +
                      "i=0; while test \"${'$'}i\" -lt \"${'$'}{$RUN_KEPT_COUNT_ENV:-0}\"; do i=${'$'}((i+1)); v=${'$'}(/usr/bin/printenv \"$RUN_KEPT_ENV${'$'}i\" && echo x) && set -- \"${'$'}@\" \"${'$'}{v%?x}\"; done; " +
                      "unset $RUN_FOLDER_ENV $RUN_INODE_ENV $RUN_FILE_ENV $RUN_SHELL_ENV $RUN_KEPT_COUNT_ENV BASH_ENV ENV i v; " +
                      "case \"${'$'}{s##*/}\" in zsh) exec /usr/bin/env \"${'$'}@\" \"${'$'}s\" -f -c \"${'$'}c\";; bash|sh|dash|ksh) exec /usr/bin/env \"${'$'}@\" \"${'$'}s\" -c \"${'$'}c\";; fish) exec /usr/bin/env \"${'$'}@\" \"${'$'}s\" --no-config -c \"${'$'}c\";; *) exec /usr/bin/env \"${'$'}@\" /bin/sh -c \"${'$'}c\";; esac"

/** What a terminal is started with to run a command of a card: the words of the process, and what is added to its environment. */
class GuardedRun(val argv: List<String>, val env: Map<String, String>)

/**
 * Which folder [folder] is, whatever it is called: the number of its disk and its number on that disk, as `stat`
 * prints the two; on Windows as [windowsFolderIdentity] writes them. Null when it is not there. Not for the UI thread.
 */
fun folderIdentity(folder: Path): String? = runCatching {
  if (j3.agents.ON_WINDOWS) return@runCatching windowsFolderIdentity(folder)
  val attributes = Files.readAttributes(folder, "unix:dev,ino", java.nio.file.LinkOption.NOFOLLOW_LINKS)
  "${attributes["dev"]}:${attributes["ino"]}"
}.getOrNull()

/**
 * What a terminal is started with to run the command kept in [commandFile] in [realFolder], the folder as it was
 * looked at, with every link resolved, and which folder it was then ([inode], of [folderIdentity]). The first
 * program is `/usr/bin/env`, which takes out of the environment what no shell before the command may see
 * ([guardRemoves]; the names are those of [environment], the one the process inherits, and the known ones always).
 * Then the user's [shell] is started as a login shell, which has the user's own paths, and at once becomes
 * `/bin/sh` with the guard ([RUN_GUARD]), again without the options, the trace prompt and the start-up files that
 * a file of the user may have set meanwhile; `/bin/sh` where the user's shell is not known. The platform may start
 * the process in another folder than it is asked to, and it writes the words of the process and its environment
 * into its log: so the check of the folder is made by the process itself, right before the command, and the
 * command is in neither. It is only in the file. On Windows the guard is a program of j3 ([ownGuard]).
 */
fun guardedRun(shell: String?, realFolder: String, inode: String, commandFile: String, environment: Map<String, String> = System.getenv()): GuardedRun {
  if (j3.agents.ON_WINDOWS) return ownGuard(realFolder, inode, commandFile, environment)
  val sh = shell?.takeIf { it.startsWith("/") && it.none(Char::isWhitespace) && '=' !in it } ?: "/bin/sh"
  val guard = guardEnvironment(environment)
  val names = (GUARD_NEVER_RESTORED + GUARD_PUT_ASIDE + guard.removed).filter { it.isNotEmpty() && '=' !in it }
  // What is given back to the command, under j3's own names: said here, after the `--` that ends the options, and
  // not added to the environment by the terminal, where a variable of the same name that came in would be taken out with it.
  val kept = guard.clean.filterKeys { it.startsWith(RUN_KEPT_ENV) }.map { "${it.key}=${it.value}" }
  // The files of the login shell may set all of it again: taken out once more, and the guard's shell is started
  // with `-p`, which makes a shell of the bash family take no option, no start-up file and no function from its environment.
  val login = "exec /usr/bin/env ${(GUARD_NEVER_RESTORED + GUARD_PUT_ASIDE).joinToString(" ") { "-u $it" }} /bin/sh -p -c '$RUN_GUARD'"
  return GuardedRun(listOf("/usr/bin/env") + names.flatMap { listOf("-u", it) } + "--" + kept + listOf(sh, "-l", "-c", login),
                    mapOf(RUN_FOLDER_ENV to realFolder, RUN_INODE_ENV to inode, RUN_FILE_ENV to commandFile, RUN_SHELL_ENV to sh))
}

/**
 * What a setup command of a new worktree is started with: `/bin/sh -p` with the guard ([RUN_GUARD]) and nothing else.
 * The command is in [commandFile] only. [env] is the whole environment of the process, not an addition: what the
 * process would have had ([environment]: j3's own with that of the login shell, given by the caller) without what
 * the guard may not see ([guardEnvironment]). So no login shell is started, and the command runs in `/bin/sh` as a
 * setup command always did.
 */
fun guardedSetup(realFolder: String, inode: String, commandFile: String, environment: Map<String, String> = emptyMap()): GuardedRun =
  if (j3.agents.ON_WINDOWS) ownSetupGuard(realFolder, inode, commandFile, environment)
  else GuardedRun(listOf("/bin/sh", "-p", "-c", RUN_GUARD),
             guardEnvironment(environment).clean + mapOf(RUN_FOLDER_ENV to realFolder, RUN_INODE_ENV to inode, RUN_FILE_ENV to commandFile, RUN_SHELL_ENV to "/bin/sh"))

/**
 * Whether a run that is over ran nothing because its folder was gone. [fileLeft] says the file of the command was
 * still there: the guard takes it before the command. So with the guard's own [exit], or with no process to ask and
 * the folder not the one that was looked at ([folderProven]).
 */
fun nothingRan(exit: Int?, fileLeft: Boolean, folderProven: Boolean): Boolean = fileLeft && (exit == RUN_GONE_EXIT || (exit == null && !folderProven))

/** Whether what a run ended with ([ThreadTerminals.runCommand]) says that its folder was gone and nothing ran. */
fun saysNothingRan(exit: Int?, text: String): Boolean = exit == RUN_GONE_EXIT && text == RUN_GONE

/**
 * Keeps [command] in a new file of [dir], the folder `run` of the j3 home, for the guard to read. The folder is the
 * user's alone, and the file is made readable by the user alone before anything is written. Not for the UI thread.
 */
fun writeRunFile(dir: Path, command: String): Path {
  if (Files.isSymbolicLink(dir)) throw java.io.IOException("the folder for commands is a link")
  if (j3.agents.ON_WINDOWS) {
    Files.createDirectories(dir.toAbsolutePath().parent)
    try { j3.makeForOwner(dir, folder = true) } catch (_: java.nio.file.FileAlreadyExistsException) {}
  }
  else Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
  j3.keepForOwner(dir, j3.OwnKind.FOLDER)
  val file = dir.resolve(java.util.UUID.randomUUID().toString()).also { j3.makeForOwner(it, folder = false) }
  try {
    Files.writeString(file, command)
  }
  catch (e: Exception) {
    runCatching { Files.deleteIfExists(file) }
    throw e
  }
  return file
}

/** Removes the files of [dir] that were written more than [RUN_FILE_KEPT_MS] before [now]: commands of runs that never started. Not for the UI thread. */
fun sweepRunFiles(dir: Path, now: Long) {
  if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir)) return
  // Java takes a junction for a folder: what is behind one is not j3's.
  if (j3.agents.ON_WINDOWS && folderIdentity(dir) == null) return
  runCatching {
    Files.list(dir).use { files ->
      files.filter { runCatching { Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) && now - Files.getLastModifiedTime(it, java.nio.file.LinkOption.NOFOLLOW_LINKS).toMillis() > RUN_FILE_KEPT_MS }.getOrDefault(false) }
        .forEach { runCatching { Files.deleteIfExists(it) } }
    }
  }
}

/**
 * In which order a run says how it is over. A terminal that is closed while its process is not known to be gone
 * says [stopping], once; [ended] is said once, when the process is gone ([gone]), with what is known of it then.
 * A terminal closed after that changes nothing. Safe to use from several threads at once.
 */
class RunEnding(private val stopping: () -> Unit, private val ended: (exit: Int?, text: String) -> Unit) {
  private var isGone = false
  private var isClosed = false

  /** The terminal was closed, by the user or with its thread. */
  fun closed() {
    val say = synchronized(this) {
      if (isGone || isClosed) false else { isClosed = true; true }
    }
    if (say) stopping()
  }

  /** The process is no more: it ended with [exit], or none ever came. [text] is what the terminal holds then. */
  fun gone(exit: Int?, text: String) {
    val say = synchronized(this) {
      if (isGone) false else { isGone = true; true }
    }
    if (say) ended(exit, text)
  }
}

/**
 * Takes the file of a command away once, however often and from wherever it is asked: when the terminal is closed,
 * when the start is given up, and at the end of the run. The answer is whether the file was still there the first
 * time: the guard takes it before the command, so a file that was left says that the command did not run. Not for
 * the UI thread.
 */
class RunFileOnce(private val file: Path?) {
  private var left: Boolean? = null

  @Synchronized
  fun take(): Boolean = left ?: (file != null && runCatching { Files.deleteIfExists(file) }.getOrDefault(false)).also { left = it }
}

/**
 * Whether a terminal that was started for a command never had a process: none was known when the time a start may
 * take was over ([atTimer]), and none when that was asked once more where a process arrives ([askedAgain]). A
 * process that came in between is waited for, and says its own end.
 */
fun processNeverCame(atTimer: Boolean, askedAgain: Boolean): Boolean = !atTimer && !askedAgain

/** [run] with [path] as the PATH its terminal starts with; [run] itself for none. */
fun withRunPath(run: GuardedRun, path: String?): GuardedRun = if (path.isNullOrEmpty()) run else GuardedRun(run.argv, run.env + ("PATH" to path))
