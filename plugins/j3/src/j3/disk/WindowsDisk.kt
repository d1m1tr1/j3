package j3.disk

import j3.update.WindowsFileKey
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.time.Instant

// The rights, ways and options of an open, as the system numbers them.
internal const val CAN_READ = 0x1
internal const val CAN_WRITE = 0x2
internal const val CAN_READ_FACTS = 0x80
internal const val CAN_WRITE_FACTS = 0x100
internal const val CAN_DELETE = 0x10000
internal const val CAN_WAIT = 0x100000

internal const val OPEN_THERE = 1
internal const val MAKE_NEW = 2
internal const val OPEN_OR_MAKE = 3

internal const val ONLY_FOLDER = 0x1
internal const val WRITE_THROUGH = 0x2
internal const val ONE_AT_A_TIME = 0x20
internal const val NOT_A_FOLDER = 0x40
internal const val FOR_BACKUP = 0x4000
internal const val THE_LINK_ITSELF = 0x200000

private const val A_FOLDER = 0x10
private const val A_DEVICE = 0x40
private const val A_REPARSE_POINT = 0x400

/** The bit of a reparse tag that says: this entry stands for another place. Links and junctions have it, files of a cloud drive do not. */
private const val STANDS_FOR_ANOTHER = 0x20000000

/** Between 1601, where Windows starts to count, and 1970, in seconds. */
private const val EPOCH_SECONDS = 11_644_473_600L
private const val TICKS = 10_000_000L

/** A time of Windows, in steps of 100 ns since 1601. */
internal fun windowsTime(ticks: Long): FileTime =
  FileTime.from(Instant.ofEpochSecond(Math.floorDiv(ticks, TICKS) - EPOCH_SECONDS, Math.floorMod(ticks, TICKS) * 100))

/** [time] as Windows writes it. */
internal fun windowsTicks(time: FileTime): Long = time.toInstant().let { (it.epochSecond + EPOCH_SECONDS) * TICKS + it.nano / 100 }

/** What Windows says of one open file or folder. [key] is null on a disk that gives its files no number. */
internal data class WindowsFacts(
  val attributes: Int, val tag: Int, val size: Long, val links: Int, val key: WindowsFileKey?,
  val made: Long, val read: Long, val written: Long, val changed: Long,
) : BasicFileAttributes {
  /** Whether the entry stands for another place: a link or a junction. */
  val isLink: Boolean get() = attributes and A_REPARSE_POINT != 0 && tag and STANDS_FOR_ANOTHER != 0

  /** Whether the system has to be asked once more to come to the content: a file of a cloud drive, a file kept packed. */
  val isKeptElsewhere: Boolean get() = attributes and A_REPARSE_POINT != 0 && !isLink

  override fun isSymbolicLink(): Boolean = isLink
  override fun isDirectory(): Boolean = !isLink && attributes and A_FOLDER != 0
  override fun isOther(): Boolean = !isLink && !isDirectory && attributes and A_DEVICE != 0
  override fun isRegularFile(): Boolean = !isLink && !isDirectory && !isOther
  override fun size(): Long = size
  override fun fileKey(): Any? = key
  override fun creationTime(): FileTime = windowsTime(made)
  override fun lastAccessTime(): FileTime = windowsTime(read)
  override fun lastModifiedTime(): FileTime = windowsTime(written)
}

/**
 * The calls of Windows that work on an open file or folder. A name is always the name of one entry in the open folder
 * `from`; only [open] without one takes a whole path. Each call fails with an [IOException] of [windowsProblem].
 */
internal interface WindowsDisk {
  /** Opens [name] in [from], or the whole path [name] ([coreName]). The empty name opens [from] once more. */
  fun open(from: Long?, name: String, rights: Int, way: Int, options: Int): Long
  fun close(handle: Long)
  fun facts(handle: Long): WindowsFacts

  /** Sets the times of an open file; 0 leaves one as it is. */
  fun setTimes(handle: Long, made: Long, read: Long, written: Long)

  /** The next names in an open folder, `.` and `..` with them; null after the last. [again] starts from the first. */
  fun names(handle: Long, again: Boolean): List<String>?

  /** Deletes what is open. Its name is free at once, also while another program has it open. */
  fun delete(handle: Long)

  /** Gives what is open the [name] in the open folder [to], in one step. Without [replace] a taken name is refused. */
  fun rename(handle: Long, to: Long, name: String, replace: Boolean)

  /** Reads into [into] from the place [at]; -1 at the end of the file. */
  fun read(handle: Long, at: Long, into: ByteArray, count: Int): Int

  /** Writes at the place [at], or at the end of the file when that is null. */
  fun write(handle: Long, at: Long?, bytes: ByteArray, count: Int): Int
  fun cut(handle: Long, size: Long)

  /** The place that an open link names. */
  fun linkText(handle: Long): String

  /** Makes the link [name] in the open folder [folder]. */
  fun makeLink(folder: Long, name: String, target: String)
}

