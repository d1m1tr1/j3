package j3.threads

import j3.form
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * A Markdown or HTML file that a turn wrote. [path] is shown clipped and resolved inside the thread's folder
 * before anything is opened ([lookAt]). [title] is the first Markdown heading or the file name.
 * [turn] is the number of the turn.
 */
data class TurnDocument(val path: String, val title: String, val turn: Int)

/** At most this much of a written text is looked through for its first heading. */
private const val TITLE_SCANNED = 20_000
private const val TITLE_SHOWN = 80
private const val PATH_MAX = 4_096

/** The documents of a turn that are listed one by one. With more, the card of the turn is one line that counts them. */
const val DOCUMENTS_IN_CARD = 3

/** How many documents the Details window lists for a thread. */
const val DOCUMENTS_LISTED = 50

/** Whether [path] names a Markdown file. */
fun isMarkdownPath(path: String): Boolean = path.length <= PATH_MAX && (path.endsWith(".md", ignoreCase = true) || path.endsWith(".markdown", ignoreCase = true))

/** Whether [path] names an HTML file. */
fun isHtmlPath(path: String): Boolean =
  path.length <= PATH_MAX && (path.endsWith(".html", ignoreCase = true) || path.endsWith(".htm", ignoreCase = true))

/**
 * The first Markdown heading among the first [TITLE_SCANNED] characters of [text], as one plain line of at most
 * [TITLE_SHOWN] characters. HTML files and files without a known heading use the file name.
 */
fun documentTitle(text: String?, path: String): String {
  val name = j3.ui.chat.plain(path.substringAfterLast('/'), TITLE_SHOWN - 1, oneLine = true).ifBlank { "document" }
  if (text == null || isHtmlPath(path)) return name
  var fenced = false
  for (line in text.take(TITLE_SCANNED).lineSequence()) {
    val trimmed = line.trimStart()
    if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
      fenced = !fenced
      continue
    }
    if (fenced || line.length - trimmed.length > 3 || !trimmed.startsWith("#")) continue
    val marks = trimmed.takeWhile { it == '#' }.length
    if (marks > 6 || trimmed.getOrNull(marks)?.isWhitespace() != true) continue
    val heading = j3.ui.chat.plain(j3.ui.chat.plainLine(trimmed.substring(marks).trim().trimEnd('#').trim()), TITLE_SHOWN - 1, oneLine = true).trim()
    if (heading.isNotEmpty()) return heading
  }
  return name
}

/**
 * True when [path], as the agent gave it, is in [workDir] or under it. A relative path is read from [workDir]. The
 * names are compared after `.` and `..` are resolved. Only when they say no, the disk is asked for the real names
 * of the two, so a folder that is reached through a link holds its files under both names. A part of [path] that
 * is not on the disk keeps its name. The answer of the disk is kept. With no [workDir] every path is in.
 */
fun insideFolder(path: String, workDir: String?): Boolean {
  if (workDir == null) return true
  return try {
    val top = java.nio.file.Path.of(workDir).normalize()
    val asked = top.resolve(path).normalize()
    asked.startsWith(top) || synchronized(insideByDisk) { insideByDisk.getOrPut(workDir to path) { realName(asked).startsWith(realName(top)) } }
  }
  catch (_: java.nio.file.InvalidPathException) {
    false
  }
}

private const val INSIDE_KEPT = 512

/** What the disk said for a folder and a path: the oldest answer goes when there are more than [INSIDE_KEPT]. */
private val insideByDisk = object : LinkedHashMap<Pair<String, String>, Boolean>(64, 0.75f, true) {
  override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, Boolean>): Boolean = size > INSIDE_KEPT
}

/** [path] from the top of [workDir], by the real names of the two; null when it is not below, or is the folder. */
private fun realBelow(path: String, workDir: String): String? = try {
  val top = realName(java.nio.file.Path.of(workDir).normalize())
  val real = realName(java.nio.file.Path.of(path).normalize())
  if (real != top && real.startsWith(top)) top.relativize(real).joinToString("/") else null
}
catch (_: java.nio.file.InvalidPathException) {
  null
}

