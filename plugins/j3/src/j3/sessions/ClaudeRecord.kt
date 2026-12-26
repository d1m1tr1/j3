package j3.sessions

import j3.threads.BackgroundState
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView

/**
 * Where Claude keeps a background task: the name of the project folder, the agent session and the task. The three
 * come from the output path of the task, which is text of the agent.
 */
data class TaskPlace(val project: String, val sessionId: String, val taskId: String)

private const val NAME_MAX = 255

/** Whether [name] is one name of a file or a folder: not empty, not `.` or `..`, with no separator and no control character. */
fun singleName(name: String): Boolean =
  name.isNotEmpty() && name.length <= NAME_MAX && name != "." && name != ".." && name.none { it == '/' || it == '\\' || it < ' ' }

/**
 * The place that [outputPath] names. The path must be absolute and normal; on [windows] it has a drive or a share. Its
 * last four names must be `<project>/<session>/tasks/<taskId>.output`, and the session must be [sessionId]. Null in all
 * other cases.
 */
fun taskPlace(outputPath: String, taskId: String, sessionId: String?, windows: Boolean = j3.agents.ON_WINDOWS): TaskPlace? {
  if (sessionId == null || !j3.isWholePath(outputPath, windows)) return null
  val form = j3.pathForm(outputPath, windows)
  // On Windows the drive is not a name of the path, and a share starts with two slashes.
  val names = if (!windows) form.substring(1).split('/') else if (form.startsWith("//")) form.substring(2).split('/') else form.split('/').drop(1)
  // A `:` in a name leads to a stream of a file.
  if (windows && names.any { ':' in it }) return null
  // An empty name, `.` and `..` are not plain names: a path that has one is not normal.
  if (names.size < 4 || !names.all(::singleName) || !singleName(taskId)) return null
  val (project, session, folder, file) = names.takeLast(4)
  if (session != sessionId || folder != "tasks" || file != "$taskId.output") return null
  return TaskPlace(project, session, taskId)
}

/**
 * Whether the task file [path] is named with no link: none of its folders below the top level is a link (`/tmp` and
 * `/var` of macOS are links at the top level), the file is no link, and it has one name only (no hard link of
 * another task's file). A file whose names cannot be read is not. Reads the file system: not for the UI thread.
 */
fun taskFileUnlinked(path: Path): Boolean = try {
  val absolute = path.toAbsolutePath()
  var at: Path? = absolute
  var ok = true
  while (at != null && at.nameCount > 1) {
    if (j3.disk.isLink(at)) { ok = false; break }
    at = at.parent
  }
  ok && j3.disk.linksOf(absolute, LinkOption.NOFOLLOW_LINKS) == 1
}
catch (_: java.io.IOException) {
  false
}
catch (_: UnsupportedOperationException) {
  false
}
catch (_: IllegalArgumentException) {
  false
}
catch (_: SecurityException) {
  false
}

/** The folder of Claude's own files: `CLAUDE_CONFIG_DIR` of [env] when it is an absolute path, else `.claude` in [home]. */
fun claudeConfigDir(env: Map<String, String>, home: Path): Path {
  val given = env["CLAUDE_CONFIG_DIR"]?.takeIf { it.isNotEmpty() }?.let {
    try { Path.of(it) } catch (_: InvalidPathException) { null }
  }
  return if (given != null && given.isAbsolute) given else home.resolve(".claude")
}

/**
 * Claude's record of the session of [place] under [config]: `projects/<project>/<sessionId>.jsonl`. Null unless it
 * is a regular file whose real path is two names under the real `projects` folder. Null when that cannot be read.
 * The answer is the real path. The `projects` folder is the user's own: what it is at the moment of the read counts. Reads the file system: not for the UI thread. Call it again before each read, and open the
 * file with [openRecord].
 */
fun recordFile(config: Path, place: TaskPlace): Path? {
  if (!singleName(place.project) || !singleName(place.sessionId)) return null
  return try {
    val projects = config.resolve("projects")
    val file = projects.resolve(place.project).resolve("${place.sessionId}.jsonl")
    val real = file.toRealPath()
    // Two names under the real folder, so [openRecord] opens that folder first and follows no link from there.
    if (Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS) && real.parent?.parent == projects.toRealPath()) real else null
  }
  catch (_: IOException) {
    null
  }
  catch (_: SecurityException) {
    null
  }
  catch (_: InvalidPathException) {
    null
  }
}

/** The most names of Claude's `projects` folder that one search for a record looks at. */
const val RECORD_PROJECTS_MAX = 2_000

/**
 * The name of the first folder of `<config>/projects` that has a regular file `<sessionId>.jsonl`. It is for a
 * session that has no background task: the output path of a task names that folder. [sessionId] must be one name
 * ([singleName]). A folder that is a link is not entered, and a file that is a link does not count. The search
 * looks at no more than [max] names of `projects`. Null when it found no such file, and when a read failed.
 * The name is not a proof: give it to [recordFile] before each read. Reads the file system: not for the UI thread.
 */
