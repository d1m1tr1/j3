package j3.changes

import j3.checkpoints.jdkFileSystem
import java.io.IOException
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes

/** The names of git's [path], which has `/` between them; null when it is not a path below a folder. */
private fun namesOf(path: String): List<String>? =
  path.split('/').takeIf { parts -> path.isNotEmpty() && parts.none { it.isEmpty() || it == "." || it == ".." } }

/** Whether every folder between the folder [root] and [file] is a real folder: a link there leads elsewhere. */
internal fun leadsThroughFolders(root: Path, file: Path, known: MutableMap<Path, Boolean> = HashMap()): Boolean {
  val folder = file.parent ?: return false
  if (folder == root) return true
  if (!folder.startsWith(root)) return false
  return known.getOrPut(folder) { Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) && leadsThroughFolders(root, folder, known) }
}

/**
 * The place that the link at git's [path] in the folder [root] names. Null when no link lies there, or a folder on
 * the way is a link itself. A list and a diff show a link as this text: the file that a link leads to is never opened.
 */
fun linkPlace(root: Path, path: String): String? {
  if (namesOf(path) == null) return null
  return try {
    val file = root.resolve(path)
    if (!leadsThroughFolders(root, file) || !Files.isSymbolicLink(file)) null else Files.readSymbolicLink(file).toString()
  }
  catch (_: IOException) {
    null
  }
  catch (_: java.nio.file.InvalidPathException) {
    null
  }
}

/**
 * Opens the plain file at git's [path] in the folder [root] and gives it to [block]. Each folder on the way is opened
 * from the folder above it and no link is followed, also not at the last name: what [block] reads lies in [root],
 * whatever is done to the path meanwhile. Fails with [NoSuchFileException] when no plain file can be reached that
 * way, and with another [IOException] when the file is there and cannot be read.
 *
 * A system that cannot open a folder that way gets the file by its path, the last name not followed. What [block]
 * gave is then dropped when a folder on the way is a link after the read.
 */
internal fun <T> readInside(root: Path, path: String, block: (SeekableByteChannel) -> T): T {
  val names = namesOf(path) ?: throw NoSuchFileException(path)
  val files = jdkFileSystem()
  val read = setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
  fun gone(): Nothing = throw NoSuchFileException(path)
  val top = try { Files.newDirectoryStream(files.getPath(root.toString())) } catch (_: java.nio.file.InvalidPathException) { gone() }
  var opened = top as? SecureDirectoryStream<Path>
  if (opened == null) {
    top.close()
    val file = root.resolve(path)
    if (!leadsThroughFolders(root, file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) gone()
    val answer = Files.newByteChannel(file, read).use(block)
    if (!leadsThroughFolders(root, file)) gone()
    return answer
  }
  try {
    for (name in names.dropLast(1)) {
      // A link or a file where a folder was: nothing lies behind it.
      val next = try { opened!!.newDirectoryStream(files.getPath(name), LinkOption.NOFOLLOW_LINKS) } catch (e: java.nio.file.AccessDeniedException) { throw e } catch (_: IOException) { gone() }
      opened!!.close()
      opened = next as? SecureDirectoryStream<Path> ?: run {
        next.close()
        throw IOException("this system cannot open a folder without following links")
      }
    }
    val name = files.getPath(names.last())
    // Looked at first: a pipe or a folder is not opened.
    val kind: BasicFileAttributes = try {
      opened!!.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
    }
    catch (e: java.nio.file.AccessDeniedException) { throw e }
    catch (_: IOException) { gone() }
    if (!kind.isRegularFile) gone()
    val channel = try {
      opened!!.newByteChannel(name, read)
    }
    catch (e: java.nio.file.AccessDeniedException) { throw e }
    // A link lies there by now, or nothing.
    catch (_: java.nio.file.FileSystemException) { gone() }
    return channel.use(block)
  }
  catch (_: java.nio.file.InvalidPathException) {
    gone()
  }
  finally {
    opened?.close()
  }
}

/** The first bytes of [channel], [max] at most. */
internal fun firstBytes(channel: SeekableByteChannel, max: Int): ByteArray = java.nio.channels.Channels.newInputStream(channel).readNBytes(max)

/**
 * The id git gives the bytes of [channel] as a file, in the form of [like], another id of the same repository.
 * Nothing is written, and git is not run. Null when the file changed its size while it was read.
 */
internal fun blobId(channel: SeekableByteChannel, like: String): String? {
  val digest = java.security.MessageDigest.getInstance(if (like.length == 64) "SHA-256" else "SHA-1")
  val size = channel.size()
  digest.update("blob $size\u0000".toByteArray())
  val buffer = java.nio.ByteBuffer.allocate(64 * 1024)
  var read = 0L
  while (true) {
    buffer.clear()
    val count = channel.read(buffer)
    if (count < 0) break
    read += count
    buffer.flip()
    digest.update(buffer)
  }
  if (read != size) return null
  return java.util.HexFormat.of().formatHex(digest.digest())
}
