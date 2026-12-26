package j3.grammars

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/** The folder of j3's grammars among its resources: a folder for each bundle, and [GRAMMARS_INDEX]. */
const val GRAMMARS_RESOURCE = "j3/grammars"

/** The list of every file of the grammars: a line for each, its SHA-256 in hex, a space, and its path under [GRAMMARS_RESOURCE]. */
const val GRAMMARS_INDEX = "$GRAMMARS_RESOURCE/index.txt"

/** The file that is written last into an unpacked folder: a folder without it is not used. */
const val UNPACKED_MARK = ".complete"

/** The file in the folder of unpacked grammars that two starts lock in turn while a folder is put in place. */
const val UNPACK_LOCK = ".lock"

/** One file of the grammars: its [path] under [GRAMMARS_RESOURCE], `/` between its folders, and the SHA-256 of its bytes. */
data class GrammarFile(val path: String, val sha256: String)

private val SHA256 = Regex("[0-9a-f]{64}")

/**
 * The files the index [text] names. A line that is no SHA-256 and a path, or whose path is absolute, goes up a
 * folder, has a backslash, a colon (a drive on Windows), an empty part or no folder of a bundle, is refused: an
 * [IllegalArgumentException].
 */
fun parseIndex(text: String): List<GrammarFile> = text.lines().filter { it.isNotBlank() }.map { line ->
  val sha = line.substringBefore(' ')
  val path = line.substringAfter(' ', "")
  require(SHA256.matches(sha)) { "not a SHA-256: $line" }
  val parts = path.split('/')
  require(parts.size >= 2 && !path.contains('\\') && !path.contains(':') && parts.none { it.isEmpty() || it == "." || it == ".." }) { "not a path of a bundle: $line" }
  GrammarFile(path, sha)
}

/** The bundles of [files], by name, in order: the first folder of each path. */
fun bundleNames(files: List<GrammarFile>): List<String> = files.map { it.path.substringBefore('/') }.distinct().sorted()

/** The name of the folder the grammars of the index [index] are unpacked to: a part of its SHA-256, so a changed grammar gets a folder of its own. */
fun unpackedName(index: ByteArray): String = sha256(index).take(16)

private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * The folder in [root] that holds the grammars of the index [index] as files, which the TextMate plugin reads from a
 * disk only. A folder that was unpacked before is used as it is. Else each file of [files] is read with [read] and
 * checked against its SHA-256, all of them are written to a new folder, and that folder is moved into place at once,
 * so a folder is either whole or not there. The move is done under a lock, in this process and on [UNPACK_LOCK] for
 * other starts: a folder of the name without its mark (left by a start that stopped) is replaced, and a whole one
 * that another start put there is kept. Null when a file cannot be read or is not what the index says.
 */
fun unpackGrammars(root: Path, index: ByteArray, files: List<GrammarFile>, read: (String) -> ByteArray?): Path? {
  val target = root.resolve(unpackedName(index))
  if (Files.isRegularFile(target.resolve(UNPACKED_MARK))) return target
  Files.createDirectories(root)
  val work = Files.createTempDirectory(root, "unpacking-")
  try {
    for (file in files) {
      val bytes = read(file.path) ?: return null
      if (sha256(bytes) != file.sha256) return null
      val path = work.resolve(file.path).normalize()
      require(path.startsWith(work) && path != work) { "not in the folder: ${file.path}" }
      Files.createDirectories(path.parent)
      Files.write(path, bytes)
    }
    Files.write(work.resolve(UNPACKED_MARK), ByteArray(0))
    synchronized(PUBLISHING) {
      FileChannel.open(root.resolve(UNPACK_LOCK), StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { channel ->
        channel.lock().use {
          // Another start may have put a whole folder there while this one read its files.
          if (Files.isRegularFile(target.resolve(UNPACKED_MARK))) return target
          if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) deleteFolder(target)
          Files.move(work, target, StandardCopyOption.ATOMIC_MOVE)
        }
      }
    }
    return target.takeIf { Files.isRegularFile(it.resolve(UNPACKED_MARK)) }
  }
  finally {
    if (Files.exists(work)) deleteFolder(work)
  }
}

/** The lock of this process on the move into place: a file lock is held by the process, not by one of its threads. */
private val PUBLISHING = Any()

/**
 * Removes [folder] and what is in it. A link in it is removed, not followed. A folder in it that cannot be read is an
 * [java.io.IOException], as any other failure: the walk reports it unchecked.
 */
private fun deleteFolder(folder: Path) {
  if (j3.agents.ON_WINDOWS) return j3.disk.deleteWhole(folder)
  try {
    Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
  }
  catch (e: java.io.UncheckedIOException) {
    throw e.cause ?: java.io.IOException(e)
  }
}

/** The name of a folder [unpackGrammars] makes: [unpackedName]'s 16 hex digits. */
private val UNPACKED_NAME = Regex("[0-9a-f]{16}")

