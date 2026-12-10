package j3.ui.right

import j3.changes.ChangeKind
import j3.agents.ToolStatus
import j3.changes.FileChange
import j3.threads.TranscriptItem
import j3.ui.chat.matchFiles

/** How a file is shown under the tree. */
enum class PreviewKind { TEXT, TOO_LARGE, BINARY }

/** What to show for a file of [sizeBytes]. The size is asked first: it is known without opening the file. */
fun previewKind(sizeBytes: Long, isBinary: Boolean, maxBytes: Long = MAX_SHOWN_BYTES): PreviewKind = when {
  sizeBytes > maxBytes -> PreviewKind.TOO_LARGE
  isBinary -> PreviewKind.BINARY
  else -> PreviewKind.TEXT
}

/** What the preview says in place of a file that is not shown as text. */
fun previewMessage(kind: PreviewKind): String? = when (kind) {
  PreviewKind.TOO_LARGE -> "Too large to preview"
  PreviewKind.BINARY -> "Binary file"
  PreviewKind.TEXT -> null
}

/**
 * Whether a file of [name] opens in a tab of its own kind: the picture tab or the PDF tab, by the ending of the
 * name. Such a tab reads the file itself, with its own limits. The rule for text does not apply to it.
 */
fun opensInOwnTab(name: String): Boolean = j3.ui.files.isPictureName(name) || j3.ui.files.isPdfName(name)

const val MENU_OPEN = "Open"
const val MENU_EDIT = "Edit File"
const val MENU_ADD = "Add File to Message"
const val MENU_COPY_PATH = "Copy Path"

/**
 * The entries of the menu of a file row, for a file of [name]. A picture and a PDF have no `Edit File`: their tab
 * shows the file, and has no text to change.
 */
fun fileMenu(name: String): List<String> = listOf(MENU_OPEN, MENU_EDIT, MENU_ADD, MENU_COPY_PATH).filter { it != MENU_EDIT || !opensInOwnTab(name) }

/** What the Files window lists. */
enum class FilesShow(val label: String) { ALL("All"), CHANGED("Changed"), THREAD("This thread") }

/** How git sees a file that is listed: its name is drawn in the colour of this. */
enum class FileStatus { ADDED, MODIFIED, IGNORED }

private fun statusOf(kind: ChangeKind): FileStatus? = when (kind) {
  ChangeKind.ADDED -> FileStatus.ADDED
  ChangeKind.MODIFIED, ChangeKind.RENAMED -> FileStatus.MODIFIED
  ChangeKind.DELETED -> null
}

/**
 * The entries of the switch over the tree: `All`, `Changed 18`, `This thread`. [changed] is null in a folder that is
 * no repository: it has no Changed. A thread that touched no file, and a place that is no thread, has no This thread.
 */
fun showLabels(changed: Int?, hasThreadFiles: Boolean): List<Pair<FilesShow, String>> = buildList {
  add(FilesShow.ALL to FilesShow.ALL.label)
  if (changed != null) add(FilesShow.CHANGED to "${FilesShow.CHANGED.label} $changed")
  if (hasThreadFiles) add(FilesShow.THREAD to FilesShow.THREAD.label)
}

/** The entries of the switch as tabs ([j3.ui.TabWord]): those of [showLabels], the count of Changed beside its word. */
fun showTabs(changed: Int?, hasThreadFiles: Boolean): List<Pair<FilesShow, j3.ui.TabWord>> =
  showLabels(changed, hasThreadFiles).map { (show, _) -> show to j3.ui.TabWord(show.label, changed.takeIf { show == FilesShow.CHANGED }) }

/**
 * The paths among [paths] that [show] lists, in the order of [paths]. Changed: the added and the modified files
 * that are there. This thread: the files the thread [touched] that are there. A file that is gone has no row.
 */
fun shownPaths(show: FilesShow, paths: List<String>, changes: List<FileChange>, touched: Set<String>): List<String> = when (show) {
  FilesShow.ALL -> paths
  FilesShow.CHANGED -> {
    val changed = changes.filter { it.kind != ChangeKind.DELETED }.mapTo(HashSet()) { it.path }
    paths.filter { it in changed }
  }
  FilesShow.THREAD -> paths.filter { it in touched }
}

