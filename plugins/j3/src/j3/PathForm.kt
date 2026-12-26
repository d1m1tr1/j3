package j3

import j3.agents.ON_WINDOWS
import java.nio.file.Path

/** The start of a whole Windows path in the form of [pathForm]: a drive with its slash, or a share. */
private val WINDOWS_ROOT = Regex("^([A-Za-z]:/|//[^/])")

/** The start of a Windows path that names its drive. */
private val DRIVE = Regex("^[a-z]:")

/** What Windows puts in front of a path that may be long, in the form with slashes. */
private const val LONG = "//?/"
private const val LONG_SHARE = "//?/UNC/"

/**
 * [path] in the one form that j3 holds, compares and stores. On [windows] that is `C:/work/shop`: slashes, a capital
 * for the drive, `//server/share` for a share, and no prefix of a long path. On any other system it is [path] itself,
 * where `\` is a character of a name.
 *
 * Give a path this form where it comes into j3: from the user, a file of j3's, an agent, or a [Path].
 * `Path.of` turns the form back into the system's own path, for a program and for the disk.
 */
fun pathForm(path: String, windows: Boolean = ON_WINDOWS): String {
  if (!windows) return path
  val slashed = path.replace('\\', '/')
  val plain = when {
    slashed.startsWith(LONG_SHARE, ignoreCase = true) -> "//" + slashed.substring(LONG_SHARE.length)
    slashed.startsWith(LONG) -> slashed.substring(LONG.length)
    else -> slashed
  }
  return if (DRIVE.containsMatchIn(plain)) plain.replaceFirstChar(Char::uppercaseChar) else plain
}

/** The text of this path in the form of [pathForm]. */
fun Path.form(): String = pathForm(toString())

/** The home folder of the user in the form of [pathForm]. */
fun userHome(): String = pathForm(System.getProperty("user.home").orEmpty())

/** Whether [path] starts at a root: `/`, and on [windows] a drive with its slash or a share. */
fun isWholePath(path: String, windows: Boolean = ON_WINDOWS): Boolean =
  if (windows) WINDOWS_ROOT.containsMatchIn(pathForm(path, windows = true)) else path.startsWith("/")

/** [path], in the form of [pathForm], without the slashes at its end. A root keeps its slash: `/`, and on [windows] `C:/`. */
fun noEndSlash(path: String, windows: Boolean = ON_WINDOWS): String {
  val cut = path.trimEnd('/')
  return if (cut.isEmpty()) "/" else if (windows && cut.length == 2 && cut[1] == ':') "$cut/" else cut
}

/** Whether [path] lies below [folder], by their texts in the form of [pathForm]. The folder itself does not. */
fun liesInFolder(path: String, folder: String): Boolean = path != folder && path.startsWith(if (folder.endsWith("/")) folder else "$folder/")

/**
 * The whole path [path] in the form of [pathForm], without `.`, `..`, doubled slashes and a slash at its end. Only
 * its text is looked at. A step above the root stays at the root, which for a share is `//server/share`.
 */
fun plainPath(path: String, windows: Boolean = ON_WINDOWS): String {
  val form = pathForm(path, windows)
  val share = windows && form.startsWith("//")
  // The names that no step goes above: the drive, or the server and its share.
  val kept = if (share) 2 else if (windows) 1 else 0
  val names = ArrayList<String>()
  for (name in form.split('/')) {
    when (name) {
      "", "." -> {}
      ".." -> if (names.size > kept) names.removeAt(names.lastIndex)
      else -> names += name
    }
  }
  val text = names.joinToString("/")
  return when {
    share -> "//$text"
    windows -> if (names.size == 1) "$text/" else text
    else -> "/$text"
  }
}

/**
 * [path] as the user reads it: on [windows] a whole path, and one from the home folder `~`, with `\`. A path inside a
 * folder keeps the slashes that git writes. For the eye and the clipboard only: j3 holds [pathForm].
 */
fun shownFullPath(path: String, windows: Boolean = ON_WINDOWS): String =
  if (windows && (path.startsWith("~/") || isWholePath(path, windows = true))) path.replace('/', '\\') else path
