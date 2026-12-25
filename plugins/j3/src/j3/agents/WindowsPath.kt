package j3.agents

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/*
 * The PATH on Windows as it is now, and the folders of the makers' installers (#113). A program keeps the PATH that it was
 * started with, and an installer writes the new one into the registry: j3 reads it there after an install.
 */

/** The PATH of the system and then of the user, as Windows builds it for a new program. [read] gives what the registry has for the system (true) and the user. Null: neither. */
internal fun windowsPathNow(env: Map<String, String> = System.getenv(), read: (system: Boolean) -> String? = ::registryPath): String? =
  listOfNotNull(read(true), read(false)).filter { it.isNotBlank() }.joinToString(";") { expanded(it.trim(';'), env) }.ifEmpty { null }

private val VARIABLE = Regex("%([^%;]+)%")

/** [text] with the value of each `%NAME%` that [env] has, in any letters. Another one stays as it is, as in Windows. */
private fun expanded(text: String, env: Map<String, String>): String =
  VARIABLE.replace(text) { found -> env.entries.firstOrNull { it.key.equals(found.groupValues[1], ignoreCase = true) }?.value ?: found.value }

private const val SYSTEM_KEY = "SYSTEM\\CurrentControlSet\\Control\\Session Manager\\Environment"
private const val USER_KEY = "Environment"

private fun registryPath(system: Boolean): String? = try {
  val (root, key) = if (system) WinReg.HKEY_LOCAL_MACHINE to SYSTEM_KEY else WinReg.HKEY_CURRENT_USER to USER_KEY
  if (Advapi32Util.registryValueExists(root, key, "Path")) Advapi32Util.registryGetStringValue(root, key, "Path") else null
}
catch (_: com.sun.jna.platform.win32.Win32Exception) {
  null
}

/** The folder of WinGet's own programs, and what the folder of Claude Code in it begins with. Its end names the list that it came from. */
private const val WINGET_PACKAGES = "Microsoft\\WinGet\\Packages"
private const val WINGET_CLAUDE = "Anthropic.ClaudeCode_"

/** Where the makers' installers for Windows put their programs, under `%LOCALAPPDATA%` ([local]): a PATH that is not new yet does not have them. [names] lists a folder. */
internal fun windowsInstallFolders(local: String, names: (String) -> List<String> = ::folderNames): List<String> {
  val top = local.trimEnd('\\', '/')
  val packages = "$top\\$WINGET_PACKAGES"
  return listOf("$top\\Programs\\OpenAI\\Codex\\bin", "$top\\agy\\bin") + names(packages).filter { it.startsWith(WINGET_CLAUDE, ignoreCase = true) }.sorted().map { "$packages\\$it" }
}

private fun folderNames(folder: String): List<String> = try {
  Files.newDirectoryStream(Path.of(folder)).use { all -> all.map { it.fileName.toString() } }
}
catch (_: IOException) {
  emptyList()
}
catch (_: InvalidPathException) {
  emptyList()
}

/** Whether WinGet can be called by the user of [env]. Its program is a mark of the system and no regular file, so that its name is all that is looked at. */
internal fun hasWinGet(env: Map<String, String>): Boolean {
  val folders = pathOf(env, windows = true).orEmpty().split(';') + listOfNotNull(env["LOCALAPPDATA"]?.let { "$it\\Microsoft\\WindowsApps" })
  return folders.any { folder ->
    folder.isNotEmpty() && try { Files.exists(Path.of(folder).resolve("winget.exe"), java.nio.file.LinkOption.NOFOLLOW_LINKS) } catch (_: InvalidPathException) { false }
  }
}

/** The `System32` of this Windows. */
private fun system32(env: Map<String, String>): String =
  "${(env.entries.firstOrNull { it.key.equals("SystemRoot", ignoreCase = true) }?.value ?: "C:\\Windows").trimEnd('\\')}\\System32"

/** Windows PowerShell, which each Windows has, by its whole path. */
internal fun windowsPowerShell(env: Map<String, String>): String = system32(env) + "\\WindowsPowerShell\\v1.0\\powershell.exe"

private val WORD = Regex("\"([^\"]*)\"|\\S+")

/**
 * What a terminal starts for [command] on Windows: a line of PowerShell is the one argument of PowerShell, any other is run by
 * `cmd`. There each word is an argument of its own, one in quotes without them: Windows gets them as one line, with the
 * quotes put back where a blank is, and that line is the maker's.
 */
internal fun windowsInstallArgv(command: MakerCommand, env: Map<String, String>): List<String> =
  if (command.powershell) listOf(windowsPowerShell(env), "-NoLogo", "-NoProfile", "-Command", command.command)
  else listOf(system32(env) + "\\cmd.exe", "/d", "/c") + WORD.findAll(command.command).map { if (it.value.startsWith('"')) it.groupValues[1] else it.value }