/** The real name of [path]: of its longest part that is on the disk, with the rest of the names after it. */
private fun realName(path: java.nio.file.Path): java.nio.file.Path {
  var there: java.nio.file.Path? = path
  while (there != null) {
    val real = try {
      there.toRealPath()
    }
    catch (_: java.io.IOException) {
      null
    }
    if (real != null) return if (there == path) real else real.resolve(there.relativize(path)).normalize()
    there = there.parent
  }
  return path
}

/**
 * The Markdown and HTML files that the turns of [items] wrote, in the order they were first written, each once in a turn.
 * [items] is the transcript as it is shown. Only an edit that ended well wrote anything: not one that runs, failed,
 * was refused or was cut off. The last write of a file in a turn gives its title. A file outside [workDir] is no
 * document of the thread: j3 opens no file there. That holds for the notes of the thread too, which have their own row.
 */
fun documentsOf(items: List<TranscriptItem>, workDir: String? = null): List<TurnDocument> {
  val answered = HashMap<String, TranscriptItem.Permission>()
  for (item in items) if (item is TranscriptItem.Permission && item.resolved) answered[item.toolCallKey] = item
  val out = ArrayList<TurnDocument>()
  // Where each file of the turn that is read stands in [out].
  val inTurn = HashMap<String, Int>()
  var turn = 0
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) {
      turn++
      inTurn.clear()
    }
    if (item !is TranscriptItem.ToolCall || item.kind != "edit" || item.interrupted || callEnd(item, answered[item.key]) != CallEnd.DONE) continue
    val paths = LinkedHashSet<String>()
    item.diff?.path?.let { paths += it }
    paths += item.paths
    for (path in paths) {
      if ((!isMarkdownPath(path) && !isHtmlPath(path)) || !insideFolder(path, workDir)) continue
      val document = TurnDocument(path, documentTitle(item.diff?.takeIf { it.path == path }?.after, path), turn)
      val at = inTurn[path]
      if (at == null) {
        inTurn[path] = out.size
        out += document
      }
      // A later write without its text keeps the title the file has.
      else if (item.diff?.path == path) out[at] = document
    }
  }
  return out
}

/**
 * The documents of one turn as its card: the [rows], or for more than [DOCUMENTS_IN_CARD] one [line] that counts
 * them. [all] are the documents the card is about, also when it is one line: Changes is filtered to them.
 */
data class DocumentCard(val rows: List<TurnDocument>, val line: String?, val all: List<TurnDocument> = rows)

/** The card for the [documents] of one turn; null for none. */
fun documentCard(documents: List<TurnDocument>): DocumentCard? = when {
  documents.isEmpty() -> null
  documents.size > DOCUMENTS_IN_CARD -> DocumentCard(emptyList(), "${documents.size} documents changed", documents)
  else -> DocumentCard(documents, null)
}

private const val FOLDER_SHOWN = 60
private const val FOLDERS_SHOWN = 2

/** [path] as the agent gave it, from the top of [workDir] when it begins there: text only, the disk is not asked. */
private fun fromTop(path: String, workDir: String?): String {
  val top = workDir?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return path
  return if (path.startsWith("$top/")) path.removePrefix("$top/") else path
}

/**
 * The folders the [documents] of a one-line card are in, for its dim end: `docs/specs, docs/plans`. Those with the
 * most documents, [FOLDERS_SHOWN] at most, from the top of the thread's folder [workDir]. A document at the top is
 * in no folder to name. A name is the agent's text: one plain line, cut, and never used as a path.
 */
fun cardFolders(documents: List<TurnDocument>, workDir: String?): String {
  val counts = LinkedHashMap<String, Int>()
  for (document in documents) {
    val folder = fromTop(document.path, workDir).substringBeforeLast('/', "").removePrefix("./")
    if (folder.isNotEmpty()) counts[folder] = (counts[folder] ?: 0) + 1
  }
  return counts.entries.sortedByDescending { it.value }.take(FOLDERS_SHOWN).joinToString(", ") { j3.ui.chat.plain(it.key, FOLDER_SHOWN, oneLine = true) }
}

/**
 * The [documents] as paths from the top of the thread's folder [workDir], as git names a changed file: for the
 * filter of Changes. A path that is not below the folder is left out. The disk is asked only for an absolute path
 * that is not below the folder by its text ([insideFolder]).
 */
