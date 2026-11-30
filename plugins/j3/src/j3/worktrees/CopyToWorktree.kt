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
  /** Of the [refused]: those of which half a file is left, because it could not be emptied. */
  val left: List<String> = emptyList(),
  /** Of the [refused]: those whose file was begun and is left, empty. It is not deleted by its name, which can lead to another file by then. */
  val emptied: List<String> = emptyList(),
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
 * the project. A few are named, each as [shownName] with its reason; the rest is counted. Every file of which a part is left in the
 * worktree is named.
 */
fun refusedNotice(result: CopyResult): String? {
  if (result.refused.isEmpty()) return null
  val head = if (result.refused.size == 1) "1 file was not copied into the worktree: " else "${result.refused.size} files were not copied into the worktree: "
  val more = result.refused.size - NAMES_SHOWN
  val named = head + result.refused.take(NAMES_SHOWN).joinToString("; ") { (path, why) -> "${shownName(path)} ($why)" } + if (more > 0) "; and $more more" else ""
  // What is left is the user's to take away: each is named, however long the list.
  val emptied = if (result.emptied.isEmpty()) ""
  else (if (result.emptied.size == 1) ". An empty file is" else ". Empty files are") + " left in the worktree: " + result.emptied.joinToString("; ") { shownName(it) }
  if (result.left.isEmpty()) return named + emptied
  val parts = if (result.left.size == 1) "Part of a file is" else "Parts of files are"
  return "$named$emptied. $parts left in the worktree and could not be emptied: " + result.left.joinToString("; ") { shownName(it) }
}