/** How many rows Changed shows: what its entry of the switch counts. */
fun changedCount(paths: List<String>, changes: List<FileChange>): Int = shownPaths(FilesShow.CHANGED, paths, changes, emptySet()).size

private val TOUCHING_KINDS = setOf("read", "edit", "move", "delete")

/**
 * [path] as the agent wrote it, from the top of [folder] with `/` between the names; null when it is not below the
 * folder. `..` is resolved in the text alone: the disk is not read, so a link is not known here.
 */
internal fun relativeInFolder(path: String, folder: String): String? {
  if (path.isEmpty()) return null
  val top = folder.trimEnd('/')
  val below = when {
    !path.startsWith("/") -> path
    path.startsWith("$top/") -> path.substring(top.length + 1)
    else -> return null
  }
  val names = ArrayList<String>()
  for (name in below.split('/')) when (name) {
    "", "." -> {}
    ".." -> if (names.isEmpty()) return null else names.removeAt(names.size - 1)
    else -> names += name
  }
  return names.takeIf { it.isNotEmpty() }?.joinToString("/")
}

/**
 * The files the conversation [items] read, edited, moved or deleted, as paths from the top of [folder]: of every
 * call that did not fail, its own and its subagents'. A path outside the folder is left out. Given the conversation
 * as it is shown, what a rewind cut away does not count.
 */
fun threadFiles(items: List<TranscriptItem>, folder: String): Set<String> {
  val found = LinkedHashSet<String>()
  for (item in items) {
    if (item !is TranscriptItem.ToolCall || item.kind !in TOUCHING_KINDS || item.status == ToolStatus.FAILED) continue
    for (path in item.paths + listOfNotNull(item.diff?.path)) relativeInFolder(path, folder)?.let { found += it }
  }
  return found
}

/** The colours of a type mark: its ground and its letters. */
enum class MarkTone { BLUE, VIOLET, GREEN, AMBER, GREY }

/** The small mark before a file's name that says its type: `M↓`, `K`, `{}`. */
data class TypeMark(val text: String, val tone: MarkTone)

/** The mark of the file named [name]. Every file has one: a type j3 has no mark for shows the start of its ending. */
fun typeMark(name: String): TypeMark {
  val dot = name.lastIndexOf('.')
  // A name that only starts with a dot has no ending: `.gitignore`.
  if (dot <= 0) return TypeMark(name.take(3).let { if (dot == 0) it else it.lowercase() }, MarkTone.GREY)
  return when (val ending = name.substring(dot + 1).lowercase()) {
    "md", "markdown" -> TypeMark("M↓", MarkTone.BLUE)
    "kt" -> TypeMark("K", MarkTone.VIOLET)
    "kts" -> TypeMark("kts", MarkTone.GREEN)
    "json" -> TypeMark("{}", MarkTone.AMBER)
    "" -> TypeMark(name.take(3).lowercase().trimEnd('.'), MarkTone.GREY)
    else -> TypeMark(ending.take(3), MarkTone.GREY)
  }
}

/**
 * The tone of the folder row of the file tree named [name], by the last of its names alone: sources blue, tests
 * green. Changes tones a folder by every name of its path ([folderTone]); the tree shows each folder as a row.
 */
fun treeFolderTone(name: String): FolderTone = when (name.trimEnd('/').substringAfterLast('/')) {
  "src", "main" -> FolderTone.SOURCE
  "test", "tests", "testSrc", "__tests__" -> FolderTone.TEST
  else -> FolderTone.OTHER
}

/** The first row of the tree: the project's name, and where its folder is. */
data class RootRow(val name: String, val path: String)

/** The root row of [folder]: its path is written from [home] as `~/…`, and whole when it is not below home. */
fun rootRow(projectName: String, folder: String, home: String): RootRow {
  val top = home.trimEnd('/')
  val path = when {
    top.isEmpty() -> folder
    folder == top -> "~"
    folder.startsWith("$top/") -> "~" + folder.substring(top.length)
    else -> folder
  }
  return RootRow(projectName, path)
}

