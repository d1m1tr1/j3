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

/**
 * The file that [typed] names below [base], the folder of the selected row from the top of the thread's folder
 * (empty for the top). `a/b.txt` names folders on the way. [existing] are the files that are listed. The disk is not
 * read here: [createNewFile] looks at it when the file is made.
 */
fun newFileTarget(base: String, typed: String, existing: Set<String>): NewFileTarget {
  val name = typed.trim()
  if (name.isEmpty() || name.any { it.isISOControl() }) return NewFileTarget.Refused(NEW_FILE_NO_NAME)
  if (name.startsWith("/") || name.startsWith("~") || name.startsWith("\\")) return NewFileTarget.Refused(NEW_FILE_LEAVES)
  if (name.endsWith("/")) return NewFileTarget.Refused(NEW_FILE_FOLDER)
  val names = (base.split('/') + name.split('/')).filter { it.isNotEmpty() && it != "." }
  if (names.any { it == ".." }) return NewFileTarget.Refused(NEW_FILE_LEAVES)
  // What git keeps for itself is not the thread's to write into.
  if (names.any { it.equals(".git", ignoreCase = true) }) return NewFileTarget.Refused(NEW_FILE_LEAVES)
  if (names.isEmpty()) return NewFileTarget.Refused(NEW_FILE_NO_NAME)
  val relative = names.joinToString("/")
  return if (relative in existing) NewFileTarget.Refused(NEW_FILE_THERE) else NewFileTarget.Ok(relative)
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
      if (!Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS)) return NEW_FILE_LEAVES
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
  val top = Files.newDirectoryStream(files.getPath(root.toString()))
  var opened = top as? java.nio.file.SecureDirectoryStream<Path>
  if (opened == null) {
    top.close()
    // This system cannot open a folder from the one above it: the place is looked at once more, right before the write.
    val file = root.resolve(names.joinToString("/"))
    var at = root
    for (name in names.dropLast(1)) {
      at = at.resolve(name)
      if (!Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS)) return NEW_FILE_LEAVES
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
