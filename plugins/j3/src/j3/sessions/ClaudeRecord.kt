package j3.sessions

import j3.threads.BackgroundState
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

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
 * is a regular file whose real path is inside the real `projects` folder. Null when that cannot be read. Reads the
 * file system: not for the UI thread. Call it again before each read of the file.
 */
fun recordFile(config: Path, place: TaskPlace): Path? {
  if (!singleName(place.project) || !singleName(place.sessionId)) return null
  return try {
    val projects = config.resolve("projects")
    val file = projects.resolve(place.project).resolve("${place.sessionId}.jsonl")
    if (Files.isRegularFile(file) && file.toRealPath().startsWith(projects.toRealPath())) file else null
  }
  catch (_: IOException) {
    null
  }
  catch (_: InvalidPathException) {
    null
  }
}

/** How the background task [taskId] ended, as Claude's record says it. [exit] is null when the record gives no exit code. */
data class TaskEnd(val taskId: String, val state: BackgroundState, val exit: Int?)

private val TASK_ID_TAG = Regex("<task-id>([^<]*)</task-id>")
private val STATUS_TAG = Regex("<status>([^<]*)</status>")
private val SUMMARY_TAG = Regex("<summary>(.*?)</summary>", RegexOption.DOT_MATCHES_ALL)
private val EXIT_CODE = Regex("\\(exit code (-?\\d{1,10})\\)")

/** The text of the field [name] of a JSON object. Null when the field is not there or is not a text. */
private fun text(line: JsonObject, name: String): String? = (line[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * The end of a task that [line] of Claude's record tells, when the task is one of [running]. The line counts when it
 * is a JSON object with the type `queue-operation` and the operation `enqueue`, and its content is a task
 * notification. Null for each other line. The status `completed` and each unknown word give
 * [BackgroundState.FINISHED].
 */
fun taskEnd(line: String, running: Set<String>): TaskEnd? {
  // Most lines of the record are not notifications: they are not parsed.
  if (running.isEmpty() || "<task-notification>" !in line) return null
  val json = try { Json.parseToJsonElement(line) as? JsonObject } catch (_: SerializationException) { null } ?: return null
  if (text(json, "type") != "queue-operation" || text(json, "operation") != "enqueue") return null
  val content = text(json, "content")?.takeIf { "<task-notification>" in it } ?: return null
  val taskId = TASK_ID_TAG.find(content)?.groupValues?.get(1)?.trim()?.takeIf { it in running } ?: return null
  val state = when (STATUS_TAG.find(content)?.groupValues?.get(1)?.trim()) {
    "failed" -> BackgroundState.FAILED
    "killed", "stopped" -> BackgroundState.STOPPED
    else -> BackgroundState.FINISHED
  }
  val exit = SUMMARY_TAG.find(content)?.groupValues?.get(1)?.let { EXIT_CODE.find(it) }?.groupValues?.get(1)?.toIntOrNull()
  return TaskEnd(taskId, state, exit)
}