private const val NO_SUCH_FILE = 0xC000000F.toInt()
private const val NAME_NOT_FOUND = 0xC0000034.toInt()
private const val PATH_NOT_FOUND = 0xC000003A.toInt()
private const val NAME_TAKEN = 0xC0000035.toInt()
private const val ACCESS_DENIED = 0xC0000022.toInt()
private const val CANNOT_DELETE = 0xC0000121.toInt()
private const val DELETE_PENDING = 0xC0000056.toInt()
private const val NO_PRIVILEGE = 0xC0000061.toInt()
private const val IN_USE = 0xC0000043.toInt()
private const val NOT_A_DIRECTORY = 0xC0000103.toInt()
private const val IS_A_DIRECTORY = 0xC00000BA.toInt()
private const val NOT_EMPTY = 0xC0000101.toInt()
private const val OTHER_DISK = 0xC00000D4.toInt()

/** The answer [status] of a call about [name], as the exception that the JDK has for the same thing. */
internal fun windowsProblem(status: Int, name: String): IOException = problemOf(status, name.removePrefix("\\??\\"))

private fun problemOf(status: Int, name: String): IOException = when (status) {
  // A name that waits for its last reader to close it is gone for everybody else.
  NO_SUCH_FILE, NAME_NOT_FOUND, PATH_NOT_FOUND, DELETE_PENDING -> NoSuchFileException(name)
  NAME_TAKEN -> FileAlreadyExistsException(name)
  ACCESS_DENIED, CANNOT_DELETE, NO_PRIVILEGE -> AccessDeniedException(name)
  NOT_A_DIRECTORY -> NotDirectoryException(name)
  NOT_EMPTY -> DirectoryNotEmptyException(name)
  OTHER_DISK -> AtomicMoveNotSupportedException(name, null, "it is on another disk")
  IS_A_DIRECTORY -> FileSystemException(name, null, "it is a folder")
  IN_USE -> FileSystemException(name, null, "another program uses it")
  else -> FileSystemException(name, null, "Windows answered 0x%08X".format(status))
}

/** An open file or folder with what was seen of it when it was opened. */
internal class Opened(val handle: Long, val facts: WindowsFacts)

/** The reason of the refusal of a link or junction where a file or folder was asked for. */
internal const val IT_IS_A_LINK = "it is a link"

/** What an open has to find; anything else is closed again and refused. */
internal enum class Wanted { ANYTHING, FOLDER, FILE }

/**
 * Opens [name] in the open folder [from], or the whole path [name] without one. A link is opened as the link it is and
 * never followed, so [Wanted.FOLDER] and [Wanted.FILE] refuse it. [content] says that the file will be read or written:
 * one that is kept elsewhere is then opened in the way that brings its content, and must still be the same file.
 */
internal fun WindowsDisk.openEntry(
  from: Long?, name: String, rights: Int, wanted: Wanted, content: Boolean = false, way: Int = OPEN_THERE, options: Int = 0,
): Opened {
  val allRights = rights or CAN_READ_FACTS or CAN_WAIT
  val allOptions = options or ONE_AT_A_TIME or FOR_BACKUP
  val seen = checked(open(from, name, allRights, way, allOptions or THE_LINK_ITSELF)) { refused(it, name, wanted) }
  if (!content || !seen.facts.isKeptElsewhere) return seen
  close(seen.handle)
  val key = seen.facts.key ?: throw FileSystemException(name, null, "it cannot be told from another file")
  return checked(open(from, name, allRights, OPEN_THERE, allOptions)) { facts ->
    refused(facts, name, wanted) ?: if (facts.key != key) FileSystemException(name, null, "it is not the file it was") else null
  }
}

/** [handle] with its facts, closed again when they cannot be read or [problem] has something against them. */
private fun WindowsDisk.checked(handle: Long, problem: (WindowsFacts) -> IOException?): Opened {
  var kept = false
  try {
    val facts = facts(handle)
    problem(facts)?.let { throw it }
    kept = true
    return Opened(handle, facts)
  }
  finally {
    if (!kept) close(handle)
  }
}

private fun refused(facts: WindowsFacts, given: String, wanted: Wanted): IOException? {
  val name = given.removePrefix("\\??\\")
  return when {
    wanted == Wanted.ANYTHING -> null
    facts.isLink -> FileSystemException(name, null, IT_IS_A_LINK)
    wanted == Wanted.FOLDER && !facts.isDirectory -> NotDirectoryException(name)
    wanted == Wanted.FILE && !facts.isRegularFile -> FileSystemException(name, null, "it is not a file")
    else -> null
  }
}

/** Runs [act] with [name] open as [openEntry] opens it, and closes it in every way out. */
internal inline fun <T> WindowsDisk.withEntry(from: Long?, name: String, rights: Int, wanted: Wanted, act: (Opened) -> T): T {
  val opened = openEntry(from, name, rights, wanted)
  try {
    return act(opened)
  }
  finally {
    close(opened.handle)
  }
}
