package j3.ui.panel

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import j3.run.Guard
import j3.talk.JAVA_OPTIONS
import j3.talk.ownJava
import j3.talk.smallJava
import j3.update.WindowsFileApi
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/*
 * The commands of the user on Windows: j3's own small program ([Guard]) does what the guard in the words of `/bin/sh`
 * ([RUN_GUARD]) does elsewhere, and gives the command to `cmd`, the shell that every Windows has.
 */

/** What is said for a folder of another computer: `cmd` does not go there and would run the command in the folder of Windows. */
const val RUN_SHARE = "The folder is on a network share, where j3 cannot run a command; nothing was run"

/** What is said for a command that `cmd` would run only the first line of. */
const val RUN_LINES = "The command has more than one line, and here a command is one line; nothing was run"

/** What is said for a command that `cmd` would cut. */
const val RUN_LONG = "The command is too long to run here; nothing was run"

/** What is said when the settings of the terminal would put something into the guard itself ([settingsReachGuard]). */
const val RUN_SETTINGS = "The terminal settings name an option of Java, which would run before j3 has looked at the folder; nothing was run"

/** `cmd` takes 8,191 characters, with its own path and options. */
private const val CMD_MAX = 8_000

/** Whether [realFolder] is on another computer. */
internal fun isShare(realFolder: String): Boolean = realFolder.replace('\\', '/').startsWith("//")

/** Why [command] cannot be run as it is written, or null. Asked before anything is written or started. */
fun commandCannotRun(command: String, windows: Boolean = j3.agents.ON_WINDOWS): String? {
  if (!windows) return null
  val line = command.trim()
  return if (line.any { it == '\n' || it == '\r' }) RUN_LINES else if (line.length > CMD_MAX) RUN_LONG else null
}

/** The names j3 gives its guard, and what Java reads options from. Windows takes no note of the case of a name. */
private fun isGuards(name: String): Boolean =
  name.startsWith("J3_RUN_", ignoreCase = true) || name.startsWith(RUN_KEPT_ENV, ignoreCase = true) || isJavas(name)

private fun isJavas(name: String): Boolean = JAVA_OPTIONS.any { it.equals(name, ignoreCase = true) }

/**
 * Whether a variable of the terminal's own settings ([names]) would change the guard: the platform puts them in after
 * those of j3, so they cannot be put aside, and the command is refused ([RUN_SETTINGS]).
 */
internal fun settingsReachGuard(names: Set<String>): Boolean = names.any(::isGuards)

/** Where [Guard] is: in the small jar of the bridge. */
private fun guardJar(): Path? = com.intellij.openapi.application.PathManager.getJarForClass(Guard::class.java)

/**
 * [guardedRun] on Windows. An option of Java can load code before the guard does anything: those of [environment] are
 * put aside and given back to the command.
 */
internal fun windowsGuard(realFolder: String, identity: String, commandFile: String, environment: Map<String, String>, java: Path, jar: Path): GuardedRun {
  val javas = environment.filterKeys(::isJavas)
  val kept = javas.filterValues { it.isNotEmpty() }.entries.toList()
  val env = LinkedHashMap<String, String>()
  // Only where there is one: Java says a line of its own for each that is there, also an empty one.
  for (name in javas.keys) env[name] = ""
  env[RUN_KEPT_COUNT_ENV] = kept.size.toString()
  kept.forEachIndexed { index, (name, value) -> env["$RUN_KEPT_ENV${index + 1}"] = "$name=$value" }
  env += mapOf(RUN_FOLDER_ENV to realFolder, RUN_INODE_ENV to identity, RUN_FILE_ENV to commandFile)
  return GuardedRun(smallJava(java, jar, listOf("--enable-native-access=ALL-UNNAMED")) + "j3.run.Guard", env)
}

/** [windowsGuard] with the Java and the jar of this j3; an [IOException] when one of them is not there. */
internal fun ownGuard(realFolder: String, identity: String, commandFile: String, environment: Map<String, String>): GuardedRun {
  val java = ownJava()
  val jar = guardJar()
  if (jar == null || !Files.exists(jar) || !Files.isRegularFile(java)) throw IOException("the program that looks at the folder is not there")
  return windowsGuard(realFolder, identity, commandFile, environment, java, jar)
}

/** [ownGuard] for a setup command: its environment is the whole one of the process, made of [environment]. */
internal fun ownSetupGuard(realFolder: String, identity: String, commandFile: String, environment: Map<String, String>): GuardedRun {
  val run = ownGuard(realFolder, identity, commandFile, environment)
  return GuardedRun(run.argv, setupEnvironment(environment, run.env))
}

/** The whole [environment] of a setup command's guard, with what the guard is [told]: no option of Java is in it, also no empty one. */
internal fun setupEnvironment(environment: Map<String, String>, told: Map<String, String>): Map<String, String> =
  environment.filterKeys { !isGuards(it) } + told.filterKeys { !isJavas(it) }

/** [mine] with [added], in which a name of other letters is the same name: a process has one `Path`. */
internal fun windowsEnvironment(mine: Map<String, String>, added: Map<String, String>): Map<String, String> =
  mine.filterKeys { name -> added.keys.none { it.equals(name, ignoreCase = true) } } + added

private val kernel by lazy { Native.load("kernel32", WindowsFileApi::class.java) }

private const val READ_ATTRIBUTES = 0x80
private const val SHARE_ALL = 7
private const val OPEN_EXISTING = 3
private const val FOLDER_AND_NO_LINK = 0x02200000
private const val ATTRIBUTE_TAG_INFO = 9
private const val FILE_ID_INFO = 18
private const val DIRECTORY = 0x10
private const val REPARSE_POINT = 0x400

/** [folderIdentity] on Windows, in the words [Guard] uses: the number of the disk and the two halves of the folder's own. Null for a link and for what is no folder. */
internal fun windowsFolderIdentity(folder: Path, api: WindowsFileApi = kernel): String? {
  val handle = api.CreateFileW(WString(folder.toAbsolutePath().toString()), READ_ATTRIBUTES, SHARE_ALL, null, OPEN_EXISTING, FOLDER_AND_NO_LINK, null) ?: return null
  if (Pointer.nativeValue(handle) == -1L) return null
  try {
    return Memory(24).use { info ->
      if (api.GetFileInformationByHandleEx(handle, ATTRIBUTE_TAG_INFO, info, 8) == 0) return null
      val attributes = info.getInt(0)
      if (attributes and DIRECTORY == 0 || attributes and REPARSE_POINT != 0) return null
      if (api.GetFileInformationByHandleEx(handle, FILE_ID_INFO, info, 24) == 0) return null
      if (info.getLong(8) == 0L && info.getLong(16) == 0L) return null
      listOf(0L, 8L, 16L).joinToString(":") { java.lang.Long.toHexString(info.getLong(it)) }
    }
  }
  finally {
    api.CloseHandle(handle)
  }
}
