package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange

/** One row of the list of Changes: a group of files in a folder, or a file. */
sealed interface ChangeRow {
  /**
   * A group. [key] is the first folder of its files and names the group for as long as it has files. [label] is
   * the longest folder that all its files share. [count] is the number of its files, also while it is closed.
   */
  data class Folder(val key: String, val label: String, val count: Int, val open: Boolean) : ChangeRow

  /**
   * A file. [name] is what the row says: the path below the label of its group, or the name of the file in a list
   * without groups. [folder] is said dim beside the name in a list without groups, and is empty in a group.
   */
  data class File(val change: FileChange, val name: String, val viewed: Boolean, val folder: String = "") : ChangeRow
}

/** The group of the file at [path]: its first folder. Null for a file at the top of the thread's folder. */
fun groupOf(path: String): String? = path.substringBefore('/', "").takeIf { it.isNotEmpty() }

/** The groups that [files] make. */
fun groupKeys(files: List<FileChange>): Set<String> = files.mapNotNullTo(LinkedHashSet()) { groupOf(it.path) }

/** The closed groups after a click on the group [key]: an open group closes, and a closed group opens. */
fun toggled(collapsed: Set<String>, key: String): Set<String> = if (key in collapsed) collapsed - key else collapsed + key

/** The longest folder that all of [paths] lie in, without a `/` at its end. Each path has a folder. */
private fun sharedFolder(paths: List<String>): String {
  var shared = paths.first().substringBeforeLast('/').split('/')
  for (path in paths.drop(1)) {
    val folders = path.substringBeforeLast('/').split('/')
    var same = 0
    while (same < shared.size && same < folders.size && shared[same] == folders[same]) same++
    shared = shared.take(same)
  }
  return shared.joinToString("/")
}

private val BY_LETTERS: Comparator<String> = String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder())

/**
 * The rows of Changes for [files], in the order they are drawn. [viewed] are the paths with a tick.
 *
 * [grouped]: one group for each first folder, in the order of the alphabet. The row of a group names the longest
 * folder its files share, and each file is named by its path below that folder. The files of a group in [collapsed]
 * are left out. The files at the top of the thread's folder come after the groups and are in no group.
 *
 * Not [grouped]: one list in the order of the names of the files, each with its folder beside it.
 */
fun changeTree(files: List<FileChange>, grouped: Boolean, collapsed: Set<String>, viewed: Set<String>): List<ChangeRow> {
  if (!grouped) {
    return files.map { ChangeRow.File(it, it.path.substringAfterLast('/'), it.path in viewed, it.path.substringBeforeLast('/', "")) }
      .sortedWith(compareBy<ChangeRow.File, String>(BY_LETTERS) { it.name }.thenBy(BY_LETTERS) { it.change.path })
  }
  val rows = ArrayList<ChangeRow>()
  val groups = files.filter { groupOf(it.path) != null }.groupBy { groupOf(it.path)!! }
  for (key in groups.keys.sortedWith(BY_LETTERS)) {
    val members = groups.getValue(key)
    val label = sharedFolder(members.map { it.path })
    val open = key !in collapsed
    rows += ChangeRow.Folder(key, label, members.size, open)
    if (open) rows += members.map { ChangeRow.File(it, it.path.removePrefix("$label/"), it.path in viewed) }.sortedWith(compareBy(BY_LETTERS) { it.name })
  }
  rows += files.filter { groupOf(it.path) == null }.map { ChangeRow.File(it, it.path, it.path in viewed) }.sortedWith(compareBy(BY_LETTERS) { it.name })
  return rows
}

/** The lines of one changed file as its row says them: the added ones, drawn green, and the removed ones, drawn red. */
fun changeCounts(change: FileChange): Pair<String?, String?> = when {
  change.binary -> null to null
  change.kind == ChangeKind.ADDED -> "+${change.added}" to null
  change.kind == ChangeKind.DELETED -> null to "−${change.removed}"
  else -> "+${change.added}" to "−${change.removed}"
}

/** The dim word a row says in place of counts: a binary file has no lines to count. */
fun changeWord(change: FileChange): String? = if (change.binary) "binary" else null

/** What kind of folder a row of Changes stands for: its icon is blue for sources, green for tests and grey for anything else. */
enum class FolderTone { SOURCE, TEST, OTHER }

private val TEST_FOLDERS = setOf("test", "tests", "__tests__", "spec", "specs")
private val SOURCE_FOLDERS = setOf("src", "source", "sources", "lib", "app", "main", "pkg", "cmd", "internal")

