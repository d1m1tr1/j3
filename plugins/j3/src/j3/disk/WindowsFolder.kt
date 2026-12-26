package j3.disk

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonReadableChannelException
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
import java.nio.file.ClosedDirectoryStreamException
import java.nio.file.DirectoryIteratorException
import java.nio.file.DirectoryStream
import java.nio.file.FileSystemException
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.FileAttributeView
import java.nio.file.attribute.FileTime

/**
 * A folder of Windows that is held open, as the JDK has one on macOS and Linux and not on Windows. Everything happens
 * in the folder that is open, whatever its path leads to by now. A name is the name of one entry in it.
 *
 * A link or junction is never followed, also when a caller does not say so: it is opened as the link it is, or refused.
 */
internal class WindowsFolder(private val disk: WindowsDisk, private val handle: Long, private val path: Path) : SecureDirectoryStream<Path> {
  private var closed = false
  private var listed = false

  /** Runs [act] while the folder is open. No other thread closes it meanwhile: the system gives the number of a closed handle to another file. */
  @Synchronized
  private fun <T> held(act: (Long) -> T): T {
    if (closed) throw ClosedDirectoryStreamException()
    return act(handle)
  }

  /** The open folder itself, for a call that takes two folders. */
  internal fun <T> use(act: (Long) -> T): T = held(act)

  override fun iterator(): MutableIterator<Path> {
    held {
      check(!listed) { "The folder was listed already" }
      listed = true
    }
    return Names()
  }

  private inner class Names : MutableIterator<Path> {
    private var next: Iterator<String> = emptyList<String>().iterator()
    private var first = true
    private var ended = false

    override fun hasNext(): Boolean {
      while (!next.hasNext() && !ended) {
        // A stream that was closed has no more names, as the JDK's own has none.
        val more = try { held { disk.names(it, first) } } catch (_: ClosedDirectoryStreamException) { null } catch (e: IOException) { throw DirectoryIteratorException(e) }
        first = false
        if (more == null) ended = true else next = more.filter { it != "." && it != ".." }.iterator()
      }
      return next.hasNext()
    }

    override fun next(): Path = if (hasNext()) path.resolve(next.next()) else throw NoSuchElementException()

    override fun remove() = throw UnsupportedOperationException()
  }

  override fun newDirectoryStream(path: Path, vararg options: LinkOption): SecureDirectoryStream<Path> = held { folder ->
    WindowsFolder(disk, disk.openEntry(folder, nameOf(path), CAN_READ, Wanted.FOLDER, content = true).handle, this.path.resolve(path))
  }

  override fun newByteChannel(path: Path, options: Set<OpenOption>, vararg attrs: FileAttribute<*>): SeekableByteChannel {
    // The rights of a file come from its folder here. A caller that asks for its own is not given a file with others.
    if (attrs.isNotEmpty()) throw UnsupportedOperationException("a file cannot be given ${attrs.first().name()} when it is made")
    return held { openFile(disk, it, nameOf(path), options) }
  }

  override fun deleteFile(path: Path) = delete(path) { facts -> if (facts.isDirectory) FileSystemException("$path", null, "it is a folder") else null }

  override fun deleteDirectory(path: Path) = delete(path) { facts -> if (facts.isDirectory) null else java.nio.file.NotDirectoryException("$path") }

  private fun delete(path: Path, problem: (WindowsFacts) -> IOException?) = held { folder ->
    disk.withEntry(folder, nameOf(path), CAN_DELETE, Wanted.ANYTHING) { entry ->
      problem(entry.facts)?.let { throw it }
      disk.delete(entry.handle)
    }
  }

  /** Replaces a file at [targetpath], as the same step does on macOS and Linux. */
  override fun move(srcpath: Path, targetdir: SecureDirectoryStream<Path>, targetpath: Path) {
    val target = targetdir as? WindowsFolder ?: throw java.nio.file.ProviderMismatchException()
    val name = newName(nameOf(targetpath))
    held { folder ->
      disk.withEntry(folder, nameOf(srcpath), CAN_DELETE, Wanted.ANYTHING) { entry ->
        target.held { disk.rename(entry.handle, it, name, replace = true) }
      }
    }
  }

