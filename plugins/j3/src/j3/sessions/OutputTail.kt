package j3.sessions

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** What one read of the end of an output file gave. */
sealed interface TailRead {
  /** The end of the output: whole lines, cleaned by [cleanOutput], with no line break at the end. */
  data class Text(val text: String) : TailRead

  /** The file is there and has no text yet. */
  data object Empty : TailRead

  /** The file is not there, is not a file that j3 reads, or the read failed. j3 does not know what the output is. */
  data object Unreadable : TailRead
}

/** The most bytes that one read of an output file takes, from its end. */
const val TAIL_MAX_BYTES = 64 * 1024

/** The most lines of an output file that are shown. */
const val TAIL_MAX_LINES = 200

private const val TASKS = "tasks"
private const val LINE_BREAK = '\n'.code.toByte()

/**
 * The end of the output file of the background task [taskId] of the agent session [sessionId]. [outputPath] is text
 * of the agent, so each rule is checked at each read:
 *
 * - The path has the shape that [taskPlace] asks for.
 * - The name of the file is no link, and is a regular file.
 * - The real folder of the file is named `tasks`, and the real path has the shape of [taskPlace] too, with the same
 *   session. A link above that folder is permitted. The file has one name only.
 * - The file is opened from that real folder, and no link is followed ([openRecord]).
 *
 * The read takes the last [TAIL_MAX_BYTES] bytes. A part line at the start of them is dropped. The last
 * [TAIL_MAX_LINES] lines are given. A failed rule and a failed read give [TailRead.Unreadable]. The text is for the
 * screen only: the caller does not log it and does not keep it. Reads the file system: not for the UI thread.
 */
fun readTail(outputPath: String, taskId: String, sessionId: String?): TailRead {
  if (taskPlace(outputPath, taskId, sessionId) == null) return TailRead.Unreadable
  return try {
    val named = Path.of(outputPath)
    if (!Files.readAttributes(named, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isRegularFile) return TailRead.Unreadable
    val folder = named.parent?.toRealPath() ?: return TailRead.Unreadable
    if (folder.fileName?.toString() != TASKS) return TailRead.Unreadable
    // The real folder too is the task's: a link to another session's tasks folder gives nothing.
    if (taskPlace(folder.resolve(named.fileName).toString(), taskId, sessionId) == null) return TailRead.Unreadable
    // One name only: a second name of another session's file gives nothing.
    if ((Files.getAttribute(named, "unix:nlink", LinkOption.NOFOLLOW_LINKS) as? Int) != 1) return TailRead.Unreadable
    val bytes = openRecord(folder.resolve(named.fileName)).use { channel ->
      val size = channel.size()
      val start = maxOf(0L, size - TAIL_MAX_BYTES)
      // One byte earlier, when there is one: a line break there says that the first line of the read is whole.
      val from = maxOf(0L, start - 1)
      val buffer = ByteBuffer.allocate((size - from).toInt())
      channel.position(from)
      while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
        // Reads until the buffer is full or the file ends.
      }
      val read = buffer.array().copyOf(buffer.position())
      when {
        start == 0L -> read
        read.isNotEmpty() && read[0] == LINE_BREAK -> read.copyOfRange(1, read.size)
        else -> wholeLines(read.copyOfRange(minOf(1, read.size), read.size))
      }
    }
    val lines = cleanOutput(String(bytes, Charsets.UTF_8)).split('\n').dropLastWhile { it.isEmpty() }
    if (lines.all { it.isEmpty() }) TailRead.Empty else TailRead.Text(lines.takeLast(TAIL_MAX_LINES).joinToString("\n"))
  }
  catch (_: IOException) {
    TailRead.Unreadable
  }
  catch (_: SecurityException) {
    TailRead.Unreadable
  }
  catch (_: InvalidPathException) {
    TailRead.Unreadable
  }
  catch (_: UnsupportedOperationException) {
    TailRead.Unreadable
  }
  catch (_: IllegalArgumentException) {
    TailRead.Unreadable
  }
}

/**
 * [bytes] without the part line at their start. Bytes with no line break are one long line: they are kept, without
 * the part of a character at their start.
 */
internal fun wholeLines(bytes: ByteArray): ByteArray {
  val firstBreak = bytes.indexOf(LINE_BREAK)
  if (firstBreak >= 0) return bytes.copyOfRange(firstBreak + 1, bytes.size)
  // The bytes 10xxxxxx continue a character of UTF-8 that started before the read.
  var start = 0
  while (start < bytes.size && bytes[start].toInt() and 0xC0 == 0x80) start++
  return bytes.copyOfRange(start, bytes.size)
}

/** A colour or cursor sequence of a terminal: ESC, `[`, parameters, and one final character. */
private val TERMINAL_SEQUENCE = Regex("\u001B\\[[0-?]*[ -/]*[@-~]")

/**
 * [text] for the screen: without the colour and cursor sequences of a terminal, and without each character below
 * U+0020 but the line break and the tab. A line that ends with a carriage return and a line break thus ends with the
 * line break alone.
 */
fun cleanOutput(text: String): String =
  TERMINAL_SEQUENCE.replace(text, "").filter { it >= ' ' || it == '\n' || it == '\t' }