/** `testSrc`, `test-utils`, `test_data`: the word test and then a new word. `androidTest`, `integrationTests`: a word and then Test. */
private val TEST_PREFIX = Regex("^test[A-Z_-].*|^.*[a-z]Tests?$")

/**
 * The kind of the folder at [path], by the names of its folders. A folder of tests anywhere in the path makes it a
 * folder of tests: `src/test/kotlin` holds tests. A name that only begins like one of these words is neither.
 */
fun folderTone(path: String): FolderTone {
  val names = path.split('/').filter { it.isNotEmpty() }
  return when {
    names.any { it.lowercase() in TEST_FOLDERS || TEST_PREFIX.matches(it) } -> FolderTone.TEST
    names.any { it.lowercase() in SOURCE_FOLDERS } -> FolderTone.SOURCE
    else -> FolderTone.OTHER
  }
}

const val CHANGES_REFRESH = "j3.Changes.Refresh"
const val CHANGES_GROUP = "j3.Changes.GroupByFolder"
const val CHANGES_EXPAND_ALL = "j3.Changes.ExpandAll"
const val CHANGES_COLLAPSE_ALL = "j3.Changes.CollapseAll"

/** The actions of the header of Changes, in the order their buttons are drawn. */
val CHANGES_HEADER_IDS: List<String> = listOf(CHANGES_REFRESH, CHANGES_GROUP, CHANGES_EXPAND_ALL, CHANGES_COLLAPSE_ALL)

/** How the header of Changes offers its four actions: as icons, or as entries of the menu of the window. */
enum class HeaderShown { ICONS, MENU }

/**
 * The room of the header that neither the scope nor the four icons take, at a scale of one: the title, the gaps,
 * and the two buttons of the window itself (its menu and Hide).
 */
const val HEADER_FIXED = 150

/** The room one icon of the header takes, at a scale of one. */
const val HEADER_ICON = 26

/**
 * Whether a header that is [width] wide has room for the four icons beside a scope label that is [labelWidth]
 * wide. Where it has not, the icons go into the menu: the label is never cut. Both widths are at a scale of one.
 * A [width] of zero is a window that is not laid out yet, and says nothing.
 */
fun headerFits(width: Int, labelWidth: Int): HeaderShown =
  if (width <= 0 || width >= HEADER_FIXED + labelWidth + CHANGES_HEADER_IDS.size * HEADER_ICON) HeaderShown.ICONS else HeaderShown.MENU

/**
 * The icon buttons of the header of Changes. [thread] is false with no thread in front and for a thread with no
 * project: then no button is drawn. [grouped] says the files are in groups, and [groups] how many groups there are.
 * [shortcuts] gives the key of an action id as text.
 */
fun changesHeaderActions(thread: Boolean, grouped: Boolean, groups: Int, shortcuts: Map<String, String> = emptyMap()): List<ActionView> {
  if (!thread) return emptyList()
  fun named(id: String, name: String) = shortcuts[id]?.takeIf { it.isNotBlank() }?.let { "$name  $it" } ?: name
  val why = when {
    !grouped -> "group the files by folder first"
    groups == 0 -> "no changed file is in a folder"
    else -> null
  }
  fun folds(id: String, icon: String, name: String, subject: String) = ActionView(id, icon, named(id, name), why == null, why?.let { "$subject: $it" })
  return listOf(
    ActionView(CHANGES_REFRESH, "refresh", named(CHANGES_REFRESH, "Refresh"), true),
    ActionView(CHANGES_GROUP, "group", named(CHANGES_GROUP, "Group by Folder"), true),
    folds(CHANGES_EXPAND_ALL, "expandAll", "Expand All", "Expand all"),
    folds(CHANGES_COLLAPSE_ALL, "collapseAll", "Collapse All", "Collapse all"),
  )
}

/**
 * The row of [rows] that is picked, or -1. The row the user stands on ([standing]: a group, or a file reached with
 * the arrow keys) stays picked while the list is only read again. When the user [navigated] (another file was asked
 * for, or another thread is shown) the row of the [selected] file is picked, as it is when the user stands on no row
 * or the row is gone.
 */
fun pickedRow(rows: List<ChangeRow>, standing: ChangeRow?, selected: String?, navigated: Boolean): Int {
  if (standing != null && !navigated) {
    val still = when (standing) {
      is ChangeRow.Folder -> rows.indexOfFirst { it is ChangeRow.Folder && it.key == standing.key }
      is ChangeRow.File -> rows.indexOfFirst { it is ChangeRow.File && it.change.path == standing.change.path }
    }
    if (still >= 0) return still
  }
  return if (selected == null) -1 else rows.indexOfFirst { it is ChangeRow.File && it.change.path == selected }
}
