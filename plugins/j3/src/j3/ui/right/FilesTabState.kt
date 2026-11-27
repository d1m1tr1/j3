package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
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

/** The mark of the file at [path] when it is among [changes]: `M`, `A` or `D`. */
fun changeMark(path: String, changes: List<FileChange>): String? = when (changes.firstOrNull { it.path == path }?.kind) {
  ChangeKind.MODIFIED -> "M"
  ChangeKind.ADDED -> "A"
  ChangeKind.DELETED -> "D"
  null -> null
}

/** A row of the file tree. [path] is from the top of the thread's folder. A folder that holds one folder only is one row with it. */
data class FileNode(val name: String, val path: String, val folder: Boolean, val children: List<FileNode> = emptyList(), val mark: String? = null)

private class Folder {
  val folders = java.util.TreeMap<String, Folder>()
  val files = java.util.TreeSet<String>()
}

/** [paths], relative with `/` between the names, as a tree: folders before files, each by name. Changed files carry their mark. */
fun fileTree(paths: List<String>, changes: List<FileChange>): List<FileNode> {
  val marks = HashMap<String, String>()
  for (change in changes) changeMark(change.path, listOf(change))?.let { marks[change.path] = it }
  val root = Folder()
  for (path in paths) {
    val names = path.split('/').filter { it.isNotEmpty() }
    if (names.isEmpty()) continue
    var folder = root
    for (name in names.dropLast(1)) folder = folder.folders.getOrPut(name) { Folder() }
    folder.files += names.last()
  }
  fun rows(folder: Folder, prefix: String): List<FileNode> {
    val rows = ArrayList<FileNode>()
    for ((first, below) in folder.folders) {
      // A chain of folders with nothing else in them reads as one row.
      var name = first
      var inner = below
      while (inner.files.isEmpty() && inner.folders.size == 1) {
        val (next, deeper) = inner.folders.entries.first()
        name = "$name/$next"
        inner = deeper
      }
      rows += FileNode(name, prefix + name, folder = true, children = rows(inner, "$prefix$name/"))
    }
    for (file in folder.files) rows += FileNode(file, prefix + file, folder = false, mark = marks[prefix + file])
    return rows
  }
  return rows(root, "")
}

/** The files among [paths] that [query] finds, best first, as rows named by their whole paths. */
fun filteredFiles(paths: List<String>, query: String, changes: List<FileChange>, limit: Int = 200): List<FileNode> =
  matchFiles(paths, query, limit).map { FileNode(it, it, folder = false, mark = changeMark(it, changes)) }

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
 * What the Files tab reads for the thread in front. It reads only while it is the tab of that thread and
 * [showing] on screen: a hidden panel and another tab cost no git command and hold no preview.
 */
fun filesWork(threadId: String?, folder: String?, tab: RightTab, showing: Boolean, selected: String?, reads: Long): FilesWork {
  if (threadId == null || folder == null || tab != RightTab.FILES || !showing) return FilesWork(null, null)
  return FilesWork(FilesList(threadId, folder, reads), selected?.let { FilesPreview(threadId, folder, it, reads) })
}

/** Whether [shown] and [wanted] are the same file: the same path in the same folder of the same thread, whenever it was read. */
fun samePreviewFile(shown: FilesPreview?, wanted: FilesPreview?): Boolean =
  shown != null && wanted != null && shown.threadId == wanted.threadId && shown.folder == wanted.folder && shown.path == wanted.path
