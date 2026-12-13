package j3.agents

import j3.projects.GUARDED_HOME_FOLDERS
import j3.projects.VOLUMES
import j3.projects.isIn
import j3.projects.normalPath

/**
 * Whether the search for a program passes over the PATH entry [entry]: it lies under [VOLUMES] (a network volume or
 * another disk) or in a guarded folder of [home] ([GUARDED_HOME_FOLDERS]), where macOS asks the user before j3 may
 * read. Decided by the path as written, made normal, before anything is read: a link is not followed.
 */
fun skippedPathEntry(entry: String, home: String = System.getProperty("user.home")): Boolean {
  if (!entry.startsWith("/")) return false
  val folder = normalPath(entry)
  val own = normalPath(home)
  return isIn(folder, VOLUMES) || GUARDED_HOME_FOLDERS.any { isIn(folder, "$own/$it") }
}

/** The entries of the PATH string [path] that the search passes over ([skippedPathEntry]), each once, in their order. */
fun skippedPathEntries(path: String?, home: String = System.getProperty("user.home")): List<String> =
  path.orEmpty().split(':').filter { it.isNotEmpty() && skippedPathEntry(it, home) }.distinct()

/**
 * The line of Settings › Agents about the [skipped] entries (board `PathSkip`), with the home folder as `~`; null when
 * none was passed over.
 */
fun pathSkipLine(skipped: List<String>, home: String = System.getProperty("user.home")): String? {
  if (skipped.isEmpty()) return null
  val own = normalPath(home)
  val named = skipped.joinToString(", ") { entry -> normalPath(entry).let { if (isIn(it, own)) "~" + it.removePrefix(own) else it } }
  val count = if (skipped.size == 1) "1 folder" else "${skipped.size} folders"
  return "j3 did not look in $count of your PATH: $named. macOS asks before an app reads them. " +
         "To use a program there, press Locate… on its row, or give its full path in Configure."
}
