package j3.disk

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import j3.update.WindowsFileKey
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException

/** The calls of the system's core that take an open folder and a name in it. The calls for programs above them take whole paths only. */
@Suppress("FunctionName")
internal interface CoreApi : StdCallLibrary {
  fun NtCreateFile(
    handle: Pointer, rights: Int, what: Pointer, answer: Pointer, size: Pointer?, attributes: Int, share: Int, way: Int, options: Int, extra: Pointer?, extraSize: Int,
  ): Int
  fun NtClose(handle: Pointer): Int
  fun NtQueryInformationFile(handle: Pointer, answer: Pointer, info: Pointer, size: Int, kind: Int): Int
  fun NtSetInformationFile(handle: Pointer, answer: Pointer, info: Pointer, size: Int, kind: Int): Int
  fun NtQueryDirectoryFile(
    handle: Pointer, event: Pointer?, routine: Pointer?, context: Pointer?, answer: Pointer, info: Pointer, size: Int, kind: Int, one: Byte, pattern: Pointer?, again: Byte,
  ): Int
  fun NtReadFile(handle: Pointer, event: Pointer?, routine: Pointer?, context: Pointer?, answer: Pointer, into: Pointer, size: Int, at: Pointer?, key: Pointer?): Int
  fun NtWriteFile(handle: Pointer, event: Pointer?, routine: Pointer?, context: Pointer?, answer: Pointer, from: Pointer, size: Int, at: Pointer?, key: Pointer?): Int
  fun NtFsControlFile(
    handle: Pointer, event: Pointer?, routine: Pointer?, context: Pointer?, answer: Pointer, code: Int, input: Pointer?, inputSize: Int, output: Pointer?, outputSize: Int,
  ): Int
}

/** What making a link takes: the core's own way to make one needs a right that developer mode does not give. */
@Suppress("FunctionName")
internal interface LinkApi : StdCallLibrary {
  fun GetFinalPathNameByHandleW(handle: Pointer, path: Pointer, size: Int, flags: Int): Int
  fun CreateSymbolicLinkW(link: WString, target: WString, flags: Int): Byte
}

private const val SHARE_ALL = 0x7
private const val SHARE_NO_DELETE = 0x3
private const val PLAIN_FILE = 0x80
private const val ANY_CASE = 0x40

private const val BASIC = 4
private const val STANDARD = 5
private const val RENAME = 10
private const val NAMES = 12
private const val DISPOSITION = 13
private const val END_OF_FILE = 20
private const val ATTRIBUTE_TAG = 35
private const val FILE_ID = 59
private const val DISPOSITION_EX = 64
private const val RENAME_EX = 65

private const val INVALID_CLASS = 0xC0000003.toInt()
private const val INVALID_PARAMETER = 0xC000000D.toInt()
private const val INVALID_REQUEST = 0xC0000010.toInt()
private const val NOT_SUPPORTED = 0xC00000BB.toInt()

/** The answers that say: this disk or this Windows does not know the call. */
private val NOT_KNOWN = setOf(INVALID_CLASS, INVALID_PARAMETER, INVALID_REQUEST, NOT_SUPPORTED)

private const val NO_MORE_FILES = 0x80000006.toInt()
private const val NO_FILE = 0xC000000F.toInt()
private const val END = 0xC0000011.toInt()

private const val READ_LINK = 0x900A8
private const val LINK_TAG = 0xA000000C.toInt()
private const val JUNCTION_TAG = 0xA0000003.toInt()

private const val NAMES_SIZE = 64 * 1024
private const val LINK_SIZE = 16 * 1024

/** [WindowsDisk] through the system's own calls. */
internal class CoreDisk private constructor(private val core: CoreApi, private val links: LinkApi) : WindowsDisk {
  /** An answer that is an error is below 0, and so are the few warnings j3 asks about by their number. */
  private fun must(status: Int, name: String) {
    if (status < 0) throw windowsProblem(status, name)
  }

  override fun open(from: Long?, name: String, rights: Int, way: Int, options: Int): Long = open(from, name, rights, way, options, SHARE_ALL)

  private fun open(from: Long?, name: String, rights: Int, way: Int, options: Int, share: Int): Long {
    val bytes = name.toByteArray(Charsets.UTF_16LE)
    if (bytes.size > 0xFFFC) throw FileSystemException(name, null, "the name is too long")
    // All in one block: the handle, the answer, UNICODE_STRING, OBJECT_ATTRIBUTES, and the letters.
    Memory(88L + bytes.size + 2).use { block ->
      block.clear()
      val text = block.share(24)
      text.setShort(0, bytes.size.toShort())
      text.setShort(2, bytes.size.toShort())
      text.setPointer(8, block.share(88))
      if (bytes.isNotEmpty()) block.write(88, bytes, 0, bytes.size)
      val what = block.share(40)
      what.setInt(0, 48)
      what.setLong(8, from ?: 0)
      what.setPointer(16, text)
      what.setInt(24, ANY_CASE)
      must(core.NtCreateFile(block, rights, what, block.share(8), null, PLAIN_FILE, share, way, options, null, 0), name)
      return block.getLong(0)
    }
  }