const val NOT_A_PATH = "not a path inside the project"
const val THROUGH_A_LINK = "a link is on the way"
const val NOT_A_FILE = "not a regular file"
const val FOLDER_LEFT = "a link is on the way, and an empty folder that was made behind it is left there"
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
 * Every step is looked at without following a link, and looked at again where it counts: the source is opened
 * without following a link and must then be the file that was looked at, in its place; the new file is made empty
 * and must then be where it was meant to be, in the worktree as it really is, before a byte goes into it. A link
 * put in a folder's place in between therefore gets an empty file at most. Bytes go to the file that was opened and
 * to no name. A file that was begun and not finished is emptied through the open file and left, and it is said:
 * its name can lead to another file by then, so nothing is deleted by it. The permissions are set without
 * following a link, after a look that the name still leads to the file that was written.
 *
 * What this does not hold against is a program with the user's rights that swaps files in the very moment
 * between two of these looks and swaps them back: the platform gives j3 no way to hold a folder open and work
 * from it (its file system is the IDE's own, which has no such folders). Such a program can read and write the
 * same files itself.
 *
 * Reads and writes files: not for the UI thread. [beforeOpen] is a seam for tests: it runs after a source was
 * looked at and before it is opened, and [beforeFinish] after the bytes went, before the permissions are set.
 * [truncate] empties a file that was begun; one that it cannot empty is in [CopyResult.left].
 */
fun copyToWorktree(
  project: Path, worktree: Path, paths: List<String>, maxBytes: Long = COPY_MAX_BYTES,
  truncate: (java.nio.channels.SeekableByteChannel) -> Unit = { it.truncate(0) }, onFolder: (FolderStep, Path) -> Unit = { _, _ -> },
  beforeFinish: (String) -> Unit = {}, beforeOpen: (String) -> Unit = {},
): CopyResult {
  val emptied = ArrayList<String>()
  val copied = ArrayList<String>()
  val had = ArrayList<String>()
  val missing = ArrayList<String>()
  val refused = ArrayList<Pair<String, String>>()
  val left = ArrayList<String>()
  // Both folders as they really are, once: every step below starts from these and passes no link.
  val from = try { project.toRealPath() } catch (_: IOException) { return CopyResult(refused = paths.distinct().map { it to NOT_COPIED }) }
  val to = try { worktree.toRealPath() } catch (_: IOException) { return CopyResult(refused = paths.distinct().map { it to NOT_COPIED }) }
  if (!Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(to, LinkOption.NOFOLLOW_LINKS) || from == to) {
    return CopyResult(refused = paths.distinct().map { it to NOT_COPIED })
  }
  // Which folders these are, as the disk knows them: a folder or a link put under one of the names later is another.
  val source = try { Top(from, keyOf(from)) } catch (_: IOException) { return CopyResult(refused = paths.distinct().map { it to NOT_COPIED }) }
  val target = try { Top(to, keyOf(to)) } catch (_: IOException) { return CopyResult(refused = paths.distinct().map { it to NOT_COPIED }) }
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
      when (val looked = lookAt(from, names)) {
        Looked.MISSING -> missing += path
        Looked.LINK -> refused += path to THROUGH_A_LINK
        Looked.OTHER -> refused += path to NOT_A_FILE
        is Looked.File -> {
          if (looked.attributes.size() > maxBytes) {
            refused += path to TOO_LARGE_TO_COPY
            continue
          }
          // The worktree has it, as a file, a folder or a link, whole or broken: it is left as it is.
          if (Files.exists(names.fold(to) { at, name -> at.resolve(name) }, LinkOption.NOFOLLOW_LINKS)) {
            had += path
            continue
          }
          var folderLeft = false
          val folder = foldersFor(target, names.dropLast(1), onFolder) { folderLeft = true }
          if (folder == null) {
            refused += path to if (folderLeft) FOLDER_LEFT else THROUGH_A_LINK
            continue
          }
          beforeOpen(path)
          when (copyOne(looked, source, target, names, folder.resolve(names.last()), maxBytes, { beforeFinish(path) }) { begun ->
            // What was begun stays, and is said by its name: emptied, or with what it holds when that cannot be done.
            try { truncate(begun); emptied += path } catch (_: IOException) { left += path } catch (_: SecurityException) { left += path }
          }) {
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
  return CopyResult(copied, had, missing, refused, left, emptied)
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

/**
 * The folder at [names] below [top], made where it is not there; null when a step of it is a link or no folder, or
 * [top] is no longer the folder it was. Before a folder is made, the folder above it is looked at again: it must be
 * the folder the walk saw, as the disk knows it. A folder that was made must then be in the worktree as it really
 * is, in that folder above. One that a link took elsewhere in that moment gets no file, and [left] runs: it is
 * empty, and it is left where it is. Nothing is deleted by a name that can lead to another folder by then.
 */
private fun foldersFor(top: Top, names: List<String>, onFolder: (FolderStep, Path) -> Unit, left: () -> Unit): Path? {
  var at = top.path
  // What the disk knew the folder above by when the walk saw it.
  var above = top.key
  for (name in names) {
    val parent = at
    at = at.resolve(name)
    val attributes = try {
      Files.readAttributes(at, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    }
    catch (_: NoSuchFileException) {
      // Nothing is made under a name that is no longer the worktree: a link there would take the folder elsewhere.
      if (!isStill(top)) return null
      onFolder(FolderStep.BEFORE_LOOK, at)
      if (!isFolderSeen(parent, above)) return null
      onFolder(FolderStep.BEFORE_MAKE, at)
      val made = try {
        Files.createDirectory(at)
        true
      }
      catch (_: FileAlreadyExistsException) {
        // Made by someone else in this moment: looked at as any other.
        false
      }
      if (made && !isMadeInside(at, parent, above, top)) {
        // Not taken away: its name can lead to yet another folder by now, and that one is not j3's to delete.
        left()
        return null
      }
      Files.readAttributes(at, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    }
    if (attributes.isSymbolicLink || !attributes.isDirectory) return null
    above = attributes.fileKey()
  }
  return at
}

/** Whether [folder] is a folder and no link, and the folder the disk knew by [key]. */
private fun isFolderSeen(folder: Path, key: Any?): Boolean = try {
  val now = Files.readAttributes(folder, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  now.isDirectory && !now.isSymbolicLink && now.fileKey() == key
}
catch (_: IOException) {
  false
}

/** Whether the folder that was made as [made] really is in [parent], the folder the disk knew by [key], and in [top] as it really is. */
private fun isMadeInside(made: Path, parent: Path, key: Any?, top: Top): Boolean = try {
  val real = made.toRealPath()
  val realParent = real.parent
  real.startsWith(top.path) && real != top.path && realParent != null && isFolderSeen(parent, key) && Files.isSameFile(realParent, parent) && isStill(top)
}
catch (_: IOException) {
  false
}

/** The moments of the making of a folder that a test can step into: before the folder above is looked at again, and between that look and the making. */
enum class FolderStep { BEFORE_LOOK, BEFORE_MAKE }

private enum class Copied { DONE, THERE, CHANGED, TOO_LARGE }

private val OWNER_ONLY = PosixFilePermissions.asFileAttribute(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE))

/**
 * Copies the file that was [looked] at to [target], which must not be there. The source is opened without
 * following a link and must still be the file that was looked at; at most [maxBytes] are taken. Bytes go to the
 * file that was opened only. A file that was made and not finished is handed to [unfinished] while it is still
 * open, which does not throw: nothing is deleted by a name.
 */
private fun copyOne(
  looked: Looked.File, from: Top, to: Top, names: List<String>, target: Path, maxBytes: Long, beforeFinish: () -> Unit,
  unfinished: (java.nio.channels.SeekableByteChannel) -> Unit,
): Copied {
  val posix = try { Files.getPosixFilePermissions(looked.path, LinkOption.NOFOLLOW_LINKS) } catch (_: UnsupportedOperationException) { null }
  Files.newByteChannel(looked.path, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { input ->
    // The file that was opened is the one that was looked at: one put in its place in between is not copied.
    val now = Files.readAttributes(looked.path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    if (!now.isRegularFile || now.fileKey() != looked.attributes.fileKey() || !isAt(looked.path, from, names)) return Copied.CHANGED
    val output = try {
      // Made new or not at all: a file, a folder or a link that is there is never written to or through.
      if (posix != null) Files.newByteChannel(target, setOf(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW, LinkOption.NOFOLLOW_LINKS), OWNER_ONLY)
      else Files.newByteChannel(target, setOf(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW, LinkOption.NOFOLLOW_LINKS))
    }
    catch (_: FileAlreadyExistsException) {
      return Copied.THERE
    }
    output.use { out ->
      var result: Copied? = null
      try {
        result = writeOne(input, out, posix, to, names, target, maxBytes, beforeFinish)
        return result
      }
      finally {
        // Half a file is no file: what was begun and not finished is emptied while it is open, and left.
        if (result != Copied.DONE) unfinished(out)
      }
    }
  }
}

/** The bytes of [input] to [out], the file that was made as [target], and its permissions: see [copyOne]. */
private fun writeOne(
  input: java.nio.channels.SeekableByteChannel, out: java.nio.channels.SeekableByteChannel, posix: Set<PosixFilePermission>?, to: Top, names: List<String>,
  target: Path, maxBytes: Long, beforeFinish: () -> Unit,
): Copied {
  // Made, and still empty: it must be where it was meant to be, in the worktree as it really is. A folder on
  // the way that became a link in between has led elsewhere: nothing is written there.
  if (!isAt(target, to, names)) return Copied.CHANGED
  // What the disk knows the new file by: the permissions go to this file and to no other under its name.
  val made = Files.readAttributes(target, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()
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
  beforeFinish()
  if (posix != null) {
    // Still the file that was written, in its place: looked at without following a link, and set the same way.
    val now = Files.readAttributes(target, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    if (made == null || !now.isRegularFile || now.fileKey() != made || !isAt(target, to, names)) return Copied.CHANGED
    val view = Files.getFileAttributeView(target, java.nio.file.attribute.PosixFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS) ?: return Copied.CHANGED
    view.setPermissions(posix)
  }
  return Copied.DONE
}

/** What stands at one step of a path, looked at without following a link. */
enum class StepKind { FOLDER, FILE, LINK, OTHER, NONE }

/**
 * Whether the file at [names] below a folder is in that folder by what the disk says, and not by how a path is
 * spelled. Every step on the way is a folder and no link, a file stands at the end, and the folder the file really
 * is in is the folder that was walked to ([sameParent], asked with the names of that folder). [kindOf] says what
 * stands at the names from the top. Two spellings that differ in case can be two folders: only the disk knows.
 */
fun isInsideByIdentity(names: List<String>, kindOf: (List<String>) -> StepKind, sameParent: (List<String>) -> Boolean): Boolean {
  if (names.isEmpty()) return false
  for (count in 1..names.size) {
    val wanted = if (count == names.size) StepKind.FILE else StepKind.FOLDER
    if (kindOf(names.subList(0, count)) != wanted) return false
  }
  return sameParent(names.subList(0, names.size - 1))
}

private fun kindAt(path: Path): StepKind {
  val attributes = try {
    Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  }
  catch (_: NoSuchFileException) {
    return StepKind.NONE
  }
  return when {
    attributes.isSymbolicLink -> StepKind.LINK
    attributes.isDirectory -> StepKind.FOLDER
    attributes.isRegularFile -> StepKind.FILE
    else -> StepKind.OTHER
  }
}

/** A folder the copy works in: its [path] without links as it was at the start, and what the disk knew it by then ([key]; null where a disk gives none). */
private class Top(val path: Path, val key: Any?)

private fun keyOf(folder: Path): Any? = Files.readAttributes(folder, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()

/**
 * Whether [top] is still the folder it was at the start: its path leads through no link, also not above it, a
 * folder stands there, and it is the same folder to the disk. A link or another folder under its name is not it.
 */
private fun isStill(top: Top): Boolean {
  if (top.path.toRealPath() != top.path) return false
  val now = Files.readAttributes(top.path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  return now.isDirectory && !now.isSymbolicLink && now.fileKey() == top.key
}

/**
 * Whether the file that was reached as [path] really is at [names] below [top], a folder without links that is
 * still the folder it was: see [isInsideByIdentity]. The folder the file is in is compared as the disk knows it,
 * whatever its letters.
 */
private fun isAt(path: Path, top: Top, names: List<String>): Boolean = try {
  val root = top.path
  // The top first, and last again: every step below is looked at through its name.
  isStill(top) && isInsideByIdentity(names, { steps -> kindAt(steps.fold(root) { at, name -> at.resolve(name) }) }) { parent ->
    val real = path.toRealPath().parent
    real != null && Files.isSameFile(real, parent.fold(root) { at, name -> at.resolve(name) })
  } && isStill(top)
}
catch (_: IOException) {
  false
}
