package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.ui.kit.KitColor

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
  data class File(
    val change: FileChange, val name: String, val viewed: Boolean, val folder: String = "",
    /** In a place of several repositories: the root of the repository of the file. The path of [change] is then the path in the folder of the thread. */
    val repo: String? = null,
  ) : ChangeRow

  /**
   * The head of one repository, in a place of several: [label] is `backend · main · 3 files`. [note] stands in
   * place of its files: a problem, or that it is not read. Its files are left out while it is not [open].
   */
  data class Repo(val root: String, val label: String, val note: String?, val open: Boolean) : ChangeRow

  /**
   * The recorded commit of the submodule at [path] of the repository [root] is another now: [text] says so. A
   * commit of the repository takes the pointer only while the row is [ticked].
   */
  data class Pointer(val root: String, val path: String, val text: String, val ticked: Boolean) : ChangeRow
}

/** The key of the head of the repository at [root] among the closed groups of a thread. */
fun repoKey(root: String): String = "repo:$root"

/** The key of the pointer of the submodule at [path] of the repository at [root] among the pointers that are not ticked. */
fun pointerKey(root: String, path: String): String = "$root/$path"

/**
 * The rows of Changes for a place of several repositories: for each repository of [all] with something to show its
 * head ([j3.changes.repoHeads]), then its moved pointers, then its files as [changeTree] lists them. A file is
 * named by its path in its repository, and known by its path in [folder], the folder of the thread: it is opened
 * and marked as viewed by that path. A group is closed by its path in [folder] too, so the same folder name in two
 * repositories is two groups.
 */
