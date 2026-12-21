package j3.sessions

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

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
class OutputFollow(private val outputPath: String, private val taskId: String, private val sessionId: String?, private val keep: Int = 6) {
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
        take(carry + read)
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

  /** Takes the whole lines of [bytes]; the part after the last line break is carried to the next step. */
  private fun take(bytes: ByteArray) {
    var start = 0
    for (i in bytes.indices) {
      if (bytes[i] != '\n'.code.toByte()) continue
      add(String(bytes, start, i - start, Charsets.UTF_8))
      start = i + 1
    }
    carry = bytes.copyOfRange(start, bytes.size)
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
