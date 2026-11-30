package j3.worktrees

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

/** The largest file that is copied into a worktree, and the most paths of one list that are looked at. */
const val COPY_MAX_BYTES = 1_048_576L
const val COPY_MAX_PATHS = 64

/**
 * [path] of a `copyToWorktree` list as the names from the top of the project folder; null for one that is not
 * copied: empty, from the root of the disk or of the home, with `..` or `.` in it, with a character no file name
 * of a project has, or the `.git` of the repository. Only the text is looked at.
 */
fun copyNames(path: String): List<String>? {
  val text = path.trim()
  if (text.isEmpty() || text.startsWith("/") || text.startsWith("~") || '\\' in text || text.any { it.code < 0x20 || it.code == 0x7f }) return null
  val names = text.split('/')
  if (names.any { it.isEmpty() || it == "." || it == ".." }) return null
  // Nothing of the repository's own store: a worktree has its own.
  if (names.first().equals(".git", ignoreCase = true)) return null
  return names
}

/**
 * What came of copying the files of a list into a worktree, by the paths as the list says them: those [copied],
 * those the worktree [had] already, those the project does not have ([missing]), and those that were [refused],
 * each with the reason. Names only: nothing of a file's content is in here.
 */
data class CopyResult(
  val copied: List<String> = emptyList(), val had: List<String> = emptyList(), val missing: List<String> = emptyList(),
  val refused: List<Pair<String, String>> = emptyList(),
)

/** `Copied 2 files into the worktree`; null when none was copied. */
fun copiedNotice(result: CopyResult): String? = when (result.copied.size) {
  0 -> null
  1 -> "Copied 1 file into the worktree"
  else -> "Copied ${result.copied.size} files into the worktree"
}

/** What is said of the files that were not copied; null when every one was copied, was there already, or is not in the project. */
fun refusedNotice(result: CopyResult): String? =
  if (result.refused.isEmpty()) null
  else (if (result.refused.size == 1) "1 file was not copied into the worktree: " else "${result.refused.size} files were not copied into the worktree: ") +
       result.refused.joinToString("; ") { (path, why) -> "$path ($why)" }

const val NOT_A_PATH = "not a path inside the project"
const val THROUGH_A_LINK = "a link is on the way"
const val NOT_A_FILE = "not a regular file"
const val TOO_LARGE_TO_COPY = "larger than 1 MB"
const val TOO_MANY_PATHS = "more than $COPY_MAX_PATHS paths"
const val NOT_COPIED = "could not be copied"

/**
 * Copies the files at [paths], from the top of the [project] folder, to the same places in the [worktree].
 *
 * Only regular files, of at most [maxBytes], that are in the project folder as it really is. A link anywhere on
 * the way, in the project or in the worktree, is refused and never followed. A file the worktree has is never
 * written over, whatever it is. A file the project does not have is skipped without a word. The bytes go from one
 * file to the other and nowhere else: nothing is kept, shown, logged or run. A new file has the permissions of its
 * source, and is nobody else's to read while it is written.
 *
 * Reads and writes files: not for the UI thread. [beforeOpen] is a seam for tests: it runs after a source was
 * looked at and before it is opened.
 */
fun copyToWorktree(project: Path, worktree: Path, paths: List<String>, maxBytes: Long = COPY_MAX_BYTES, beforeOpen: (String) -> Unit = {}): CopyResult {
  val copied = ArrayList<String>()
  val had = ArrayList<String>()
  val missing = ArrayList<String>()
  val refused = ArrayList<Pair<String, String>>()
  // Both folders as they really are, once: every step below starts from these and passes no link.
  val from = try { project.toRealPath() } catch (_: IOException) { return CopyResult(refused = paths.distinct().map { it to NOT_COPIED }) }
  val to = try { worktree.toRealPath() } catch (_: IOException) { return CopyResult(refused = paths.distinct().map { it to NOT_COPIED }) }
  if (!Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(to, LinkOption.NOFOLLOW_LINKS) || from == to) {
    return CopyResult(refused = paths.distinct().map { it to NOT_COPIED })
  }
  for ((index, path) in paths.distinct().withIndex()) {
    if (index >= COPY_MAX_PATHS) {
      refused += path to TOO_MANY_PATHS
      continue
    }
    val names = copyNames(path)
    if (names == null) {
      refused += path to NOT_A_PATH
      continue
    }
    try {
      when (val source = lookAt(from, names)) {
        Looked.MISSING -> missing += path
        Looked.LINK -> refused += path to THROUGH_A_LINK
        Looked.OTHER -> refused += path to NOT_A_FILE
        is Looked.File -> {
          if (source.attributes.size() > maxBytes) {
            refused += path to TOO_LARGE_TO_COPY
            continue
          }
          // The worktree has it, as a file, a folder or a link, whole or broken: it is left as it is.
          val target = names.fold(to) { at, name -> at.resolve(name) }
          if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            had += path
            continue
          }
          val folder = foldersFor(to, names.dropLast(1))
          if (folder == null) {
            refused += path to THROUGH_A_LINK
            continue
          }
          beforeOpen(path)
          when (copyOne(source, folder.resolve(names.last()), maxBytes)) {
            Copied.DONE -> copied += path
            Copied.THERE -> had += path
            Copied.CHANGED -> refused += path to NOT_COPIED
            Copied.TOO_LARGE -> refused += path to TOO_LARGE_TO_COPY
          }
        }
      }
    }
    catch (_: IOException) {
      refused += path to NOT_COPIED
    }
    catch (_: SecurityException) {
      refused += path to NOT_COPIED
    }
  }
  return CopyResult(copied, had, missing, refused)
}

