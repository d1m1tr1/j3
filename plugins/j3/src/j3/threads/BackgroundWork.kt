package j3.threads

/** A command that the agent started in the background: the agent's id of the task, and the file that gets its output. */
data class BackgroundStart(val taskId: String, val outputPath: String)

private const val TASK_ID_MAX = 64
private const val OUTPUT_PATH_MAX = 1024

/**
 * The words of the agent's tool for a command that now runs in the background. The path is on one line. It ends
 * before the first full stop that a space, a line break or the end of the text follows.
 */
private val BACKGROUND_START = Regex(
  "Command running in background with ID: ([A-Za-z0-9_-]{1,$TASK_ID_MAX})\\. " +
  "Output is being written to: (/[^\\r\\n]{0,${OUTPUT_PATH_MAX - 1}}?)\\.(?=[ \\r\\n]|\\z)"
)

/**
 * The task that [text] names, when [text] is the output of a tool call that started a background command. Null when
 * the text names no task, or names one without an absolute output path of at most 1024 characters.
 */
fun parseBackgroundStart(text: String?): BackgroundStart? {
  if (text.isNullOrEmpty()) return null
  val found = BACKGROUND_START.find(text) ?: return null
  return BackgroundStart(found.groupValues[1], found.groupValues[2])
}
