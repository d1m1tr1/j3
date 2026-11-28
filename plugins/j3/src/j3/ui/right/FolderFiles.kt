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
fun insideFolder(folder: Path, path: String): FolderFile? {
  if (path.isEmpty()) return null
  try {
    val root = folder.toRealPath()
    val asked = Path.of(path)
    val written = (if (asked.isAbsolute) asked else root.resolve(asked)).normalize()
    // The longest start of the path that exists is resolved with its links; the rest is plain names under it.
    var existing: Path? = written
    while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) existing = existing.parent
    if (existing == null) return null
    val real = existing.toRealPath()
    val file = if (existing == written) real else real.resolve(existing.relativize(written)).normalize()
    if (file == root || !file.startsWith(root)) return null
    return FolderFile(file, root.relativize(file).joinToString("/"))
  }
  catch (_: IOException) {
    return null
  }
  catch (_: java.nio.file.InvalidPathException) {
    return null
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
  return try {
    j3.changes.readInside(folder, path) { channel ->
      if (channel.size() > maxBytes) return@readInside FileText.TooLarge
      val start = j3.changes.firstBytes(channel, BINARY_SNIFF_BYTES)
      if (start.any { it == 0.toByte() }) return@readInside FileText.Binary
      // The file can grow after its size was asked: the read has its own limit.
      val bytes = start + j3.changes.firstBytes(channel, (maxBytes + 1 - start.size).toInt().coerceAtLeast(0))
      if (bytes.size > maxBytes) FileText.TooLarge else FileText.Text(bytes.decodeToString())
    }
  }
  catch (_: IOException) {
    FileText.Missing
  }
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
 * [file] as text, when it is a plain file of [maxBytes] at most with no NUL in its first bytes. [file] is a path that
 * [insideFolder] gave: no part of it is a link. No link is followed here either, and after the read the path is
 * looked at again: a file or a folder on the way that was replaced by a link in the meantime gives [FileText.Missing],
 * and what was read is dropped. No more than [maxBytes] and one byte are read, whatever the file's size, and a
 * binary file is told by its first bytes before the rest is read. Reads the disk: not for the UI thread.
 * [betweenLooks] runs between the check and the read, for tests.
 */
fun readText(file: Path, maxBytes: Long = MAX_SHOWN_BYTES, betweenLooks: () -> Unit = {}): FileText {
  try {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return FileText.Missing
    if (previewKind(Files.size(file), false, maxBytes) == PreviewKind.TOO_LARGE) return FileText.TooLarge
    betweenLooks()
    // The file can grow between the two looks: the read has its own limit.
    val bytes = Files.newByteChannel(file, java.nio.file.StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
      java.nio.channels.Channels.newInputStream(channel).let { input ->
        val start = input.readNBytes(BINARY_SNIFF_BYTES)
        if (start.any { it == 0.toByte() }) return FileText.Binary
        start + input.readNBytes((maxBytes + 1 - start.size).toInt().coerceAtLeast(0))
      }
    }
    // What was opened is the file that was asked for only if the path still leads there with no link on the way.
    if (file.toRealPath() != file) return FileText.Missing
    if (bytes.size > maxBytes) return FileText.TooLarge
    return FileText.Text(bytes.decodeToString())
  }
  catch (_: IOException) {
    return FileText.Missing
  }
}

private const val BINARY_SNIFF_BYTES = 8_000
