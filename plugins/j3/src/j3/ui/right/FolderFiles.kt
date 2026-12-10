package j3.ui.right

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** A file inside a thread's folder: where it really is, and its path from the folder's top with `/` between the names. */
data class FolderFile(val file: Path, val relative: String)

/**
 * [path] as a file inside [folder]; null when it is not inside it. [path] comes from an agent or from git, absolute
 * or relative to the folder. Links are followed first: a path that leaves the folder through a link is refused, and
 * so is a link that leads nowhere. A file that does not exist is accepted when its place is inside the folder.
 * Reads the disk: not for the UI thread.
 */
fun insideFolder(folder: Path, path: String): FolderFile? = (lookInside(folder, path) as? Inside.Found)?.file

/** What a look for a path in a folder gave: the file, that the path is not inside the folder, or that the disk did not say. */
sealed interface Inside {
  data class Found(val file: FolderFile) : Inside
  /** The path leaves the folder, names nothing, or is a link that leads nowhere. */
  data object Outside : Inside
  /** The folder or a step of the path could not be asked: nothing is known of the path. */
  data object Failed : Inside
}

/**
 * [insideFolder] with a failure told from an absence: a path that the disk did not answer for is [Inside.Failed],
 * never [Inside.Outside]. Reads the disk: not for the UI thread.
 */
fun lookInside(folder: Path, path: String): Inside {
  if (path.isEmpty()) return Inside.Outside
  try {
    val root = folder.toRealPath()
    val asked = folder.fileSystem.getPath(path)
    val written = (if (asked.isAbsolute) asked else root.resolve(asked)).normalize()
    // The longest start of the path that exists is resolved with its links; the rest is plain names under it.
    var existing: Path? = written
    while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) existing = existing.parent
    if (existing == null) return Inside.Outside
    val real = existing.toRealPath()
    val file = if (existing == written) real else real.resolve(existing.relativize(written)).normalize()
    if (file == root || !file.startsWith(root)) return Inside.Outside
    return Inside.Found(FolderFile(file, root.relativize(file).joinToString("/")))
  }
  catch (_: java.nio.file.NoSuchFileException) {
    // A link that leads nowhere, or a step that went away in this moment: the path names no file.
    return Inside.Outside
  }
  catch (_: IOException) {
    return Inside.Failed
  }
  catch (_: SecurityException) {
    return Inside.Failed
  }
  catch (_: java.nio.file.InvalidPathException) {
    return Inside.Outside
  }
}

/**
 * What lies at git's [path] in [folder], as the new side of a diff; null when [path] is not a path below the folder.
 * A link is the text of the place it names, as git has it: the file it leads to is not opened. A file is opened
 * from the folder down with no link followed ([j3.changes.readInside]): a folder on the way that is a link, also one
 * that becomes a link while the file is read, gives [FileText.Missing]. Reads the disk: not for the UI thread.
 */
fun changedText(folder: Path, path: String, maxBytes: Long = MAX_SHOWN_BYTES): FileText? {
  if (j3.changes.namesOf(path) == null) return null
  j3.changes.linkPlace(folder, path)?.let { return FileText.Text(it) }
  return textInside(folder, path, maxBytes)
}

/**
 * The plain file at git's [path] in [folder] as text, opened from the folder down with no link followed and within
 * a time limit ([j3.changes.readInside]). No more than [maxBytes] and one byte are read, whatever the file's size.
 * A file larger than that is told by its size, and a binary file by its first bytes, before the rest is read.
 */
private fun textInside(folder: Path, path: String, maxBytes: Long): FileText = try {
  j3.changes.readInside(folder, path) { channel ->
    if (channel.size() > maxBytes) FileText.TooLarge
    else {
      val start = j3.changes.firstBytes(channel, BINARY_SNIFF_BYTES)
      if (start.any { it == 0.toByte() }) FileText.Binary
      else {
        // The file can grow after its size was asked: the read has its own limit.
        val bytes = start + j3.changes.firstBytes(channel, (maxBytes + 1 - start.size).toInt().coerceAtLeast(0))
        if (bytes.size > maxBytes) FileText.TooLarge else FileText.Text(bytes.decodeToString())
      }
    }
  }
}
catch (_: IOException) {
  FileText.Missing
}

