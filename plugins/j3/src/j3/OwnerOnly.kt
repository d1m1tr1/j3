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
