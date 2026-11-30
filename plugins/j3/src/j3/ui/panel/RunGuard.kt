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

const val RUN_FOLDER_ENV = "J3_RUN_FOLDER"
const val RUN_FILE_ENV = "J3_RUN_FILE"
const val RUN_SHELL_ENV = "J3_RUN_SHELL"

/** For how long the file of a command that never started is kept: a start takes seconds. */
const val RUN_FILE_KEPT_MS = 10 * 60_000L

/**
 * The guard, in the words of `/bin/sh`: j3's own, the same for every command. It goes to the folder that was looked
 * at and asks where it is, with every link resolved: anywhere else it says so and ends with [RUN_GONE_EXIT], and
 * the file of the command is left. Then it reads the command from its file into a variable, removes the file, and
 * becomes the user's shell with that command. A command that cannot be read, or whose file stays, is not run. No
 * single quote and no backslash: it is handed over in single quotes by a shell that may be any.
 */
const val RUN_GUARD = "cd -- \"${'$'}$RUN_FOLDER_ENV\" 2>/dev/null && [ \"${'$'}(pwd -P)\" = \"${'$'}$RUN_FOLDER_ENV\" ] || { echo \"$RUN_GONE\"; exit $RUN_GONE_EXIT; }; " +
                      "c=${'$'}(cat -- \"${'$'}$RUN_FILE_ENV\") || exit $RUN_UNREAD_EXIT; rm -f -- \"${'$'}$RUN_FILE_ENV\"; [ -e \"${'$'}$RUN_FILE_ENV\" ] && exit $RUN_UNREAD_EXIT; " +
                      "s=${'$'}$RUN_SHELL_ENV; unset $RUN_FOLDER_ENV $RUN_FILE_ENV $RUN_SHELL_ENV; exec \"${'$'}s\" -c \"${'$'}c\""

/** What a terminal is started with to run a command of a card: the words of the process, and what is added to its environment. */
class GuardedRun(val argv: List<String>, val env: Map<String, String>)

/**
 * What a terminal is started with to run the command kept in [commandFile] in [realFolder], the folder as it was
 * looked at, with every link resolved. The user's [shell] is started as a login shell, which has the user's own
 * paths, and at once becomes `/bin/sh` with the guard ([RUN_GUARD]); `/bin/sh` where the user's shell is not known.
 * The platform may start the process in another folder than it is asked to, and it writes the words of the process
 * and its environment into its log: so the check of the folder is made by the process itself, right before the
 * command, and the command is in neither. It is only in the file.
 */
fun guardedRun(shell: String?, realFolder: String, commandFile: String): GuardedRun {
  val sh = shell?.takeIf { it.startsWith("/") && it.none(Char::isWhitespace) } ?: "/bin/sh"
  return GuardedRun(listOf(sh, "-l", "-c", "exec /bin/sh -c '$RUN_GUARD'"), mapOf(RUN_FOLDER_ENV to realFolder, RUN_FILE_ENV to commandFile, RUN_SHELL_ENV to sh))
}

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
  Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
  Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"))
  val file = Files.createFile(dir.resolve(java.util.UUID.randomUUID().toString()), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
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
  runCatching {
    Files.list(dir).use { files ->
      files.filter { runCatching { Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) && now - Files.getLastModifiedTime(it, java.nio.file.LinkOption.NOFOLLOW_LINKS).toMillis() > RUN_FILE_KEPT_MS }.getOrDefault(false) }
        .forEach { runCatching { Files.deleteIfExists(it) } }
    }
  }
}
