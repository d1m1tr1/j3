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
 * [file] as text, when it is a plain file of [maxBytes] at most with no NUL in its first bytes. No more than
 * [maxBytes] and one byte are read, whatever the file's size. Reads the disk: not for the UI thread.
 */
fun readText(file: Path, maxBytes: Long = MAX_SHOWN_BYTES): FileText {
  try {
    if (!Files.isRegularFile(file)) return FileText.Missing
    if (Files.size(file) > maxBytes) return FileText.TooLarge
    // The file can grow between the two looks: the read has its own limit.
    val bytes = Files.newInputStream(file).use { it.readNBytes(maxBytes.toInt() + 1) }
    if (bytes.size > maxBytes) return FileText.TooLarge
    for (index in 0 until minOf(bytes.size, BINARY_SNIFF_BYTES)) if (bytes[index] == 0.toByte()) return FileText.Binary
    return FileText.Text(bytes.decodeToString())
  }
  catch (_: IOException) {
    return FileText.Missing
  }
}

private const val BINARY_SNIFF_BYTES = 8_000