/** What reading a file as text gave. */
sealed interface FileText {
  data class Text(val text: String) : FileText
  data object Binary : FileText
  data object TooLarge : FileText

  /** Not there, not a plain file, or not readable. */
  data object Missing : FileText
}

/** Files up to this size are shown as text in the right panel. */
const val MAX_SHOWN_BYTES = 1_000_000L

/**
 * Why the Files window opens no tab for the file at [path] of [folder]: the file is binary, or too large to show as
 * text. Null for a file that it opens. Null also for a picture and a PDF: their tab reads the file itself, and the
 * file is not read as text here. The name that counts is the name of the file that the path leads to, links
 * followed: the tab opens that file. A path that is not inside the folder gives null, and is refused where the tab
 * opens. Reads the disk: not for the UI thread.
 */
fun notShownReason(folder: Path, path: String, maxBytes: Long = MAX_SHOWN_BYTES): String? {
  val inside = insideFolder(folder, path) ?: return null
  if (opensInOwnTab(inside.file.fileName?.toString().orEmpty())) return null
  return when (readText(folder, inside, maxBytes)) {
    FileText.TooLarge -> previewMessage(PreviewKind.TOO_LARGE)
    FileText.Binary -> previewMessage(PreviewKind.BINARY)
    else -> null
  }
}

/**
 * [file] of [folder] as text, when it is a plain file of [maxBytes] at most with no NUL in its first bytes. [file]
 * is what [insideFolder] gave for [folder]: no part of its path was a link then. The file is opened from the folder
 * down with no link followed, and within a time limit ([j3.changes.readInside]). A file or a folder on the way that
 * was replaced by a link in the meantime gives [FileText.Missing], and what the link leads to is not opened. So does
 * a file that cannot be read in time. Reads the disk: not for the UI thread.
 */
fun readText(folder: Path, file: FolderFile, maxBytes: Long = MAX_SHOWN_BYTES): FileText {
  val root = try { folder.toRealPath() } catch (_: IOException) { return FileText.Missing }
  // The file is named from the folder down: a path that does not lie in it names no file here.
  if (!file.file.startsWith(root) || root.relativize(file.file).joinToString("/") != file.relative) return FileText.Missing
  return textInside(root, file.relative, maxBytes)
}

private const val BINARY_SNIFF_BYTES = 8_000

/**
 * The links among [paths] of [folder], each with where it leads as it is written on disk, empty when that could not
 * be read. A path is looked at only as a name below the folder: one that is absolute or steps up is left out, one
 * that goes through a folder that is itself a link is left out, and no link is followed. Reads the disk: not for the UI thread.
 */
fun linksAmong(folder: Path, paths: List<String>): Map<String, String> {
  val links = LinkedHashMap<String, String>()
  for (path in paths) {
    if (path.isEmpty() || path.startsWith("/") || path.split('/').any { it == ".." }) continue
    val at = try { folder.resolve(path) } catch (_: java.nio.file.InvalidPathException) { continue }
    // A folder on the way that is a link leads elsewhere: what is below it is not this folder's, and is not asked about.
    val names = path.split('/').filter { it.isNotEmpty() }
    var above = folder
    var through = false
    for (name in names.dropLast(1)) {
      above = above.resolve(name)
      if (Files.isSymbolicLink(above)) {
        through = true
        break
      }
    }
    if (through || !Files.isSymbolicLink(at)) continue
    links[path] = try { Files.readSymbolicLink(at).toString() } catch (_: IOException) { "" } catch (_: UnsupportedOperationException) { "" }
  }
  return links
}
