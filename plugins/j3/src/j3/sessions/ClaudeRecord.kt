package j3.sessions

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
