package j3.disk

import java.io.IOException
import java.nio.file.InvalidPathException

/** The names of devices: Windows gives them to no file, also with an ending after them. */
private val DEVICES = Regex("(?i)(CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|(COM|LPT)[0-9¹²³])( *[.:].*| *)")

/** The short name that Windows can give to `.git`. */
private val SHORT_GIT = Regex("(?i)git~[0-9]+")

/**
 * Why Windows cannot hold a file or folder of the [name], as the end of a sentence that starts with the name; null
 * when it can. The system's own calls take some of these names, and other programs could not open or delete the file then.
 */
fun windowsNameProblem(name: String): String? = when {
  name.isEmpty() || name == "." || name == ".." -> "is not the name of a file"
  name.length > 255 -> "is too long for Windows"
  name.any { it.code < 0x20 || it in "<>:\"/\\|?*" } -> "has a character that a name on Windows cannot have"
  name.endsWith('.') || name.endsWith(' ') -> "ends in a dot or a blank, which Windows does not keep"
  DEVICES.matches(name) -> "is the name of a device on Windows"
  else -> null
}

/** Whether [a] and [b] are one name in a folder: on [windows] without regard to case, elsewhere by their letters. */
fun sameName(a: String, b: String, windows: Boolean = j3.agents.ON_WINDOWS): Boolean = a.equals(b, ignoreCase = windows)

/**
 * Whether [name] leads to the `.git` of a folder. On [windows] these do too: a dot or blank at the end, a stream of
 * it (`.git::$INDEX_ALLOCATION`), and its short name `git~1`.
 */
fun isGitName(name: String, windows: Boolean = j3.agents.ON_WINDOWS): Boolean {
  if (name.equals(".git", ignoreCase = true)) return true
  if (!windows) return false
  val plain = name.substringBefore(':').trimEnd('.', ' ')
  return plain.equals(".git", ignoreCase = true) || SHORT_GIT.matches(plain)
}

/** [name] when it names one entry of a folder. A `:` would lead to a stream of a file, and a slash to another folder. */
internal fun entryName(name: String): String {
  if (name.isEmpty() || name == "." || name == ".." || name.any { it == '/' || it == '\\' || it == ':' || it == '\u0000' }) {
    throw IOException("$name is not the name of one file")
  }
  return name
}

/** [name] when it names one entry and Windows can hold a new file of that name. */
internal fun newName(name: String): String {
  windowsNameProblem(name)?.let { throw IOException("$name $it") }
  return name
}

/** The whole Windows path [path] as the calls of the system's core take it. */
internal fun coreName(path: String): String = when {
  path.startsWith("\\\\?\\") -> "\\??\\" + path.substring(4)
  path.startsWith("\\\\.\\") -> throw InvalidPathException(path, "it is a device")
  path.startsWith("\\\\") -> "\\??\\UNC\\" + path.substring(2)
  else -> "\\??\\$path"
}
