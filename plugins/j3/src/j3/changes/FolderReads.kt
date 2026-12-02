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
internal fun namesOf(path: String): List<String>? =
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
 *
 * A [strict] read is not made that way: on such a system it fails with an [IOException].
 *
 * The file is opened and read on a thread of its own, and [block] runs there. After [timeoutMs] the caller goes on
 * with an [IOException]: a pipe that took the place of the file after it was looked at would hold the open for good.
 */
internal fun <T> readInside(
  root: Path, path: String, timeoutMs: Long = READ_LIMIT_MS, strict: Boolean = false,
  /** For a test: what happens right before the file is opened. */ beforeOpen: () -> Unit = {},
  /** [root] is a real path, resolved by the caller: a link in its place, at its last name too, is no way in. */ rootIsReal: Boolean = false,
  block: (SeekableByteChannel) -> T,
): T {
  val pending = PendingOpen()
  val reading = try {
    readers.submit(java.util.concurrent.Callable { readInsideNow(root, path, strict, beforeOpen = beforeOpen, pending = pending, rootIsReal = rootIsReal, block = block) })
  }
  catch (_: java.util.concurrent.RejectedExecutionException) {
    throw IOException("too many files are being read: $path is not read now")
  }
  try {
    return reading.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
  }
  catch (e: java.util.concurrent.ExecutionException) {
    throw e.cause ?: e
  }
  catch (_: java.util.concurrent.TimeoutException) {
    reading.cancel(true)
    // An open that waits on a FIFO does not hear the cancel: see [release].
    release(pending)
    throw IOException("$path could not be read in time")
  }
  catch (_: InterruptedException) {
    // Whoever asked was told to stop: the flag is kept for it, whatever the freeing below does. A reader stuck on a FIFO is freed as at the limit.
    reading.cancel(true)
    try {
      release(pending)
    }
    finally {
      Thread.currentThread().interrupt()
    }
    throw java.io.InterruptedIOException("the read of $path was stopped")
  }
}

/** How long one file may take to open and read: as long as a git command may take. */
private const val READ_LIMIT_MS = 60_000L

/** The most files read at once; more wait their turn, and past a queue of [READS_WAITING] a read is refused. */
internal const val READERS_MAX = 8
private const val READS_WAITING = 256

private val readers = java.util.concurrent.ThreadPoolExecutor(
  READERS_MAX, READERS_MAX, 30, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.ArrayBlockingQueue(READS_WAITING),
  { work -> Thread(work, "j3-folder-read").also { it.isDaemon = true } },
).apply { allowCoreThreadTimeOut(true) }

/** Where a read is about to open its file: the folder, opened, and the name in it. What frees a read stuck there opens that very file. */
internal class PendingOpen {
  @Volatile var folder: SecureDirectoryStream<Path>? = null
  @Volatile var name: Path? = null
}

/** How many readers are reading now. */
internal fun readersBusy(): Int = readers.activeCount

/**
 * Frees a reader that waits in the open of a FIFO ([pending]): opens that very file, through the folder the reader
 * holds and with no link followed, for reading and writing. That open never waits, and nothing is written: the
 * reader's open returns, and it is free again. A file that is no FIFO by then is left alone.
 */
private fun release(pending: PendingOpen) {
  val folder = pending.folder ?: return
  val name = pending.name ?: return
  val opener = Thread({
    try {
      val kind = folder.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
      if (kind.isOther) folder.newByteChannel(name, setOf(StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)).close()
    }
    catch (_: Exception) {}
  }, "j3-folder-read-release").also { it.isDaemon = true }
  opener.start()
  opener.join(2_000)
}

/** As [readInside], on this thread. Without [secure] it reads as a system does that cannot open a folder from the one above it. */
internal fun <T> readInsideNow(
  root: Path, path: String, strict: Boolean = false, secure: Boolean = true, beforeOpen: () -> Unit = {}, pending: PendingOpen? = null, rootIsReal: Boolean = false,
  block: (SeekableByteChannel) -> T,
): T {
  val names = namesOf(path) ?: throw NoSuchFileException(path)
  val files = jdkFileSystem()
  val read = setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
  fun gone(): Nothing = throw NoSuchFileException(path)
  val rootPath = try { files.getPath(root.toString()) } catch (_: java.nio.file.InvalidPathException) { gone() }
  // The root opened is the folder it was looked at as: one swapped between the look and the open is no way in. A root
  // the caller resolved ([rootIsReal]) is no link either, at its last name too.
  // Asked only where a folder can be held open (a system without that has no key, as Windows, and reads as before).
  val rootKey = try {
    val follow = if (rootIsReal) arrayOf(LinkOption.NOFOLLOW_LINKS) else emptyArray()
    Files.readAttributes(rootPath, BasicFileAttributes::class.java, *follow).takeIf { it.isDirectory }?.fileKey()
  }
  catch (_: IOException) { null }
  val top = Files.newDirectoryStream(rootPath)
  var opened = (top as? SecureDirectoryStream<Path>).takeIf { secure }
  if (opened != null) {
    val openedKey = try { opened.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey() } catch (_: IOException) { null }
    if (rootKey == null || openedKey != rootKey) {
      top.close()
      gone()
    }
  }
  if (opened == null) {
    top.close()
    // By its path a file can be read through a link that stands on the way only for a moment: not for a strict read.
    if (strict) throw IOException("this system cannot open a folder without following links")
    val file = root.resolve(path)
    if (!leadsThroughFolders(root, file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) gone()
    beforeOpen()
    val answer = Files.newByteChannel(file, read).use(block)
    if (!leadsThroughFolders(root, file)) gone()
    return answer
  }
  try {
    for (name in names.dropLast(1)) {
      // A link or a file where a folder was: nothing lies behind it.
      val above = opened!!
      val next = try { above.newDirectoryStream(files.getPath(name), LinkOption.NOFOLLOW_LINKS) } catch (e: java.nio.file.AccessDeniedException) { throw e } catch (_: IOException) { gone() }
      // Held from here on: the folder below is closed at the end, also when the close of the one above fails.
      opened = next as? SecureDirectoryStream<Path> ?: run {
        next.close()
        throw IOException("this system cannot open a folder without following links")
      }
      above.close()
    }
    val name = files.getPath(names.last())
    // Looked at first: a pipe or a folder is not opened.
    val kind: BasicFileAttributes = try {
      opened!!.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
    }
    catch (e: java.nio.file.AccessDeniedException) { throw e }
    catch (_: IOException) { gone() }
    if (!kind.isRegularFile) gone()
    pending?.folder = opened
    pending?.name = name
    beforeOpen()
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
 * Nothing is written, and git is not run. [size] is the size of the file when the read began. Null when the file
 * changed its size while it was read.
 */
internal fun blobId(channel: SeekableByteChannel, like: String, size: Long = channel.size()): String? {
  val digest = java.security.MessageDigest.getInstance(if (like.length == 64) "SHA-256" else "SHA-1")
  digest.update("blob $size\u0000".toByteArray())
  val buffer = java.nio.ByteBuffer.allocate(64 * 1024)
  var read = 0L
  while (true) {
    buffer.clear()
    val count = channel.read(buffer)
    if (count < 0) break
    read += count
    // It grows while it is read: a file that never stops growing is not read without end.
    if (read > size) return null
    buffer.flip()
    digest.update(buffer)
  }
  if (read != size) return null
  return java.util.HexFormat.of().formatHex(digest.digest())
}