fun repoRows(
  all: List<j3.changes.RepoChanges>, repos: List<j3.repos.Repo>, folder: String, grouped: Boolean, collapsed: Set<String>, viewed: Set<String>, pointersOff: Set<String>,
): List<ChangeRow> {
  val heads = j3.changes.repoHeads(all, repos).associateBy { it.root }
  val rows = ArrayList<ChangeRow>()
  for (read in all) {
    val head = heads[read.repo.root] ?: continue
    val open = repoKey(head.root) !in collapsed
    rows += ChangeRow.Repo(head.root, head.label, head.note, open)
    if (!open || head.note != null) continue
    // The path of the repository in the folder of the thread, with a slash at its end; empty for the folder itself.
    val prefix = read.repo.root.removePrefix(folder).trim('/').let { if (it.isEmpty()) "" else "$it/" }
    rows += read.pointers.map { ChangeRow.Pointer(head.root, it.path, j3.changes.pointerText(it), pointerKey(head.root, it.path) !in pointersOff) }
    val files = read.changes?.files.orEmpty()
    val inside = changeTree(files, grouped, collapsed.filter { it.startsWith(prefix) }.mapTo(HashSet()) { it.removePrefix(prefix) }, viewed.filter { it.startsWith(prefix) }.mapTo(HashSet()) { it.removePrefix(prefix) })
    rows += inside.map { row ->
      when (row) {
        is ChangeRow.Folder -> row.copy(key = prefix + row.key)
        is ChangeRow.File -> row.copy(change = row.change.copy(path = prefix + row.change.path), repo = head.root)
        else -> row
      }
    }
  }
  return rows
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

/**
 * The letter a row says for a status: `M`, `A`, `D` or `R`. The reader does not report renames yet, so `R` is not
 * drawn now. A new file that git does not track is still an `A`.
 */
fun statusLetter(kind: ChangeKind): String = when (kind) {
  ChangeKind.ADDED -> "A"
  ChangeKind.MODIFIED -> "M"
  ChangeKind.DELETED -> "D"
  ChangeKind.RENAMED -> "R"
}

/** The word for [statusLetter]: the tooltip and the accessible text of the letter. An [untracked] file says so: `Added, untracked`. */
fun statusWord(kind: ChangeKind, untracked: Boolean = false): String {
  val word = when (kind) {
    ChangeKind.ADDED -> "Added"
    ChangeKind.MODIFIED -> "Modified"
    ChangeKind.DELETED -> "Deleted"
    ChangeKind.RENAMED -> "Renamed"
  }
  return if (untracked) "$word, untracked" else word
}

/** Whether Changes lists files in groups at the start: only when the saved choice [saved] is `true`. No saved choice means a flat list. */
fun groupedAtStart(saved: String?): Boolean = saved == "true"

/**
 * [folder] cut from its left side with a `…` until [fits] says yes, so the nearest folders stay: `…/ui/chat`. When
 * not even the last folder fits, the end of that folder is cut too. The text is empty when not even a `…` fits.
 * Right-to-left layout is out of scope.
 */
fun cutFolder(folder: String, fits: (String) -> Boolean): String {
  if (fits(folder)) return folder
  val names = folder.split('/')
  for (keep in names.size - 1 downTo 1) {
    val text = "…/" + names.takeLast(keep).joinToString("/")
    if (fits(text)) return text
  }
  val last = j3.ui.diff.graphemes(names.last())
  for (length in last.size - 1 downTo 0) {
    val text = "…/" + last.take(length).joinToString("") + "…"
    if (fits(text)) return text
  }
  return if (fits("…")) "…" else ""
}

/** [text] cut at its end with a `…` until [fits] says yes. Empty when not even the `…` fits. The cut is between whole characters. Left-to-right text only. */
fun cutEnd(text: String, fits: (String) -> Boolean): String {
  if (fits(text)) return text
  val parts = j3.ui.diff.graphemes(text)
  for (length in parts.size - 1 downTo 0) {
    val cut = parts.take(length).joinToString("") + "…"
    if (fits(cut)) return cut
  }
  return ""
}

/** The ground a row of Changes stands on. */
enum class RowGround { PLAIN, HOVER, SELECTED }

/** Selection stays visible when the list loses keyboard focus. */
fun rowGround(ground: RowGround, active: Boolean = true): KitColor = when (ground) {
  RowGround.PLAIN -> KitColor.SurfaceIsland
  RowGround.HOVER -> KitColor.SurfaceControl
  RowGround.SELECTED -> if (active) KitColor.Selection else KitColor.SelectionQuiet
}

fun dimInk(ground: RowGround): KitColor = if (ground == RowGround.SELECTED) KitColor.InkOnSelectionMuted else KitColor.InkMuted

/** The signs distinguish the counts on a selection, where both use the normal text ink. */
fun countInk(ground: RowGround, added: Boolean): KitColor = when {
  ground == RowGround.SELECTED -> KitColor.Ink
  added -> KitColor.Success
  else -> KitColor.Danger
}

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

/** The actions of Changes that the More menu of the header holds, with Read again: each keeps its id and its key. */
val CHANGES_HEADER_IDS: List<String> = listOf(CHANGES_REFRESH, CHANGES_GROUP, CHANGES_EXPAND_ALL, CHANGES_COLLAPSE_ALL)

/** What the scopes of a header are drawn as: always the select ([j3.ui.Control.SELECT]), at every width and for any number of scopes. */
fun headerControl(): j3.ui.Control = j3.ui.Control.SELECT

/**
 * The four actions of the header of Changes: Read again, and the three of the More menu that fold the list. [thread] is false with no thread in front and for a thread with no
 * project: then none is drawn. [grouped] says the files are in groups, and [groups] how many groups there are.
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
    ActionView(CHANGES_REFRESH, "refresh", named(CHANGES_REFRESH, "Read again"), true),
    ActionView(CHANGES_GROUP, "group", named(CHANGES_GROUP, "Group by folder"), true),
    folds(CHANGES_EXPAND_ALL, "expandAll", "Expand all", "Expand all"),
    folds(CHANGES_COLLAPSE_ALL, "collapseAll", "Collapse all", "Collapse all"),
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
      is ChangeRow.Repo -> rows.indexOfFirst { it is ChangeRow.Repo && it.root == standing.root }
      is ChangeRow.Pointer -> rows.indexOfFirst { it is ChangeRow.Pointer && it.root == standing.root && it.path == standing.path }
    }
    if (still >= 0) return still
  }
  return if (selected == null) -1 else rows.indexOfFirst { it is ChangeRow.File && it.change.path == selected }
}