/**
 * A row of the file tree. [path] is from the top of the thread's folder. A folder that holds one folder only is one
 * row with it. [status] is the file's; a folder has one only when git ignores it, and is then a row with nothing in it.
 */
data class FileNode(
  val name: String, val path: String, val folder: Boolean, val children: List<FileNode> = emptyList(), val status: FileStatus? = null,
  /** What is said after the name, dim: the branch of a folder that is a repository, or how many files it holds. */
  val note: String? = null,
  /** For a link: where it leads, as it is written on disk; empty when that could not be read. Null for what is no link. */
  val link: String? = null,
)

/** What is said under the pointer over the row of a link to [target]: where it leads, as written. Nothing of it is markup. */
fun linkTip(target: String): String {
  if (target.isEmpty()) return "Link: where it leads could not be read"
  val shown = j3.ui.chat.visible(target).let { if (it.length > 200) it.take(200) + "…" else it }
  return "Link to " + shown.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}

/** [font] at the weight between regular and bold, which the boards call 500. A set of letters without that weight draws its regular one. */
fun mediumWeight(font: java.awt.Font): java.awt.Font =
  font.deriveFont(java.awt.Font.PLAIN).deriveFont(mapOf(java.awt.font.TextAttribute.WEIGHT to java.awt.font.TextAttribute.WEIGHT_MEDIUM))

private class Folder(var ignored: Boolean = false) {
  val folders = java.util.TreeMap<String, Folder>()
  val files = java.util.TreeSet<String>()
}

/**
 * [paths], relative with `/` between the names, as a tree: folders before files, each by name. Changed files carry
 * their status. [ignored] is what git ignores, a folder ending in `/`: an ignored file is a row, an ignored folder
 * one row that is not read into. [notes] are what is said after the row of a folder, by its path: a folder with a
 * note is a row of its own, also when it holds nothing that is listed.
 */
fun fileTree(
  paths: List<String>, changes: List<FileChange>, ignored: List<String> = emptyList(), notes: Map<String, String> = emptyMap(),
  /** The paths that are links, with where each leads. */
  links: Map<String, String> = emptyMap(),
): List<FileNode> {
  val statuses = HashMap<String, FileStatus>()
  for (change in changes) statusOf(change.kind)?.let { statuses[change.path] = it }
  val root = Folder()
  fun folderOf(names: List<String>): Folder {
    var folder = root
    for (name in names) folder = folder.folders.getOrPut(name) { Folder() }
    return folder
  }
  for (path in paths) {
    val names = path.split('/').filter { it.isNotEmpty() }
    if (names.isEmpty()) continue
    folderOf(names.dropLast(1)).files += names.last()
  }
  for (noted in notes.keys) folderOf(noted.split('/').filter { it.isNotEmpty() })
  for (entry in ignored) {
    val names = entry.split('/').filter { it.isNotEmpty() }
    if (names.isEmpty()) continue
    if (entry.endsWith("/")) {
      // A folder that also holds listed files is not ignored as a whole: git would not have named it.
      val parent = folderOf(names.dropLast(1))
      if (names.last() !in parent.folders) parent.folders[names.last()] = Folder(ignored = true)
    }
    else {
      folderOf(names.dropLast(1)).files += names.last()
      statuses.putIfAbsent(names.joinToString("/"), FileStatus.IGNORED)
    }
  }
  fun rows(folder: Folder, prefix: String): List<FileNode> {
    val rows = ArrayList<FileNode>()
    for ((first, below) in folder.folders) {
      // A chain of folders with nothing else in them reads as one row. An ignored folder is a row of its own.
      var name = first
      var inner = below
      // So is a folder with a note, a repository: the chain ends at it, and does not start a new one through it.
      while (prefix + name !in notes && !inner.ignored && inner.files.isEmpty() && inner.folders.size == 1 && !inner.folders.values.first().ignored) {
        val (next, deeper) = inner.folders.entries.first()
        name = "$name/$next"
        inner = deeper
      }
      rows += if (inner.ignored) FileNode(name, prefix + name, folder = true, status = FileStatus.IGNORED)
      else FileNode(name, prefix + name, folder = true, children = rows(inner, "$prefix$name/"), note = notes[prefix + name])
    }
    for (file in folder.files) rows += FileNode(file, prefix + file, folder = false, status = statuses[prefix + file], link = links[prefix + file])
    return rows
  }
  return rows(root, "")
}

