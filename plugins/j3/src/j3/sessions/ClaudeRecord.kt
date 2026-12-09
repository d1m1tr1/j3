package j3.sessions

import j3.threads.BackgroundState
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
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
 * The place that [outputPath] names. The path must be absolute and normal. Its last four names must be
 * `<project>/<session>/tasks/<taskId>.output`, and the session must be [sessionId]. Null in all other cases.
 */
fun taskPlace(outputPath: String, taskId: String, sessionId: String?): TaskPlace? {
  if (sessionId == null || !outputPath.startsWith("/")) return null
  val names = outputPath.substring(1).split('/')
  // An empty name, `.` and `..` are not plain names: a path that has one is not normal.
  if (names.size < 4 || !names.all(::singleName) || !singleName(taskId)) return null
  val (project, session, folder, file) = names.takeLast(4)
  if (session != sessionId || folder != "tasks" || file != "$taskId.output") return null
  return TaskPlace(project, session, taskId)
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
 * is a regular file whose real path is inside the real `projects` folder. Null when that cannot be read. The answer
 * is the real path. Reads the file system: not for the UI thread. Call it again before each read, and open the
 * file with [openRecord].
 */
fun recordFile(config: Path, place: TaskPlace): Path? {
  if (!singleName(place.project) || !singleName(place.sessionId)) return null
  return try {
    val projects = config.resolve("projects")
    val file = projects.resolve(place.project).resolve("${place.sessionId}.jsonl")
    val real = file.toRealPath()
    if (Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS) && real.startsWith(projects.toRealPath())) real else null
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
fun taskEnd(line: String, running: Set<String>): TaskEnd? {
  // Most lines of the record are not notifications: they are not parsed. A line can write `<` as a JSON escape.
  if (running.isEmpty() || NOTIFICATION !in line) return null
  val json = try { Json.parseToJsonElement(line) as? JsonObject } catch (_: SerializationException) { null } ?: return null
  if (text(json, "type") != "queue-operation" || text(json, "operation") != "enqueue") return null
  // Only the first notification is read, and only what is inside it: one task never gets the end of another.
  val notification = text(json, "content")?.let { tagText(it, NOTIFICATION) } ?: return null
  val taskId = tagText(notification, "task-id")?.trim()?.takeIf { it in running } ?: return null
  val state = when (tagText(notification, "status")?.trim()) {
    "failed" -> BackgroundState.FAILED
    "killed", "stopped" -> BackgroundState.STOPPED
    else -> BackgroundState.FINISHED
  }
  val exit = tagText(notification, "summary")?.let { EXIT_CODE.find(it) }?.groupValues?.get(1)?.toIntOrNull()
  return TaskEnd(taskId, state, exit)
}

/**
 * Opens the record [file] that [recordFile] gave, for a read. The folder two names above the file is opened first.
 * The folder of the file and the file are then opened from it, and no link is followed in the two names. A name that
 * became a link after the check of [recordFile] thus gives an [IOException], not a file of another folder. A name
 * that is not a regular file gives one also. Not for the UI thread.
 */
@Throws(IOException::class)
fun openRecord(file: Path): SeekableByteChannel {
  val folder = file.parent
  val top = folder?.parent ?: throw NoSuchFileException(file.toString())
  val read = setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
  try {
    Files.newDirectoryStream(top).use { opened ->
      if (opened !is SecureDirectoryStream<Path>) {
        // This file system cannot open a name from an open folder. The two names are checked by path.
        if (Files.isSymbolicLink(folder) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw NoSuchFileException(file.toString())
        return Files.newByteChannel(file, read)
      }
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