  override fun close(handle: Long) {
    core.NtClose(Pointer(handle))
  }

  override fun facts(handle: Long): WindowsFacts = Memory(64).use { block ->
    val answer = block.share(48)
    fun ask(kind: Int, size: Int) = core.NtQueryInformationFile(Pointer(handle), answer, block, size, kind)
    must(ask(ATTRIBUTE_TAG, 8), "the file")
    val attributes = block.getInt(0)
    val tag = block.getInt(4)
    must(ask(STANDARD, 24), "the file")
    val size = block.getLong(8)
    val links = block.getInt(16)
    must(ask(BASIC, 40), "the file")
    val times = LongArray(4) { block.getLong(it * 8L) }
    // A disk without such a number, or with none for this file, gives no key: what needs one is refused by its caller.
    val key = if (ask(FILE_ID, 24) < 0) null
              else WindowsFileKey(block.getLong(0), block.getLong(8), block.getLong(16)).takeUnless { it.low == 0L && it.high == 0L }
    WindowsFacts(attributes, tag, size, links, key, made = times[0], read = times[1], written = times[2], changed = times[3])
  }

  /** Hands [size] bytes, filled by [fill], to the system as the [kind] of facts to set. */
  private fun set(handle: Long, kind: Int, size: Int, fill: (Memory) -> Unit): Int = Memory(size.toLong()).use { info ->
    info.clear()
    fill(info)
    Memory(16).use { answer -> core.NtSetInformationFile(Pointer(handle), answer, info, size, kind) }
  }

  override fun setTimes(handle: Long, made: Long, read: Long, written: Long) = must(set(handle, BASIC, 40) {
    it.setLong(0, made)
    it.setLong(8, read)
    it.setLong(16, written)
  }, "the file")

  override fun names(handle: Long, again: Boolean): List<String>? = Memory(NAMES_SIZE.toLong()).use { info ->
    Memory(16).use { answer ->
      val status = core.NtQueryDirectoryFile(Pointer(handle), null, null, null, answer, info, NAMES_SIZE, NAMES, 0, null, if (again) 1 else 0)
      if (status == NO_MORE_FILES || status == NO_FILE) return null
      must(status, "the folder")
      namesIn(info.getByteArray(0, answer.getLong(8).toInt().coerceIn(0, NAMES_SIZE)))
    }
  }

  override fun delete(handle: Long) {
    // DELETE, POSIX_SEMANTICS (the name is free at once), IGNORE_READONLY_ATTRIBUTE: as a file is deleted elsewhere.
    val status = set(handle, DISPOSITION_EX, 4) { it.setInt(0, 0x1 or 0x2 or 0x10) }
    must(if (status in NOT_KNOWN) set(handle, DISPOSITION, 1) { it.setByte(0, 1) } else status, "the file")
  }

  override fun rename(handle: Long, to: Long, name: String, replace: Boolean) {
    val bytes = name.toByteArray(Charsets.UTF_16LE)
    fun rename(kind: Int, how: Int) = set(handle, kind, 24 + bytes.size) {
      it.setInt(0, how)
      it.setLong(8, to)
      it.setInt(16, bytes.size)
      it.write(20, bytes, 0, bytes.size)
    }
    // REPLACE_IF_EXISTS, POSIX_SEMANTICS (a file that somebody reads can be replaced), IGNORE_READONLY_ATTRIBUTE.
    val status = if (replace) rename(RENAME_EX, 0x1 or 0x2 or 0x40) else rename(RENAME, 0)
    must(if (replace && status in NOT_KNOWN) rename(RENAME, 1) else status, name)
  }

  /** The block of an answer and a place in the file: what a read and a write take beside their bytes. */
  private fun placed(at: Long, call: (answer: Pointer, place: Pointer) -> Int): Pair<Int, Int> = Memory(24).use { block ->
    block.clear()
    block.setLong(16, at)
    val status = call(block, block.share(16))
    status to block.getLong(8).toInt()
  }

  override fun read(handle: Long, at: Long, into: ByteArray, count: Int): Int = Memory(count.toLong()).use { bytes ->
    val (status, read) = placed(at) { answer, place -> core.NtReadFile(Pointer(handle), null, null, null, answer, bytes, count, place, null) }
    if (status == END) return -1
    must(status, "the file")
    bytes.read(0, into, 0, read)
    if (read == 0) -1 else read
  }

  override fun write(handle: Long, at: Long?, bytes: ByteArray, count: Int): Int = Memory(count.toLong()).use { copy ->
    copy.write(0, bytes, 0, count)
    // The place -1 is the end of the file, in one step with the write.
    val (status, written) = placed(at ?: -1L) { answer, place -> core.NtWriteFile(Pointer(handle), null, null, null, answer, copy, count, place, null) }
    must(status, "the file")
    written
  }