fun recordProject(config: Path, sessionId: String, max: Int = RECORD_PROJECTS_MAX): String? {
  if (!singleName(sessionId)) return null
  return try {
    val projects = config.resolve("projects")
    var seen = 0
    Files.newDirectoryStream(projects).use { names ->
      for (folder in names) {
        if (seen++ >= max) return null
        val name = folder.fileName?.toString() ?: continue
        if (!singleName(name) || !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) || j3.agents.ON_WINDOWS && j3.disk.isLink(folder)) continue
        if (Files.isRegularFile(folder.resolve("$sessionId.jsonl"), LinkOption.NOFOLLOW_LINKS)) return name
      }
    }
    null
  }
  catch (_: IOException) {
    null
  }
  catch (_: java.nio.file.DirectoryIteratorException) {
    null
  }
  catch (_: SecurityException) {
    null
  }
  catch (_: InvalidPathException) {
    null
  }
}

/** How the background task [taskId] ended, as Claude's record says it. [exit] is null when the record gives no exit code. */
data class TaskEnd(val taskId: String, val state: BackgroundState, val exit: Int?)

private val EXIT_CODE = Regex("\\(exit code (-?\\d{1,10})\\)")
private const val NOTIFICATION = "task-notification"

/**
 * The text between the first `<name>` of [text] and the first `</name>` after it. Null when one of the two is not
 * there. One pass over the text: the cost does not grow with the number of open tags.
 */
private fun tagText(text: String, name: String): String? {
  val open = "<$name>"
  val start = text.indexOf(open)
  if (start < 0) return null
  val end = text.indexOf("</$name>", start + open.length)
  return if (end < 0) null else text.substring(start + open.length, end)
}