/**
 * Removes the folders of older grammars from [root], once [current] (a folder in it) is whole, and gives the folders
 * removed. Only a folder of [root] named as [unpackedName] names one is removed, and never [current] under any spelling.
 * Every folder is opened from the one it is in, without following a link, so nothing outside [root] is reached: a link
 * is removed as a link, and a [root] or [current] that is a link removes nothing. Where the file system cannot open
 * a folder that way, nothing is removed. Done under the lock of [unpackGrammars], and [current] is checked
 * again under it. A failure is given to [failed] with the folder it happened in, never thrown, and the rest still go.
 */
fun removeOlderGrammars(root: Path, current: Path, failed: (Path, java.io.IOException) -> Unit = { _, _ -> }): List<Path> {
  if (current.parent != root) return emptyList()
  val fs = j3.checkpoints.jdkFileSystem()
  val jdkRoot = fs.getPath(root.toString())
  val parent = jdkRoot.parent ?: return emptyList()
  val rootName = jdkRoot.fileName
  val currentName = current.fileName.toString()
  val removed = ArrayList<Path>()
  try {
    synchronized(PUBLISHING) {
      j3.disk.openFolder(parent).use { opened ->
        val above = opened as? SecureDirectoryStream<Path> ?: return emptyList()
        above.newDirectoryStream(rootName, LinkOption.NOFOLLOW_LINKS).use { folder ->
          // The lock is opened from the folder that is held, so a link in place of the folder or of the lock is not followed.
          (openLock(folder, jdkRoot) ?: return emptyList()).use { channel ->
            channel.lock().use {
              val key = wholeFolderKey(folder, fs.getPath(currentName)) ?: return emptyList()
              val names = folder.map { it.fileName }.filter { name ->
                val text = name.toString()
                UNPACKED_NAME.matches(text) && !text.equals(currentName, ignoreCase = true) && attributes(folder, name)?.let { it.isDirectory && it.fileKey() != key } == true
              }
              for (name in names) {
                try {
                  removeIn(folder, name)
                  removed.add(root.resolve(name.toString()))
                }
                catch (e: java.io.IOException) {
                  failed(root.resolve(name.toString()), e)
                }
                catch (e: java.nio.file.DirectoryIteratorException) {
                  failed(root.resolve(name.toString()), e.cause ?: java.io.IOException(e))
                }
              }
            }
          }
        }
      }
    }
  }
  catch (e: java.io.IOException) {
    failed(root, e)
  }
  catch (e: java.nio.file.DirectoryIteratorException) {
    failed(root, e.cause ?: java.io.IOException(e))
  }
  catch (e: java.io.UncheckedIOException) {
    failed(root, e.cause ?: java.io.IOException(e))
  }
  return removed
}

/**
 * The lock file in the held [folder], which lies at [root], open for a file lock; null when there is none to be had.
 * A file opened from a held folder takes no such lock on Windows. There it is opened by its path, and it must be the
 * file that the held folder has.
 */
private fun openLock(folder: SecureDirectoryStream<Path>, root: Path): FileChannel? {
  val name = root.fileSystem.getPath(UNPACK_LOCK)
  val opened = folder.newByteChannel(name, setOf(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))
  if (opened is FileChannel) return opened
  opened.use {
    if (!j3.agents.ON_WINDOWS) return null
    val path = root.resolve(UNPACK_LOCK)
    val lock = FileChannel.open(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
    // Both are open while they are compared. A folder put in the place of this one has another file of that name.
    val same = try { j3.disk.fileKeyOf(it).let { key -> key != null && key == j3.disk.fileKeyOf(path, LinkOption.NOFOLLOW_LINKS) } } catch (e: java.io.IOException) { lock.close(); throw e }
    if (same) return lock
    lock.close()
    return null
  }
}

/** The attributes of [name] in [folder], the link itself when it is one; null when it is not there. */
private fun attributes(folder: SecureDirectoryStream<Path>, name: Path): java.nio.file.attribute.BasicFileAttributes? = try {
  folder.getFileAttributeView(name, java.nio.file.attribute.BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
}
catch (_: java.nio.file.NoSuchFileException) {
  null
}

/** The file key of the folder [name] in [folder] when it is a folder (no link) with its mark; else null. */
private fun wholeFolderKey(folder: SecureDirectoryStream<Path>, path: Path): Any? {
  val own = attributes(folder, path)?.takeIf { it.isDirectory } ?: return null
  return folder.newDirectoryStream(path, LinkOption.NOFOLLOW_LINKS).use { inside ->
    own.fileKey().takeIf { attributes(inside, path.fileSystem.getPath(UNPACKED_MARK))?.isRegularFile == true }
  }
}

/** Removes [name] from [folder]: a folder with what is in it, each opened from the one it is in; a link as a link. */
private fun removeIn(folder: SecureDirectoryStream<Path>, name: Path) {
  val found = attributes(folder, name) ?: return
  if (found.isDirectory) {
    folder.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS).use { inside ->
      val names = inside.map { it.fileName }
      for (child in names) removeIn(inside, child)
    }
    folder.deleteDirectory(name)
  }
  else folder.deleteFile(name)
}