  override fun cut(handle: Long, size: Long) = must(set(handle, END_OF_FILE, 8) { it.setLong(0, size) }, "the file")

  override fun linkText(handle: Long): String = Memory(LINK_SIZE.toLong()).use { data ->
    Memory(16).use { answer ->
      must(core.NtFsControlFile(Pointer(handle), null, null, null, answer, READ_LINK, null, 0, data, LINK_SIZE), "the link")
      linkIn(data.getByteArray(0, answer.getLong(8).toInt().coerceIn(0, LINK_SIZE)))
    }
  }

  /**
   * Windows makes a link by its whole path only. [folder] is opened once more in a way that lets nobody move or delete
   * it, its path is asked from that open folder, and the caller looks for the link in [folder] afterwards.
   */
  override fun makeLink(folder: Long, name: String, target: String) {
    val pinned = open(folder, "", CAN_READ or CAN_READ_FACTS or CAN_WAIT, OPEN_THERE, ONLY_FOLDER or ONE_AT_A_TIME or FOR_BACKUP, SHARE_NO_DELETE)
    try {
      val path = Memory(2L * PATH_MAX).use { text ->
        val length = links.GetFinalPathNameByHandleW(Pointer(pinned), text, PATH_MAX, 0)
        if (length <= 0 || length >= PATH_MAX) throw FileSystemException(name, null, "the path of its folder is not known")
        String(text.getByteArray(0, length * 2), Charsets.UTF_16LE)
      }
      // A link says whether it leads to a folder. One that leads nowhere yet is made as one to a file.
      val toFolder = try {
        java.nio.file.Files.isDirectory(java.nio.file.Path.of(path.removePrefix("\\\\?\\").replaceFirst(Regex("^UNC\\\\"), "\\\\\\\\")).resolve(target))
      }
      catch (_: java.nio.file.InvalidPathException) {
        false
      }
      // ALLOW_UNPRIVILEGED_CREATE: with developer mode no other right is needed.
      if (links.CreateSymbolicLinkW(WString("${path.trimEnd('\\')}\\$name"), WString(target), (if (toFolder) 1 else 0) or 2) == 0.toByte()) {
        throw when (val error = Native.getLastError()) {
          80, 183 -> FileAlreadyExistsException(name)
          1314 -> AccessDeniedException(name, null, "Windows lets a program make links only in developer mode")
          else -> FileSystemException(name, null, "the link could not be made ($error)")
        }
      }
    }
    finally {
      close(pinned)
    }
  }

  companion object {
    private const val PATH_MAX = 32 * 1024

    private val loaded: Result<CoreDisk> by lazy {
      try {
        if (Native.POINTER_SIZE != 8) throw IOException("j3 knows the system's calls for files on 64 bits only")
        Result.success(CoreDisk(Native.load("ntdll", CoreApi::class.java), Native.load("kernel32", LinkApi::class.java)))
      }
      catch (e: LinkageError) {
        Result.failure(e)
      }
      catch (e: IOException) {
        Result.failure(e)
      }
    }

    /** The disk of this Windows. Fails when its calls could not be loaded: nothing is done in a weaker way then. */
    fun get(): CoreDisk = loaded.getOrElse { throw IOException("the system's calls for files in an open folder could not be loaded", it) }
  }
}

private fun intAt(bytes: ByteArray, at: Int): Int = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(at)
private fun shortAt(bytes: ByteArray, at: Int): Int = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(at).toInt() and 0xFFFF

/** The names in [bytes], a list of FILE_NAMES_INFORMATION: the way to the next, a number, the length, the letters. */
internal fun namesIn(bytes: ByteArray): List<String> {
  val names = ArrayList<String>()
  var at = 0
  while (at + 12 <= bytes.size) {
    val length = intAt(bytes, at + 8)
    if (length < 0 || length > bytes.size - at - 12) throw IOException("Windows listed the folder in a form j3 does not know")
    names += String(bytes, at + 12, length, Charsets.UTF_16LE)
    val next = intAt(bytes, at)
    if (next == 0) break
    if (next < 12) throw IOException("Windows listed the folder in a form j3 does not know")
    at += next
  }
  return names
}

/** The place that the link in [bytes] names, a REPARSE_DATA_BUFFER: as it was given when there is that text, else as the system goes there. */
internal fun linkIn(bytes: ByteArray): String {
  val tag = if (bytes.size < 16) 0 else intAt(bytes, 0)
  // Before the letters a link has four lengths and its flags, a junction the four lengths only.
  val letters = when (tag) {
    LINK_TAG -> 20
    JUNCTION_TAG -> 16
    else -> throw IOException("it is no link that j3 can read")
  }
  fun text(at: Int): String {
    val from = letters + shortAt(bytes, at)
    val length = shortAt(bytes, at + 2)
    if (from + length > bytes.size) throw IOException("the link is in a form j3 does not know")
    return String(bytes, from, length, Charsets.UTF_16LE)
  }
  return text(12).ifEmpty { text(8).removePrefix("\\??\\") }
}