/** The text of the field [name] of a JSON object. Null when the field is not there or is not a text. */
private fun text(line: JsonObject, name: String): String? = (line[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * The end of a task that [line] of Claude's record tells, when the task is one of [running]. The line counts when it
 * is a JSON object with the type `queue-operation` and the operation `enqueue`, and its content has a task
 * notification. Only the first notification of the content is read. Null for each other line. The status `completed` and each unknown word give
 * [BackgroundState.FINISHED].
 */
fun taskEnd(line: String, running: Set<String>): TaskEnd? = if (running.isEmpty()) null else taskEnd(line) { it in running }

/** As [taskEnd], for the tasks that [counts] takes: the follower also keeps an end of a task that it does not follow yet. */
fun taskEnd(line: String, counts: (String) -> Boolean): TaskEnd? {
  // Most lines of the record are not notifications: they are not parsed. A line can write `<` as a JSON escape.
  if (NOTIFICATION !in line) return null
  val json = try { Json.parseToJsonElement(line) as? JsonObject } catch (_: SerializationException) { null } ?: return null
  if (text(json, "type") != "queue-operation" || text(json, "operation") != "enqueue") return null
  // Only the first notification is read, and only what is inside it: one task never gets the end of another.
  val notification = text(json, "content")?.let { tagText(it, NOTIFICATION) } ?: return null
  val taskId = tagText(notification, "task-id")?.trim()?.takeIf { singleName(it) && counts(it) } ?: return null
  val state = when (tagText(notification, "status")?.trim()) {
    "failed" -> BackgroundState.FAILED
    "killed", "stopped" -> BackgroundState.STOPPED
    else -> BackgroundState.FINISHED
  }
  val exit = tagText(notification, "summary")?.let { EXIT_CODE.find(it) }?.groupValues?.get(1)?.toIntOrNull()
  return TaskEnd(taskId, state, exit)
}

private const val TURN_END = "stop_hook_summary"

/**
 * The time at which a turn of the agent ended, in epoch milliseconds, when [line] of Claude's record tells one.
 * The line counts when it is a JSON object with the type `system` and the subtype `stop_hook_summary`.
 * Its `timestamp` must be a text that [java.time.Instant.parse] reads. Null for each other line.
 * Only these three fields are read.
 */
fun turnEndAt(line: String): Long? {
  // Most lines of the record are no summary: they are not parsed.
  if (TURN_END !in line) return null
  val json = try { Json.parseToJsonElement(line) as? JsonObject } catch (_: SerializationException) { null } ?: return null
  if (text(json, "type") != "system" || text(json, "subtype") != TURN_END) return null
  val time = text(json, "timestamp") ?: return null
  return try { java.time.Instant.parse(time).toEpochMilli() } catch (_: java.time.format.DateTimeParseException) { null } catch (_: ArithmeticException) { null }
}

/**
 * Opens the record [file] that [recordFile] gave, for a read. The folder two names above the file is opened first.
 * The folder of the file and the file are then opened from it, and no link is followed in the two names. A name that
 * became a link after the check of [recordFile] thus gives an [IOException], not a file of another folder. A name
 * that is not a regular file gives one also. Not for the UI thread.
 *
 * Where the runtime cannot open a name from an open folder, the path is checked before the open and again after it.
 * A link that is put in and taken out between the two checks is not seen there.
 */
@Throws(IOException::class)
fun openRecord(file: Path): SeekableByteChannel {
  val folder = file.parent
  val top = folder?.parent ?: throw NoSuchFileException(file.toString())
  val read = setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
  try {
    j3.disk.openFolder(top).use { opened ->
      // The file system of the running app cannot open a name from an open folder. The path is checked before and after the open.
      if (opened !is SecureDirectoryStream<Path>) return openChecked(file, read)
      // The names above the two that are opened from the folder: none of them is a link.
      if (top.toRealPath() != top) throw NoSuchFileException(file.toString())
      opened.newDirectoryStream(folder.fileName, LinkOption.NOFOLLOW_LINKS).use { inner ->
        val attributes = inner.getFileAttributeView(file.fileName, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
        if (!attributes.isRegularFile) throw NoSuchFileException(file.toString())
        return inner.newByteChannel(file.fileName, read)
      }
    }
  }
  catch (e: SecurityException) {
    throw IOException(e)
  }
}

/** The most bytes that one read of Claude's record takes. A line longer than this is skipped. */
const val RECORD_READ_MAX = 1024 * 1024

/** How far before the noted size the first read of the record starts. A short command can end before j3 notes the size. */
const val RECORD_LOOK_BACK = 64 * 1024

private val NO_BYTES = ByteArray(0)

/**
 * Reads what is added to Claude's record of one session, in pieces of at most [readMax] bytes. It starts [lookBack]
 * bytes before [sizeAtStart], and not before 0. A start that is not 0 can be inside a line: the bytes up to the first
 * line break are dropped. It keeps at most [readMax] bytes of a line that has no end yet. Not thread-safe.
 */
class RecordReader(
  sizeAtStart: Long, private val readMax: Int = RECORD_READ_MAX, lookBack: Int = RECORD_LOOK_BACK,
  /** Opens the record for a read. */
  private val open: (Path) -> SeekableByteChannel = ::openRecord,
) {
  /**
   * Where the next read starts, in bytes from the start of the file. A start that is not 0 is one byte earlier: when
   * that byte is a line break, the start is not inside a line and no line is dropped.
   */
  var place: Long = maxOf(0L, sizeAtStart - lookBack - 1)
    private set

  /** The start of a line whose line break was not read yet. */
  private var rest: ByteArray = NO_BYTES

  /** The bytes up to the next line break are dropped: they belong to a line that is not read. */
  private var skipping: Boolean = place != 0L

  /**
   * The whole lines that were added to [file] since the last call, without empty lines. One call reads at most
   * [readMax] bytes. A line longer than [readMax] bytes is dropped, and the line after it is given. A file that is
   * shorter than the place moves the place to its end, and a part line at that end is not given. An [IOException]
   * changes nothing: the next call reads from the same place. Not for the UI thread.
   */
  @Throws(IOException::class)
  fun read(file: Path): List<String> {
    val read = open(file).use { channel -> piece(channel) }
    // Only now: a read or a close that failed leaves the reader as it was.
    place = read.place
    rest = read.rest
    skipping = read.skipping
    return read.lines
  }

  /** What one read gave, and the state of the reader after it. */
  private class Piece(val lines: List<String>, val place: Long, val rest: ByteArray, val skipping: Boolean)

  private fun piece(channel: SeekableByteChannel): Piece {
    val size = channel.size()
    var at = place
    var carry = rest
    var skip = skipping
    if (size < at) {
      // The file was cut. What was kept of its old text is of no use. The new end can be inside a line: the read
      // starts one byte before it, and drops the bytes up to the first line break.
      at = maxOf(0L, size - 1)
      carry = NO_BYTES
      skip = size > 0
    }
    val buffer = ByteBuffer.allocate(minOf(readMax.toLong(), size - at).toInt())
    channel.position(at)
    while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
      // Reads until the buffer is full or the file ends.
    }
    val bytes = buffer.array()
    val count = buffer.position()
    val lines = ArrayList<String>()
    var lineStart = 0
    for (index in 0 until count) {
      if (bytes[index] != LINE_BREAK) continue
      val length = carry.size + index - lineStart
      if (skip) skip = false
      else if (length in 1..readMax) {
        val line = String(carry + bytes.copyOfRange(lineStart, index), Charsets.UTF_8).removeSuffix("\r")
        if (line.isNotEmpty()) lines += line
      }
      carry = NO_BYTES
      lineStart = index + 1
    }
    var kept = if (skip) NO_BYTES else carry + bytes.copyOfRange(lineStart, count)
    if (kept.size > readMax) {
      kept = NO_BYTES
      skip = true
    }
    return Piece(lines, at + count, kept, skip)
  }
}

private const val LINE_BREAK = '\n'.code.toByte()

/** Whether [file] is a regular file now and no name of its path is a link. */
private fun linkFree(file: Path): Boolean = Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && file.toRealPath() == file

/** Opens [file] by its path, with no link followed in its last name. The path must be free of links before the open and after it. */
private fun openChecked(file: Path, options: Set<java.nio.file.OpenOption>): SeekableByteChannel {
  if (!linkFree(file)) throw NoSuchFileException(file.toString())
  val channel = Files.newByteChannel(file, options)
  try {
    if (!linkFree(file)) throw NoSuchFileException(file.toString())
    return channel
  }
  catch (e: Throwable) {
    channel.close()
    throw e
  }
}
