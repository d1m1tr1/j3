package j3.worktrees

import java.io.IOException
import java.nio.channels.SeekableByteChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

/** The largest file that is copied into a worktree, and the most paths of one list that are looked at. */
const val COPY_MAX_BYTES = 1_048_576L
const val COPY_MAX_PATHS = 64

/**
 * [path] of a `copyToWorktree` list as the names from the top of the project folder, exactly as it is written;
 * null for one that is not copied: empty, from the root of the disk or of the home, with `..` or `.` in it, with a
 * character no file name of a project has, or with a `.git` anywhere in it: what git keeps for a folder is that
 * folder's, and a copy of it would make the worktree work on another checkout's store. Only the text is looked at.
 */
fun copyNames(path: String): List<String>? {
  if (path.isBlank() || path.startsWith("/") || path.startsWith("~") || '\\' in path || path.any { it.code < 0x20 || it.code == 0x7f }) return null
  val names = path.split('/')
  if (names.any { it.isEmpty() || it == "." || it == ".." || it.equals(".git", ignoreCase = true) }) return null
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

private const val NAME_SHOWN = 80
private const val NAMES_SHOWN = 5

/**
 * [path] as it is said in a line of a thread: a list can be written by someone else, and a name of it is not let
 * break the line, hide in it, or fill it. A character that is no letter of a name is a `?`, and a long name is cut.
 */
fun shownName(path: String): String {
  val plain = buildString(minOf(path.length, NAME_SHOWN + 1)) {
    for (char in path.take(NAME_SHOWN + 1)) {
      val type = Character.getType(char).toByte()
      val hidden = char.isISOControl() || type == Character.FORMAT || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR ||
                   type == Character.SURROGATE || type == Character.PRIVATE_USE || type == Character.UNASSIGNED
      append(if (hidden) '?' else char)
    }
  }
  return if (plain.length > NAME_SHOWN) plain.take(NAME_SHOWN) + "…" else plain
}

/** [paths] as they are said under the pointer: each as [shownName], a few of them, and how many more there are. */
fun shownNames(paths: List<String>, most: Int = 2 * NAMES_SHOWN): String =
  paths.take(most).joinToString(" · ") { shownName(it) } + if (paths.size > most) " · and ${paths.size - most} more" else ""

/** `Copied 2 files into the worktree`; null when none was copied. */
fun copiedNotice(result: CopyResult): String? = when (result.copied.size) {
  0 -> null
  1 -> "Copied 1 file into the worktree"
  else -> "Copied ${result.copied.size} files into the worktree"
}

/**
 * What is said of the files that were not copied; null when every one was copied, was there already, or is not in
 * the project. A few are named, each as [shownName] with its reason; the rest is counted.
 */
fun refusedNotice(result: CopyResult): String? {
  if (result.refused.isEmpty()) return null
  val head = if (result.refused.size == 1) "1 file was not copied into the worktree: " else "${result.refused.size} files were not copied into the worktree: "
  val more = result.refused.size - NAMES_SHOWN
  return head + result.refused.take(NAMES_SHOWN).joinToString("; ") { (path, why) -> "${shownName(path)} ($why)" } + if (more > 0) "; and $more more" else ""
}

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
 * the way, in the project or in the worktree, is refused and never followed: each folder on the way is opened
 * without following a link and held open, and the next step is taken from the folder that is held, not from its
 * name, so a link put in a folder's place in between leads nowhere. A file the worktree has is never written over,
 * whatever it is. A file the project does not have is skipped without a word. The bytes go from one file to the
 * other and nowhere else: nothing is kept, shown, logged or run. A new file has the permissions of its source, and
 * is nobody else's to read while it is written.
 *
 * One thing is done by name, because the system offers no other way here: a folder that the worktree lacks is
 * made by its path, and then opened as every other. Put in a link's way at that moment, an empty folder can be
 * made elsewhere; no file is written there.
 *
 * Reads and writes files: not for the UI thread. [beforeOpen] is a seam for tests: it runs after a source was
 * looked at and before it is opened.
 */
fun copyToWorktree(project: Path, worktree: Path, paths: List<String>, maxBytes: Long = COPY_MAX_BYTES, beforeOpen: (String) -> Unit = {}): CopyResult {
  val listed = paths.distinct()
  fun none() = CopyResult(refused = listed.map { it to NOT_COPIED })
  // Both folders as they really are, once: every step below starts from these and passes no link.
  val from = try { project.toRealPath() } catch (_: IOException) { return none() }
  val to = try { worktree.toRealPath() } catch (_: IOException) { return none() }
  if (!Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(to, LinkOption.NOFOLLOW_LINKS) || from == to) return none()
  val copied = ArrayList<String>()
  val had = ArrayList<String>()
  val missing = ArrayList<String>()
  val refused = ArrayList<Pair<String, String>>()
  try {
    held(from).use { fromTop ->
      held(to).use { toTop ->
        if (fromTop == null || toTop == null) return none()
        for ((index, path) in listed.withIndex()) {
          if (index >= COPY_MAX_PATHS) {
            refused += path to TOO_MANY_PATHS
            continue
          }
          val names = copyNames(path)
          if (names == null) {
            refused += path to NOT_A_PATH
            continue
          }
          val outcome = try {
            copyOne(fromTop.stream, toTop.stream, to, names, maxBytes) { beforeOpen(path) }
          }
          catch (_: IOException) {
            Copied.FAILED
          }
          catch (_: SecurityException) {
            Copied.FAILED
          }
          when (outcome) {
            Copied.DONE -> copied += path
            Copied.THERE -> had += path
            Copied.MISSING -> missing += path
            Copied.LINK -> refused += path to THROUGH_A_LINK
            Copied.OTHER -> refused += path to NOT_A_FILE
            Copied.TOO_LARGE -> refused += path to TOO_LARGE_TO_COPY
            Copied.CHANGED, Copied.FAILED -> refused += path to NOT_COPIED
          }
        }
      }
    }
  }
  catch (_: IOException) {
    return CopyResult(copied, had, missing, refused + listed.filter { path -> path !in copied && path !in had && path !in missing && refused.none { it.first == path } }.map { it to NOT_COPIED })
  }
  return CopyResult(copied, had, missing, refused)
}

private enum class Copied { DONE, THERE, MISSING, LINK, OTHER, TOO_LARGE, CHANGED, FAILED }

/** A folder that is held open: what is in it is reached from it, whatever becomes of its name. Null stream: the system has no such folders. */
private class HeldFolder(val stream: SecureDirectoryStream<Path>) : java.io.Closeable {
  override fun close() = stream.close()
}

private fun held(folder: Path): HeldFolder? {
  val stream = Files.newDirectoryStream(folder)
  if (stream is SecureDirectoryStream<Path>) return HeldFolder(stream)
  stream.close()
  return null
}

private sealed interface Step {
  object Missing : Step
  object Link : Step
  object Other : Step
  class Folder(val stream: SecureDirectoryStream<Path>) : Step
}

private fun attributesIn(folder: SecureDirectoryStream<Path>, name: Path): BasicFileAttributes? = try {
  folder.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
}
catch (_: NoSuchFileException) {
  null
}

/** The folder called [name] in the held [folder], opened without following a link. */
private fun enter(folder: SecureDirectoryStream<Path>, name: Path): Step {
  val attributes = attributesIn(folder, name) ?: return Step.Missing
  if (attributes.isSymbolicLink) return Step.Link
  if (!attributes.isDirectory) return Step.Other
  return try {
    Step.Folder(folder.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS))
  }
  catch (_: NoSuchFileException) {
    Step.Missing
  }
  catch (_: IOException) {
    // No folder any more by the time it is opened: a link was put in its place.
    Step.Link
  }
}

