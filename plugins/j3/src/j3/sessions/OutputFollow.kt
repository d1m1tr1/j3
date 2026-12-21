package j3.sessions

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** The most bytes of one line that are kept: the rest of a longer line is not read into memory nor cleaned. */
const val PART_LINE_MAX = 16 * 1024

/** What one step of an [OutputFollow] found. */
enum class FollowRead { Read, Unreadable, Restarted }

/**
 * Follows the output file of a background command (#79 Call 11): a byte offset, a carry of a part line (and of a part
 * character of UTF-8), the number of whole lines so far, and the last [keep] lines. Each [step] reads at most
 * [TAIL_MAX_BYTES] from the offset, so a large file is read in bounded steps. The checks of [readTail] hold at each
 * step: the path has the shape of the task's file under Claude's tasks folder, the name is no link, and the file is
 * opened from its real folder with no link followed. A file that shrank or was replaced (another identity) starts again
 * from its start and says [FollowRead.Restarted]. The text is cleaned for the screen ([cleanOutput]); it is not logged.
 * Reads the file system: not for the UI thread. Not thread-safe: one reader per open fold or tab.
 */
class OutputFollow(
  private val outputPath: String, private val taskId: String, private val sessionId: String?, private val keep: Int = 6,
  /** The most bytes of one line that are kept; the rest of a longer line is not read into memory. */
  private val lineMax: Int = PART_LINE_MAX,
) {
  /** The whole lines read so far. */
  var lines: Long = 0
    private set

  /** The last [keep] whole lines, the last at the end. */
  val tail = ArrayDeque<String>()

  /** Every whole line read, when the reader keeps all ([keep] < 0): for Show all. */
  val all = StringBuilder()

  private var offset = 0L
  private var carry = ByteArray(0)
  private var fileKey: Any? = null

  /** Whether the last step reached the end of the file. */
  var atEnd: Boolean = false
    private set

  /** One bounded read from where the last one ended. */
  fun step(maxBytes: Int = TAIL_MAX_BYTES): FollowRead {
    if (taskPlace(outputPath, taskId, sessionId) == null) return FollowRead.Unreadable
    return try {
      val named = Path.of(outputPath)
      val attributes = Files.readAttributes(named, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      if (!attributes.isRegularFile) return FollowRead.Unreadable
      val folder = named.parent?.toRealPath() ?: return FollowRead.Unreadable
      if (folder.fileName?.toString() != "tasks") return FollowRead.Unreadable
      // No link in its folders and no second name: a substituted folder or file gives nothing.
      if (!taskFileUnlinked(named)) return FollowRead.Unreadable
      // The real folder too is the task's: a link to another session's tasks folder gives nothing.
      if (taskPlace(folder.resolve(named.fileName).toString(), taskId, sessionId) == null) return FollowRead.Unreadable
      var restarted = false
      val key = attributes.fileKey()
      openRecord(folder.resolve(named.fileName)).use { channel ->
        val size = channel.size()
        if ((fileKey != null && key != null && key != fileKey) || size < offset) {
          offset = 0; carry = ByteArray(0); lines = 0; tail.clear(); all.setLength(0); restarted = true
        }
        fileKey = key
        val take = minOf(maxBytes.toLong(), size - offset).toInt()
        val buffer = ByteBuffer.allocate(take)
        channel.position(offset)
        while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
          // Reads until the buffer is full or the file ends.
        }
        val read = buffer.array().copyOf(buffer.position())
        offset += read.size
        atEnd = offset >= size
        take(read)
      }
      if (restarted) FollowRead.Restarted else FollowRead.Read
    }
    catch (_: IOException) {
      FollowRead.Unreadable
    }
    catch (_: SecurityException) {
      FollowRead.Unreadable
    }
    catch (_: InvalidPathException) {
      FollowRead.Unreadable
    }
  }

  /**
   * Takes the whole lines of [read], after the [carry]; the part after the last line break is carried to the next
   * step. A line keeps at most [lineMax] bytes, cut where a character of UTF-8 starts: the carry never grows past
   * it, so a line with no end costs no more at each step.
   */
  private fun take(read: ByteArray) {
    var start = 0
    for (i in read.indices) {
      if (read[i] != '\n'.code.toByte()) continue
      // A reader that keeps all keeps the whole line: its carry is never more than [lineMax], and one read more.
      val line = if (keep < 0) carry + read.copyOfRange(start, i) else kept(carry, read, start, i)
      add(String(line, Charsets.UTF_8))
      carry = ByteArray(0)
      start = i + 1
    }
    if (keep >= 0) {
      carry = kept(carry, read, start, read.size)
      return
    }
    // Show all loses nothing of a long line: past [lineMax] its start goes to [all] now, with no line break.
    carry += read.copyOfRange(start, read.size)
    while (carry.size > lineMax) {
      var cut = lineMax
      while (cut > 0 && (carry[cut].toInt() and 0xC0) == 0x80) cut--
      if (cut == 0) cut = lineMax
      all.append(cleanOutput(String(carry, 0, cut, Charsets.UTF_8)))
      carry = carry.copyOfRange(cut, carry.size)
    }
  }

  /** [carry] and [from] to [to] of [read], cut at [lineMax] bytes before a character's start. */
  private fun kept(carry: ByteArray, read: ByteArray, from: Int, to: Int): ByteArray {
    val room = lineMax - carry.size
    if (room <= 0) return carry
    var end = from + minOf(room, to - from)
    // A cut inside a character of UTF-8 goes back to its start; a cut at the end of what was read is no cut.
    if (end < to || carry.size + (to - from) > lineMax) while (end > from && (read[end].toInt() and 0xC0) == 0x80) end--
    return carry + read.copyOfRange(from, end)
  }

  private fun add(line: String) {
    val clean = cleanOutput(line)
    lines++
    if (keep < 0) all.append(clean).append('\n')
    else {
      tail.addLast(clean)
      while (tail.size > keep) tail.removeFirst()
    }
  }

  /** The part line that has no line break yet, cleaned: the output of a command shows it as its last line. */
  fun partLine(): String = cleanOutput(String(carry, Charsets.UTF_8))
}