private sealed interface Looked {
  object MISSING : Looked
  object LINK : Looked
  object OTHER : Looked
  class File(val path: Path, val attributes: BasicFileAttributes) : Looked
}

/** What is at [names] below [root], each step looked at without following a link. */
private fun lookAt(root: Path, names: List<String>): Looked {
  var at = root
  for ((index, name) in names.withIndex()) {
    at = at.resolve(name)
    val attributes = try {
      Files.readAttributes(at, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    }
    catch (_: NoSuchFileException) {
      return Looked.MISSING
    }
    if (attributes.isSymbolicLink) return Looked.LINK
    val last = index == names.size - 1
    if (!last && !attributes.isDirectory) return Looked.MISSING
    if (last) return if (attributes.isRegularFile) Looked.File(at, attributes) else Looked.OTHER
  }
  return Looked.OTHER
}

/** The folder at [names] below [root], made where it is not there; null when a step of it is a link or no folder. */
private fun foldersFor(root: Path, names: List<String>): Path? {
  var at = root
  for (name in names) {
    at = at.resolve(name)
    val attributes = try {
      Files.readAttributes(at, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    }
    catch (_: NoSuchFileException) {
      try {
        Files.createDirectory(at)
      }
      catch (_: FileAlreadyExistsException) {
        // Made by someone else in this moment: looked at as any other.
      }
      Files.readAttributes(at, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    }
    if (attributes.isSymbolicLink || !attributes.isDirectory) return null
  }
  return at
}

private enum class Copied { DONE, THERE, CHANGED, TOO_LARGE }

private val OWNER_ONLY = PosixFilePermissions.asFileAttribute(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE))

/**
 * Copies the file that was [looked] at to [target], which must not be there. The source is opened without
 * following a link and must still be the file that was looked at; at most [maxBytes] are taken, and a file that
 * turns out longer leaves nothing behind.
 */
private fun copyOne(looked: Looked.File, target: Path, maxBytes: Long): Copied {
  val posix = try { Files.getPosixFilePermissions(looked.path, LinkOption.NOFOLLOW_LINKS) } catch (_: UnsupportedOperationException) { null }
  Files.newByteChannel(looked.path, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { input ->
    // The file that was opened is the one that was looked at: one put in its place in between is not copied.
    val now = Files.readAttributes(looked.path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    if (!now.isRegularFile || now.fileKey() != looked.attributes.fileKey()) return Copied.CHANGED
    val output = try {
      // Made new or not at all: a file, a folder or a link that is there is never written to or through.
      if (posix != null) Files.newByteChannel(target, setOf(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW, LinkOption.NOFOLLOW_LINKS), OWNER_ONLY)
      else Files.newByteChannel(target, setOf(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW, LinkOption.NOFOLLOW_LINKS))
    }
    catch (_: FileAlreadyExistsException) {
      return Copied.THERE
    }
    var whole = false
    try {
      output.use { out ->
        val buffer = java.nio.ByteBuffer.allocate(64 * 1024)
        var total = 0L
        try {
          while (true) {
            buffer.clear()
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) return Copied.TOO_LARGE
            buffer.flip()
            while (buffer.hasRemaining()) out.write(buffer)
          }
        }
        finally {
          // What held the bytes on their way holds none of them afterwards.
          java.util.Arrays.fill(buffer.array(), 0)
        }
      }
      if (posix != null) Files.setPosixFilePermissions(target, posix)
      whole = true
    }
    finally {
      // Half a file is no file: what was begun and not finished is taken away again.
      if (!whole) try { Files.deleteIfExists(target) } catch (_: IOException) {}
    }
  }
  return Copied.DONE
}
