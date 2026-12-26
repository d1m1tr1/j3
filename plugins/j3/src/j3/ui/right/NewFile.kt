package j3.ui.right

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** Where a new file goes, or why it is not made. */
sealed interface NewFileTarget {
  /** [relative] is from the top of the thread's folder, with `/` between the names. */
  data class Ok(val relative: String) : NewFileTarget
  data class Refused(val reason: String) : NewFileTarget
}

const val NEW_FILE_NO_NAME = "Type a name."
const val NEW_FILE_THERE = "A file with this name is already there."
const val NEW_FILE_LEAVES = "The name leaves the thread's folder."
const val NEW_FILE_FOLDER = "A name cannot end in /."
const val NEW_FOLDER_THERE = "A folder with this name is already there."

/**
 * The file that [typed] names below [base], the folder of the selected row from the top of the thread's folder
 * (empty for the top). `a/b.txt` names folders on the way. [existing] are the files that are listed. The disk is not
 * read here: [createNewFile] looks at it when the file is made. On [windows] a name that no file can have there is
 * refused with its reason, and another case is the same name.
 */
fun newFileTarget(base: String, typed: String, existing: Set<String>, windows: Boolean = j3.agents.ON_WINDOWS): NewFileTarget {
  val name = typed.trim()
  if (name.isEmpty() || name.any { it.isISOControl() }) return NewFileTarget.Refused(NEW_FILE_NO_NAME)
  if (name.startsWith("/") || name.startsWith("~") || name.startsWith("\\")) return NewFileTarget.Refused(NEW_FILE_LEAVES)
  if (name.endsWith("/")) return NewFileTarget.Refused(NEW_FILE_FOLDER)
  val names = (base.split('/') + name.split('/')).filter { it.isNotEmpty() && it != "." }
  if (names.any { it == ".." }) return NewFileTarget.Refused(NEW_FILE_LEAVES)
  // What git keeps for itself is not the thread's to write into.
  if (names.any { j3.disk.isGitName(it, windows) }) return NewFileTarget.Refused(NEW_FILE_LEAVES)
  if (names.isEmpty()) return NewFileTarget.Refused(NEW_FILE_NO_NAME)
  if (windows) for (one in names) j3.disk.windowsNameProblem(one)?.let { return NewFileTarget.Refused("$one $it.") }
  val relative = names.joinToString("/")
  return if (relative in existing || windows && existing.any { it.equals(relative, ignoreCase = true) }) NewFileTarget.Refused(NEW_FILE_THERE) else NewFileTarget.Ok(relative)
}

/**
 * Makes the empty file [relative] in [folder], with the folders on the way. Null when it was made; else why not.
 * The place is looked at with its links followed ([insideFolder]): a link on the way that leaves the folder
 * refuses, and so does a link in the file's own place. Then each folder on the way is made or found by itself, and
 * a link among them refuses; and the file is made from the folder down with no link followed, where the system can
 * open a folder so. A file that is there, also one that appeared a moment ago, is never replaced. [afterLook] and
 * [beforeWrite] run between the steps: for tests of what changes meanwhile. Writes to the disk: not for the UI thread.
 */
fun createNewFile(folder: Path, relative: String, afterLook: () -> Unit = {}, beforeWrite: () -> Unit = {}): String? {
  val place = insideFolder(folder, relative) ?: return NEW_FILE_LEAVES
  // A link inside the folder that leads elsewhere in it: the file would not be where its name says.
  if (place.relative != relative) return NEW_FILE_LEAVES
  if (Files.exists(place.file, LinkOption.NOFOLLOW_LINKS)) return NEW_FILE_THERE
  afterLook()
  return try {
    val root = folder.toRealPath()
    val names = relative.split('/')
    var at = root
    for (name in names.dropLast(1)) {
      at = at.resolve(name)
      // One folder at a time, each looked at as it is: a link that stands where a folder was is not gone through.
      if (!Files.exists(at, LinkOption.NOFOLLOW_LINKS)) {
        try { Files.createDirectory(at) } catch (_: FileAlreadyExistsException) {}
      }
      if (!j3.disk.isRealFolder(at)) return NEW_FILE_LEAVES
    }
    beforeWrite()
    makeInside(root, names)
  }
  catch (_: FileAlreadyExistsException) {
    NEW_FILE_THERE
  }
  catch (_: IOException) {
    "The file could not be made."
  }
}

/** Makes the empty file at [names] below [root], each folder opened from the one above it with no link followed. */
private fun makeInside(root: Path, names: List<String>): String? {
  val files = j3.checkpoints.jdkFileSystem()
  val make = setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
  val top = j3.disk.openFolder(files.getPath(root.toString()))
  var opened = top as? java.nio.file.SecureDirectoryStream<Path>
  if (opened == null) {
    top.close()
    // This system cannot open a folder from the one above it: the place is looked at once more, right before the write.
    val file = root.resolve(names.joinToString("/"))
    var at = root
    for (name in names.dropLast(1)) {
      at = at.resolve(name)
      if (!j3.disk.isRealFolder(at)) return NEW_FILE_LEAVES
    }
    Files.newByteChannel(file, make).close()
    return null
  }
  try {
    for (name in names.dropLast(1)) {
      val above = opened!!
      val next = try {
        above.newDirectoryStream(files.getPath(name), LinkOption.NOFOLLOW_LINKS)
      }
      catch (_: IOException) {
        // A link or a file where the folder was.
        return NEW_FILE_LEAVES
      }
      opened = next as? java.nio.file.SecureDirectoryStream<Path> ?: run {
        next.close()
        return NEW_FILE_LEAVES
      }
      above.close()
    }
    opened!!.newByteChannel(files.getPath(names.last()), make).close()
    return null
  }
  finally {
    opened?.close()
  }
}

