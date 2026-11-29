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
 * refuses, and so does a link in the file's own place. A file that is there, also one that appeared a moment ago,
 * is never replaced. Writes to the disk: not for the UI thread.
 */
fun createNewFile(folder: Path, relative: String): String? {
  val place = insideFolder(folder, relative) ?: return NEW_FILE_LEAVES
  // A link inside the folder that leads elsewhere in it: the file would not be where its name says.
  if (place.relative != relative) return NEW_FILE_LEAVES
  if (Files.exists(place.file, LinkOption.NOFOLLOW_LINKS)) return NEW_FILE_THERE
  return try {
    Files.createDirectories(place.file.parent)
    // Looked at again now that the folders are there: a link put on the way in the meantime is refused.
    if (insideFolder(folder, relative)?.file != place.file) return NEW_FILE_LEAVES
    Files.newByteChannel(place.file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).close()
    null
  }
  catch (_: FileAlreadyExistsException) {
    NEW_FILE_THERE
  }
  catch (_: IOException) {
    "The file could not be made."
  }
}