fun documentPaths(documents: List<TurnDocument>, workDir: String, windows: Boolean = j3.agents.ON_WINDOWS): Set<String> {
  val top = workDir.trimEnd('/')
  val out = LinkedHashSet<String>()
  for (document in documents) {
    val path = document.path
    if (path.isEmpty() || path.length > PATH_MAX) continue
    // Named by the other name of a folder that is reached through a link: the real names say where it is.
    if (j3.isWholePath(path, windows) && !path.startsWith("$top/") && insideFolder(path, workDir)) {
      realBelow(path, workDir)?.let { out += it }
      continue
    }
    // The whole path first, with its `.` and `..` taken out: only then it is asked whether it is below the folder.
    val names = ArrayList<String>()
    var above = false
    for (name in (if (j3.isWholePath(path, windows)) path else "$top/$path").split('/')) {
      when (name) {
        "", "." -> {}
        ".." -> if (names.isEmpty()) above = true else names.removeAt(names.size - 1)
        else -> names += name
      }
    }
    // A drive is the first name of its path; any other root is the slashes in front.
    val root = if (windows) top.takeWhile { it == '/' } else "/"
    val whole = root + names.joinToString("/")
    if (!above && whole.startsWith("$top/")) out += whole.removePrefix("$top/")
  }
  return out
}

/** How many documents of a thread are looked at on the disk for the Details window: several names can be one file. */
const val DOCUMENTS_LOOKED_AT = 200

/** The documents of a thread for the Details window: newest first, each path once as its latest turn wrote it, [limit] at most. */
fun threadDocuments(documents: List<TurnDocument>, limit: Int = DOCUMENTS_LISTED): List<TurnDocument> {
  val seen = HashSet<String>()
  return documents.asReversed().filter { seen.add(it.path) }.take(limit)
}

/** Whether a document can be opened: it is a plain file inside the thread's folder, it is not, or the folder could not be asked. */
enum class DocState { THERE, REMOVED, UNKNOWN }

/** What a look at a document found, and its path from the top of the thread's folder; the path as given when it is not inside. */
data class DocLook(val state: DocState, val relative: String)

/** What [lookAt] found, and where the file really is when the path is inside the folder ([real]): two spellings of one file have one. */
class DocFound(val look: DocLook, val real: String?)

/** As [lookAtFile], without the place of the file. */
fun lookAt(folder: Path, path: String): DocLook = lookAtFile(folder, path).look

/**
 * Looks at the document the agent called [path] in the thread's [folder]. It is [DocState.THERE] only when it is a
 * plain file whose real path lies inside the folder's real path: a path that leaves the folder, also through a
 * link, a folder and a file that is gone are [DocState.REMOVED]. A folder that cannot be asked, and a path whose
 * look failed ([j3.ui.right.Inside.Failed]), give [DocState.UNKNOWN]: nothing is opened then either, and nothing is
 * called removed. Reads the disk: not for the UI thread.
 */
fun lookAtFile(folder: Path, path: String): DocFound {
  val shown = j3.ui.chat.plain(path, 200, oneLine = true)
  try {
    if (!Files.isDirectory(folder)) return DocFound(DocLook(DocState.UNKNOWN, shown), null)
    val inside = when (val look = j3.ui.right.lookInside(folder, path)) {
      is j3.ui.right.Inside.Found -> look.file
      j3.ui.right.Inside.Outside -> return DocFound(DocLook(DocState.REMOVED, shown), null)
      j3.ui.right.Inside.Failed -> return DocFound(DocLook(DocState.UNKNOWN, shown), null)
    }
    // Asked so that a failure is told from an absence: a file that cannot be looked at is not called removed.
    val there = try {
      Files.readAttributes(inside.file, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isRegularFile
    }
    catch (_: java.nio.file.NoSuchFileException) {
      false
    }
    return DocFound(DocLook(if (there) DocState.THERE else DocState.REMOVED, inside.relative), inside.file.form())
  }
  catch (_: IOException) {
    return DocFound(DocLook(DocState.UNKNOWN, shown), null)
  }
  catch (_: SecurityException) {
    return DocFound(DocLook(DocState.UNKNOWN, shown), null)
  }
  catch (_: java.nio.file.InvalidPathException) {
    return DocFound(DocLook(DocState.REMOVED, shown), null)
  }
}
