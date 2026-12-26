package j3

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

/**
 * What a new file ([folder] false: `rw-------`) or folder (`rwx------`) is made with so that only its owner reads it,
 * where the disk has POSIX permissions ([posix]). Nothing elsewhere (Windows): a file made with POSIX permissions
 * there fails, and the file is made as that disk makes files.
 */
fun ownerOnly(folder: Boolean, posix: Boolean): Array<FileAttribute<*>> =
  if (posix) arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(if (folder) "rwx------" else "rw-------")))
  else emptyArray()

/**
 * [ownerOnly] for a file or folder made in the folder [at], by what the disk of [at] has: a file system can route a
 * folder to a disk of another kind than its own.
 */
fun ownerOnly(at: Path, folder: Boolean): Array<FileAttribute<*>> {
  val posix = try {
    Files.getFileStore(at).supportsFileAttributeView(PosixFileAttributeView::class.java)
  }
  catch (_: java.io.IOException) {
    "posix" in at.fileSystem.supportedFileAttributeViews()
  }
  return ownerOnly(folder, posix)
}

/** What [keepForOwner] closes to everybody else. */
enum class OwnKind { FOLDER, FILE, SOCKET }

/**
 * Makes the new folder ([folder]) or empty file [path] for its owner alone, closed to others from its first moment.
 * Throws where the disk cannot do that, and nothing is left then. A name that is taken is a [java.nio.file.FileAlreadyExistsException].
 */
fun makeForOwner(path: Path, folder: Boolean, windows: Boolean = j3.agents.ON_WINDOWS) {
  if (windows) return makeForOwner(path, folder, WindowsOwnerDisk)
  if (folder) Files.createDirectory(path, *ownerOnly(folder = true, posix = true)) else Files.createFile(path, *ownerOnly(folder = false, posix = true))
}

/**
 * Closes the folder, file or socket [path] to everybody but its owner. Throws where the disk cannot do that. On
 * [windows] what the disk holds then is read back and compared, and a link is refused.
 */
fun keepForOwner(path: Path, kind: OwnKind, windows: Boolean = j3.agents.ON_WINDOWS) {
  if (windows) return keepForOwner(path, kind, WindowsOwnerDisk)
  Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(if (kind == OwnKind.FOLDER) "rwx------" else "rw-------"))
}

/**
 * Makes the new empty file [path] for its owner alone. A disk that knows no owners makes it as it makes files; one that
 * knows them and does not do it is an [java.io.IOException].
 */
fun newFileForOwner(path: Path, windows: Boolean = j3.agents.ON_WINDOWS) {
  if (windows) {
    if (knowsOwners(path)) makeForOwner(path, folder = false, windows = true) else Files.createFile(path)
    return
  }
  try {
    makeForOwner(path, folder = false, windows = false)
  }
  catch (_: UnsupportedOperationException) {
    Files.createFile(path)
  }
}

/** Whether the Windows disk of [path] keeps who may do what: FAT does not. */
internal fun knowsOwners(path: Path): Boolean =
  Files.getFileStore(path.toAbsolutePath().parent).supportsFileAttributeView(java.nio.file.attribute.AclFileAttributeView::class.java)