private val OWNER_ONLY = PosixFilePermissions.asFileAttribute(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE))

/**
 * Copies the file at [names] below the held folder [fromTop] to the same place below the held folder [toTop],
 * whose path is [to]. Every folder that is opened on the way is closed again here.
 */
private fun copyOne(fromTop: SecureDirectoryStream<Path>, toTop: SecureDirectoryStream<Path>, to: Path, names: List<String>, maxBytes: Long, beforeOpen: () -> Unit): Copied {
  val opened = ArrayList<SecureDirectoryStream<Path>>()
  try {
    val leaf = Path.of(names.last())
    // The folder of the source, step by step from the folder that is held.
    var source = fromTop
    for (name in names.dropLast(1)) {
      when (val step = enter(source, Path.of(name))) {
        Step.Missing, Step.Other -> return Copied.MISSING
        Step.Link -> return Copied.LINK
        is Step.Folder -> source = step.stream.also { opened += it }
      }
    }
    val looked = attributesIn(source, leaf) ?: return Copied.MISSING
    if (looked.isSymbolicLink) return Copied.LINK
    if (!looked.isRegularFile) return Copied.OTHER
    if (looked.size() > maxBytes) return Copied.TOO_LARGE
    // The folder of the target, made where the worktree lacks it.
    var target = toTop
    var targetPath = to
    for (name in names.dropLast(1)) {
      targetPath = targetPath.resolve(name)
      var step = enter(target, Path.of(name))
      if (step == Step.Missing) {
        try { Files.createDirectory(targetPath) } catch (_: FileAlreadyExistsException) {}
        step = enter(target, Path.of(name))
      }
      when (step) {
        is Step.Folder -> target = step.stream.also { opened += it }
        // A link, a file, or a folder that was made somewhere else than in the folder that is held.
        else -> return Copied.LINK
      }
    }
    // The worktree has it, as a file, a folder or a link, whole or broken: it is left as it is.
    if (attributesIn(target, leaf) != null) return Copied.THERE
    beforeOpen()
    val posix = try {
      source.getFileAttributeView(leaf, PosixFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)?.readAttributes()?.permissions()
    }
    catch (_: UnsupportedOperationException) { null }
    catch (_: NoSuchFileException) { return Copied.CHANGED }
    val input: SeekableByteChannel = try {
      source.newByteChannel(leaf, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))
    }
    catch (_: IOException) {
      // Gone, or a link by now: not the file that was looked at.
      return Copied.CHANGED
    }
    input.use {
      // The file that was opened is the one that was looked at: one put in its place in between is not copied.
      val now = attributesIn(source, leaf)
      if (now == null || !now.isRegularFile || now.fileKey() != looked.fileKey()) return Copied.CHANGED
      val output = try {
        // Made new or not at all, in the folder that is held: a file, a folder or a link that is there is never written to or through.
        target.newByteChannel(leaf, setOf(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW, LinkOption.NOFOLLOW_LINKS), OWNER_ONLY)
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
        if (posix != null) target.getFileAttributeView(leaf, PosixFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)?.setPermissions(posix)
        whole = true
      }
      finally {
        // Half a file is no file: what was begun and not finished is taken away again, from the folder that is held.
        if (!whole) try { target.deleteFile(leaf) } catch (_: IOException) {}
      }
    }
    return Copied.DONE
  }
  finally {
    for (folder in opened.asReversed()) try { folder.close() } catch (_: IOException) {}
  }
}