  override fun <V : FileAttributeView?> getFileAttributeView(type: Class<V>): V? = view(type, null)

  override fun <V : FileAttributeView?> getFileAttributeView(path: Path, type: Class<V>, vararg options: LinkOption): V? = view(type, nameOf(path))

  private fun <V : FileAttributeView?> view(type: Class<V>, name: String?): V? = if (type == BasicFileAttributeView::class.java) type.cast(View(name)) else null

  /** The facts of the entry [name], or of the folder itself. */
  private inner class View(private val name: String?) : BasicFileAttributeView {
    override fun name(): String = "basic"

    override fun readAttributes(): BasicFileAttributes = held { folder ->
      if (name == null) disk.facts(folder) else disk.withEntry(folder, name, 0, Wanted.ANYTHING) { it.facts }
    }

    override fun setTimes(lastModifiedTime: FileTime?, lastAccessTime: FileTime?, createTime: FileTime?) = held { folder ->
      fun ticks(time: FileTime?) = time?.let(::windowsTicks) ?: 0
      disk.withEntry(folder, name ?: "", CAN_WRITE_FACTS, Wanted.ANYTHING) { disk.setTimes(it.handle, ticks(createTime), ticks(lastAccessTime), ticks(lastModifiedTime)) }
    }
  }

  @Synchronized
  override fun close() {
    if (closed) return
    closed = true
    disk.close(handle)
  }

  companion object {
    /** Holds the folder at the whole path [path]. A link in its last place is followed, as when the JDK lists a folder, unless [followLast] is false. */
    fun open(disk: WindowsDisk, path: Path, followLast: Boolean = true): WindowsFolder =
      WindowsFolder(disk, openPath(disk, path, CAN_READ, Wanted.FOLDER, followLast, content = true).handle, path)
  }
}

/** The one name that [path] is. */
private fun nameOf(path: Path): String {
  if (path.isAbsolute || path.nameCount != 1) throw IOException("$path is not the name of one file")
  return entryName(path.toString())
}

/** Opens the whole path [path]. With [follow] a link in its last place is followed; the folders above are found as Windows finds them. */
internal fun openPath(disk: WindowsDisk, path: Path, rights: Int, wanted: Wanted, follow: Boolean, content: Boolean = false): Opened {
  // `a:b` is a place on the disk A: the JDK ends with an error, not an exception, when there is no such disk.
  val whole = try { path.toAbsolutePath() } catch (e: java.io.IOError) { throw e.cause as? IOException ?: IOException(e) }
  val name = coreName(whole.normalize().toString())
  if (!follow) return disk.openEntry(null, name, rights, wanted, content)
  val handle = disk.open(null, name, rights or CAN_READ_FACTS or CAN_WAIT, OPEN_THERE, ONE_AT_A_TIME or FOR_BACKUP)
  var kept = false
  try {
    val facts = disk.facts(handle)
    if (wanted == Wanted.FOLDER && !facts.isDirectory) throw java.nio.file.NotDirectoryException("$path")
    if (wanted == Wanted.FILE && !facts.isRegularFile) throw FileSystemException("$path", null, "it is not a file")
    kept = true
    return Opened(handle, facts)
  }
  finally {
    if (!kept) disk.close(handle)
  }
}

private val KNOWN_OPTIONS: Set<OpenOption> = setOf(
  StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.APPEND, StandardOpenOption.CREATE, StandardOpenOption.CREATE_NEW,
  StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.SPARSE, StandardOpenOption.SYNC, StandardOpenOption.DSYNC, LinkOption.NOFOLLOW_LINKS,
)

