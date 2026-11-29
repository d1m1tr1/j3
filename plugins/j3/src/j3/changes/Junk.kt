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
import java.nio.file.attribute.BasicFileAttributes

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
  // Spaces at the end of a line say nothing to git; spaces before it are part of what the line names.
  val there = text.lineSequence().map { it.trimEnd() }.toSet()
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

  /** The folder itself is a link. */
  data object FolderLink : GitignoreWrite
}

/** What Changes says after a write. */
fun gitignoreNote(write: GitignoreWrite): String = when (write) {
  is GitignoreWrite.Added -> "Added ${write.lines} ${if (write.lines == 1) "line" else "lines"} to .gitignore."
  GitignoreWrite.Nothing -> ".gitignore has these lines already."
  GitignoreWrite.Link -> ".gitignore is a link, so j3 did not write it."
  GitignoreWrite.Failed -> ".gitignore could not be written."
  GitignoreWrite.FolderLink -> "The folder of this thread is a link, so j3 did not write .gitignore."
}

/** A `.gitignore` file longer than this is not read, and so not written. */
private const val GITIGNORE_MAX = 1_000_000
private const val GITIGNORE = ".gitignore"

/** How long a write of the file may take. A pipe that took the place of the file would hold it for good. */
private const val GITIGNORE_LIMIT_MS = 15_000L

private val writers = java.util.concurrent.Executors.newCachedThreadPool { work -> Thread(work, "j3-gitignore-write").also { it.isDaemon = true } }

/**
 * Adds [lines] to the file `.gitignore` of [folder], after what is there ([gitignoreWith]). The file is made when
 * there is none. Nothing is staged or committed.
 *
 * The folder must be a folder and no link. The file is opened from the folder itself and no link is followed: a
 * link of that name is not written, and neither is what it leads to. Nothing is written when the file is no plain
 * file, when it is not the file that was looked at, or when it changed after it was read: the new lines are worked
 * out from what was read. The lines are written at the end of the file, so what another writer adds at the last
 * moment stays. After the write the file of that name is read again: when it does not have the lines, j3 does not
 * say that it wrote them. On a system that cannot open a file that way nothing is written. [seam] is for tests:
 * it runs at the steps `opened`, `read` and `compared`.
 * Reads and writes the disk, on a thread of its own with a time limit: not for the UI thread.
 */
fun addToGitignore(folder: Path, lines: List<String>, seam: ((step: String) -> Unit)? = null): GitignoreWrite {
  if (lines.isEmpty()) return GitignoreWrite.Nothing
  val writing = writers.submit(java.util.concurrent.Callable { addToGitignoreNow(folder, lines, seam) })
  return try {
    writing.get(GITIGNORE_LIMIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
  }
  catch (_: java.util.concurrent.ExecutionException) {
    GitignoreWrite.Failed
  }
  catch (_: java.util.concurrent.TimeoutException) {
    writing.cancel(true)
    GitignoreWrite.Failed
  }
  catch (_: InterruptedException) {
    writing.cancel(true)
    Thread.currentThread().interrupt()
    GitignoreWrite.Failed
  }
}

private fun addToGitignoreNow(folder: Path, lines: List<String>, seam: ((step: String) -> Unit)?): GitignoreWrite {
  val files = jdkFileSystem()
  return try {
    val place = files.getPath(folder.toString())
    val name = files.getPath(GITIGNORE)
    val named = Files.readAttributes(place, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    if (named.isSymbolicLink) return GitignoreWrite.FolderLink
    if (!named.isDirectory) return GitignoreWrite.Failed
    Files.newDirectoryStream(place).use { stream ->
      val secure = stream as? SecureDirectoryStream<Path> ?: return GitignoreWrite.Failed
      // The folder that was opened is the folder that was looked at, not a link put in its place since.
      val opened = secure.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey()
      if (opened == null || opened != named.fileKey()) return GitignoreWrite.Failed
      fun kind(): BasicFileAttributes? = try {
        secure.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
      }
      catch (_: NoSuchFileException) {
        null
      }
      val before = kind()
      if (before != null && before.isSymbolicLink) return GitignoreWrite.Link
      if (before != null && !before.isRegularFile) return GitignoreWrite.Failed
      val read = setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
      // Written at its end only, wherever that is by then: what another writer adds meanwhile is never written over.
      val append = setOf(StandardOpenOption.WRITE, StandardOpenOption.APPEND, if (before == null) StandardOpenOption.CREATE_NEW else StandardOpenOption.CREATE, LinkOption.NOFOLLOW_LINKS)
      secure.newByteChannel(name, append).use { writer ->
        seam?.invoke("opened")
        secure.newByteChannel(name, read).use { reader ->
          // What was opened is the plain file that was looked at: nothing took its place in between.
          val held = kind()
          if (held == null || !held.isRegularFile || (before != null && held.fileKey() != before.fileKey())) return GitignoreWrite.Failed
          val existing = firstBytes(reader, GITIGNORE_MAX + 1)
          if (existing.size > GITIGNORE_MAX) return GitignoreWrite.Failed
          // Each byte is one character, whatever the file is written in: what is there is only looked at for its lines.
          val text = String(existing, Charsets.ISO_8859_1)
          val after = gitignoreWith(text, lines) ?: return GitignoreWrite.Nothing
          seam?.invoke("read")
          // Still that file, with the bytes that were read: the new lines belong after exactly those.
          val now = kind()
          if (now == null || !now.isRegularFile || now.fileKey() != held.fileKey()) return GitignoreWrite.Failed
          reader.position(0)
          if (!firstBytes(reader, GITIGNORE_MAX + 1).contentEquals(existing)) return GitignoreWrite.Failed
          seam?.invoke("compared")
          val added = after.substring(text.length).toByteArray(Charsets.UTF_8)
          val bytes = ByteBuffer.wrap(added)
          while (bytes.hasRemaining()) writer.write(bytes)
          // The file of that name has the lines now: a file put in its place while it was opened has not, and
          // j3 does not say that it wrote it.
          val written = secure.newByteChannel(name, read).use { firstBytes(it, GITIGNORE_MAX + added.size + 1) }
          val there = written.size >= existing.size + added.size &&
                      written.copyOfRange(0, existing.size).contentEquals(existing) && written.copyOfRange(written.size - added.size, written.size).contentEquals(added)
          if (!there) return GitignoreWrite.Failed
          GitignoreWrite.Added(lines.distinct().count { line -> text.lineSequence().none { it.trimEnd() == line } })
        }
      }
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