/**
 * The folder that [typed] names below [base], as [newFileTarget] takes a file: the same refusals, and a slash at the
 * end names the same folder. A listed file of that name is there; so is a folder that holds a listed file, also in
 * another case, as a disk that ignores case has it.
 */
fun newFolderTarget(base: String, typed: String, existing: Set<String>, windows: Boolean = j3.agents.ON_WINDOWS): NewFileTarget {
  val name = typed.trim().let { if (it.length > 1) it.trimEnd('/') else it }
  val target = newFileTarget(base, name, existing, windows)
  if (target !is NewFileTarget.Ok) return target
  val small = target.relative.lowercase() + "/"
  return if (existing.any { it.lowercase().startsWith(small) }) NewFileTarget.Refused(NEW_FOLDER_THERE) else target
}

/**
 * Makes the folder [relative] in [folder], with the folders on the way, as [createNewFile] makes a file: a link on
 * the way refuses, and nothing that is there is replaced. [base], the folder the user asked in, must still be
 * there. Each folder is made in the folder above it as the system holds that one open ([j3.checkpoints.NativeFolders]),
 * so a folder on the way that becomes a link meanwhile gets nothing made through it. [afterLook] runs between the
 * look and the making, [beforeMake] before each folder is made, with its path: for tests. Writes to the disk: not
 * for the UI thread.
 */
fun createNewFolder(folder: Path, relative: String, base: String = "", afterLook: () -> Unit = {}, beforeMake: (String) -> Unit = {}): String? {
  val place = insideFolder(folder, relative) ?: return NEW_FILE_LEAVES
  if (place.relative != relative) return NEW_FILE_LEAVES
  fun there(at: Path) = if (j3.disk.isRealFolder(at)) NEW_FOLDER_THERE else NEW_FILE_THERE
  if (Files.exists(place.file, LinkOption.NOFOLLOW_LINKS)) return there(place.file)
  if (base.isNotEmpty() && !j3.disk.isRealFolder(folder.resolve(base))) return "$base is not there any more."
  afterLook()
  return try {
    val root = folder.toRealPath()
    val names = relative.split('/')
    val held = j3.checkpoints.NativeFolders.open(root, j3.disk.attributesOf(root).fileKey())
      ?: return makeByPath(root, names, beforeMake)
    held.use { ops ->
      for (index in names.indices) {
        val parent = names.subList(0, index)
        val name = names[index]
        beforeMake((parent + name).joinToString("/"))
        val above = parent.fold(root) { at, next -> at.resolve(next) }
        // The folder above as it is now, with no link followed: the system makes the new one only in that folder.
        val attributes = j3.disk.attributesOf(above, LinkOption.NOFOLLOW_LINKS)
        if (!attributes.isDirectory) return NEW_FILE_LEAVES
        try {
          ops.makeFolder(parent, name, attributes.fileKey())
        }
        catch (_: FileAlreadyExistsException) {
          if (index == names.size - 1) return there(above.resolve(name))
        }
        if (!j3.disk.isRealFolder(above.resolve(name))) return NEW_FILE_LEAVES
      }
    }
    null
  }
  catch (_: IOException) {
    "The folder could not be made."
  }
}

/** [createNewFolder] where the system cannot make a folder in an open one: each step is looked at by its path. */
private fun makeByPath(root: Path, names: List<String>, beforeMake: (String) -> Unit): String? {
  var at = root
  for ((index, name) in names.withIndex()) {
    beforeMake(names.subList(0, index + 1).joinToString("/"))
    if (!j3.disk.isRealFolder(at)) return NEW_FILE_LEAVES
    at = at.resolve(name)
    try { Files.createDirectory(at) }
    catch (_: FileAlreadyExistsException) { if (index == names.size - 1) return if (Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS)) NEW_FOLDER_THERE else NEW_FILE_THERE }
    if (!j3.disk.isRealFolder(at)) return NEW_FILE_LEAVES
  }
  return if (at.toRealPath().startsWith(root)) null else NEW_FILE_LEAVES
}

/**
 * Looks at the row at [path] of [folder] (empty for the top) again before an act: the folders on the way are resolved
 * inside [folder], and the last name is taken as it is, no link followed. Says why the act is refused: the row is
 * gone, is a link now, or is another [kind] than the menu saw ([outsideRefusal]); null when it is what it was.
 * Reads the disk: not for the UI thread.
 */
fun lookAgain(folder: Path, path: String, kind: RowKind): String? {
  val top = runCatching { folder.toRealPath() }.getOrNull() ?: return "The folder is gone."
  val above = path.substringBeforeLast('/', "")
  val parent = if (above.isEmpty()) top else insideFolder(top, above)?.takeIf { it.relative == above }?.file ?: return "$path is not inside the folder."
  val file = if (path.isEmpty()) top else parent.resolve(path.substringAfterLast('/'))
  val refusal = outsideRefusal(kind, Files.exists(file, LinkOption.NOFOLLOW_LINKS), j3.disk.isLink(file), j3.disk.isRealFolder(file))
  return refusal?.let { "${path.ifEmpty { folder.fileName?.toString() ?: path }}: $it" }
}