/** Opens the file [name] in the open folder [folder] with the [options] of the JDK. A link there is refused, never followed or written into. */
internal fun openFile(disk: WindowsDisk, folder: Long, name: String, options: Set<OpenOption>): WindowsChannel {
  options.firstOrNull { it !in KNOWN_OPTIONS }?.let { throw UnsupportedOperationException("$it") }
  val append = StandardOpenOption.APPEND in options
  val write = append || StandardOpenOption.WRITE in options
  val read = !write || StandardOpenOption.READ in options
  if (append && StandardOpenOption.READ in options) throw IllegalArgumentException("READ + APPEND not allowed")
  if (append && StandardOpenOption.TRUNCATE_EXISTING in options) throw IllegalArgumentException("APPEND + TRUNCATE_EXISTING not allowed")
  val way = when {
    write && StandardOpenOption.CREATE_NEW in options -> MAKE_NEW
    write && StandardOpenOption.CREATE in options -> OPEN_OR_MAKE
    else -> OPEN_THERE
  }
  if (way != OPEN_THERE) newName(name)
  val through = StandardOpenOption.SYNC in options || StandardOpenOption.DSYNC in options
  val opened = disk.openEntry(
    folder, name, (if (read) CAN_READ else 0) or (if (write) CAN_WRITE else 0), Wanted.FILE, content = true, way,
    NOT_A_FOLDER or if (through) WRITE_THROUGH else 0,
  )
  var kept = false
  try {
    // Emptied only now, when it is known to be a file and no link.
    if (write && way != MAKE_NEW && StandardOpenOption.TRUNCATE_EXISTING in options) disk.cut(opened.handle, 0)
    return WindowsChannel(disk, opened.handle, read, write, append).also { kept = true }
  }
  finally {
    if (!kept) disk.close(opened.handle)
  }
}

private const val PART = 64 * 1024

/** An open file of Windows. [attributes] asks the open file itself, also when its name belongs to another file by now. */
internal class WindowsChannel(
  private val disk: WindowsDisk, private val handle: Long, private val canRead: Boolean, private val canWrite: Boolean, private val append: Boolean,
) : SeekableByteChannel {
  private var at = 0L
  private var closed = false

  @Synchronized
  private fun <T> held(act: (Long) -> T): T {
    if (closed) throw ClosedChannelException()
    return act(handle)
  }

  fun attributes(): WindowsFacts = held(disk::facts)

  override fun read(into: ByteBuffer): Int = held { file ->
    if (!canRead) throw NonReadableChannelException()
    if (!into.hasRemaining()) return@held 0
    val part = ByteArray(minOf(into.remaining(), PART))
    val read = disk.read(file, at, part, part.size)
    if (read > 0) {
      into.put(part, 0, read)
      at += read
    }
    read
  }

  override fun write(from: ByteBuffer): Int = held { file ->
    if (!canWrite) throw NonWritableChannelException()
    var written = 0
    while (from.hasRemaining()) {
      val part = ByteArray(minOf(from.remaining(), PART))
      from.get(from.position(), part)
      val now = disk.write(file, if (append) null else at, part, part.size)
      if (now <= 0) throw IOException("Windows wrote nothing")
      from.position(from.position() + now)
      at += now
      written += now
    }
    if (append) at = disk.facts(file).size
    written
  }

  override fun position(): Long = held { at }

  override fun position(newPosition: Long): SeekableByteChannel {
    require(newPosition >= 0) { "a place in a file is not below 0" }
    held { if (!append) at = newPosition }
    return this
  }

  override fun size(): Long = attributes().size

  override fun truncate(size: Long): SeekableByteChannel {
    require(size >= 0) { "a size is not below 0" }
    held { file ->
      if (!canWrite) throw NonWritableChannelException()
      if (size < disk.facts(file).size) disk.cut(file, size)
      if (at > size) at = size
    }
    return this
  }

  @Synchronized
  override fun isOpen(): Boolean = !closed

  @Synchronized
  override fun close() {
    if (closed) return
    closed = true
    disk.close(handle)
  }
}
