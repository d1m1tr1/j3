package j3.changes

import j3.checkpoints.jdkFileSystem
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView

private val JUNK_NAMES = setOf(".DS_Store", "Thumbs.db", "desktop.ini")
private val JUNK_ENDS = listOf("~", ".swp", ".swo", ".orig", ".rej", ".pyc")
private val JUNK_FOLDERS = setOf("node_modules", "__pycache__", ".gradle")

/**
 * The line of a `.gitignore` file that covers the file at git's [path], when the file is junk by its name alone:
 * a file the system or an editor leaves behind, or a file under a folder of downloaded or compiled things. Null
 * for every other file. Whether git tracks the file is not asked here: only a file that git does not track is junk
 * ([ChangesReader]).
 */
fun junkLine(path: String): String? {
  val names = path.split('/')
  val name = names.last()
  if (name.isEmpty()) return null
  names.dropLast(1).firstOrNull { it in JUNK_FOLDERS }?.let { return "$it/" }
  if (name in JUNK_NAMES) return name
  if (name.startsWith("._") && name.length > 2) return "._*"
  return JUNK_ENDS.firstOrNull { name.endsWith(it) && name.length > it.length }?.let { "*$it" }
}

/** What the line under the list says about [count] junk files; null when there are none. */
fun junkText(count: Int, shown: Boolean): String? =
  if (count <= 0) null else "$count junk ${if (count == 1) "file" else "files"} ${if (shown) "shown" else "hidden"}"

/** The link that shows the junk files in the list, or hides them again. */
fun junkToggle(shown: Boolean): String = if (shown) "Hide" else "Show"

/** The link that writes the lines. */
const val JUNK_IGNORE = "Add to .gitignore"

/**
 * The text of a `.gitignore` file with [lines] in it: [existing] as it is, an end for its last line when that has
 * none, and each line that is not there yet, once, with the line ends the file has. Null when nothing is missing.
 */
fun gitignoreWith(existing: String?, lines: List<String>): String? {
  val text = existing.orEmpty()
  val there = text.lineSequence().map { it.trim() }.toSet()
  val missing = lines.distinct().filter { it !in there }
  if (missing.isEmpty()) return null
  val end = if ("\r\n" in text) "\r\n" else "\n"
  return text + (if (text.isEmpty() || text.endsWith("\n")) "" else end) + missing.joinToString("") { it + end }
}

/** How a write of the `.gitignore` file ended. */
sealed interface GitignoreWrite {
  /** [lines] lines were added. */
  data class Added(val lines: Int) : GitignoreWrite

  /** Every line was there already: nothing was written. */
  data object Nothing : GitignoreWrite

  /** The file is a link: nothing was written, here or where the link leads. */
  data object Link : GitignoreWrite

  /** The file could not be read or written. Nothing was written, or not all of it. */
  data object Failed : GitignoreWrite
}

/** What Changes says after a write. */
fun gitignoreNote(write: GitignoreWrite): String = when (write) {
  is GitignoreWrite.Added -> "Added ${write.lines} ${if (write.lines == 1) "line" else "lines"} to .gitignore."
  GitignoreWrite.Nothing -> ".gitignore has these lines already."
  GitignoreWrite.Link -> ".gitignore is a link, so j3 did not write it."
  GitignoreWrite.Failed -> ".gitignore could not be written."
}

/** A `.gitignore` file longer than this is not read, and so not written. */
private const val GITIGNORE_MAX = 1_000_000
private const val GITIGNORE = ".gitignore"

/**
 * Adds [lines] to the file `.gitignore` of [folder], after what is there ([gitignoreWith]). The file is made when
 * there is none. It is opened from the folder itself and no link is followed: a link of that name is not written,
 * and neither is what it leads to. What is there stays as it is, and only the new lines are written after it.
 * Nothing is staged or committed. On a system that cannot open a file that way nothing is written.
 * Reads and writes the disk: not for the UI thread.
 */
fun addToGitignore(folder: Path, lines: List<String>): GitignoreWrite {
  if (lines.isEmpty()) return GitignoreWrite.Nothing
  val files = jdkFileSystem()
  val name = files.getPath(GITIGNORE)
  return try {
    Files.newDirectoryStream(files.getPath(folder.toString())).use { opened ->
      val secure = opened as? SecureDirectoryStream<Path> ?: return GitignoreWrite.Failed
      val kind = try {
        secure.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
      }
      catch (_: NoSuchFileException) {
        null
      }
      if (kind != null && kind.isSymbolicLink) return GitignoreWrite.Link
      if (kind != null && !kind.isRegularFile) return GitignoreWrite.Failed
      val existing = if (kind == null) null else secure.newByteChannel(name, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { firstBytes(it, GITIGNORE_MAX + 1) }
      if (existing != null && existing.size > GITIGNORE_MAX) return GitignoreWrite.Failed
      // Each byte is one character, whatever the file is written in: what is there is only looked at for its lines.
      val before = existing?.let { String(it, Charsets.ISO_8859_1) }
      val after = gitignoreWith(before, lines) ?: return GitignoreWrite.Nothing
      val added = after.substring(before.orEmpty().length)
      // After what is there, and never through a link that took the place of the file since it was looked at.
      val write = setOf(StandardOpenOption.WRITE, StandardOpenOption.APPEND, StandardOpenOption.CREATE, LinkOption.NOFOLLOW_LINKS)
      secure.newByteChannel(name, write).use { channel ->
        val bytes = ByteBuffer.wrap(added.toByteArray(Charsets.UTF_8))
        while (bytes.hasRemaining()) channel.write(bytes)
      }
      GitignoreWrite.Added(lines.distinct().count { line -> before.orEmpty().lineSequence().none { it.trim() == line } })
    }
  }
  catch (_: IOException) {
    GitignoreWrite.Failed
  }
  catch (_: java.nio.file.InvalidPathException) {
    GitignoreWrite.Failed
  }
  catch (_: UnsupportedOperationException) {
    GitignoreWrite.Failed
  }
}