/** Whether the Files window still shows the same place: the same thread in the same folder. What was read of another is not shown. */
fun samePlace(threadBefore: String?, folderBefore: String?, threadNow: String?, folderNow: String?): Boolean =
  threadBefore == threadNow && folderBefore == folderNow

/** [paths] and every folder above each of them: a row is on the way to an open one when its path is among these. */
fun withFoldersAbove(paths: Set<String>): Set<String> {
  val all = HashSet<String>()
  for (path in paths) {
    var at = path
    // A folder that is known already has its folders above it known too.
    while (at.isNotEmpty() && all.add(at)) at = at.substringBeforeLast('/', "")
  }
  return all
}

/** What the tree of Files is built from. The same key: the same tree, and nothing is built. */
data class TreeKey(
  val paths: List<String>, val ignored: List<String>, val changes: List<FileChange>, val show: FilesShow, val query: String, val root: RootRow,
  val touched: Set<String>,
  /** The branches of the repositories in the folder, and what each is called: another branch is another tree. */
  val notes: Map<String, String> = emptyMap(), val repos: List<Pair<String, String>> = emptyList(),
  /** The links among the paths: a file that became a link is another tree. */
  val links: Map<String, String> = emptyMap(),
)

/** The files among [paths] that [query] finds, best first, as rows named by their whole paths. */
fun filteredFiles(paths: List<String>, query: String, changes: List<FileChange>, limit: Int = 200, links: Map<String, String> = emptyMap()): List<FileNode> {
  val statuses = changes.associate { it.path to statusOf(it.kind) }
  return matchFiles(paths, query, limit).map { FileNode(it, it, folder = false, status = statuses[it], link = links[it]) }
}

/**
 * [draft] with [text] put in at [caret], and where the caret is afterwards. A space sets the text off from what is
 * around it. Text that ends a line, as a block does, starts on a line of its own.
 */
fun insertIntoDraft(draft: String, caret: Int, text: String): Pair<String, Int> {
  val at = caret.coerceIn(0, draft.length)
  val before = draft.substring(0, at)
  val after = draft.substring(at)
  val block = text.endsWith("\n")
  val lead = when {
    before.isEmpty() || before.last().isWhitespace() -> ""
    block -> "\n"
    else -> " "
  }
  val tail = if (block || after.firstOrNull()?.isWhitespace() == true) "" else " "
  val inserted = before + lead + text + tail
  return inserted + after to inserted.length
}

/** Which list of files the Files tab wants. [reads] goes up when the folder was read again. */
data class FilesList(val threadId: String, val folder: String, val reads: Long)

/** Which file the Files tab wants under the tree. */
data class FilesPreview(val threadId: String, val folder: String, val path: String, val reads: Long)

/** What the Files tab reads now; null for what it does not read. */
data class FilesWork(val list: FilesList?, val preview: FilesPreview?)

/**
 * What the Files window reads for the thread in front. It reads only while it is [showing] on screen: a hidden
 * window costs no git command and holds no preview.
 */
fun filesWork(threadId: String?, folder: String?, showing: Boolean, selected: String?, reads: Long): FilesWork {
  if (threadId == null || folder == null || !showing) return FilesWork(null, null)
  return FilesWork(FilesList(threadId, folder, reads), selected?.let { FilesPreview(threadId, folder, it, reads) })
}

/** Whether [shown] and [wanted] are the same file: the same path in the same folder of the same thread, whenever it was read. */
fun samePreviewFile(shown: FilesPreview?, wanted: FilesPreview?): Boolean =
  shown != null && wanted != null && shown.threadId == wanted.threadId && shown.folder == wanted.folder && shown.path == wanted.path
