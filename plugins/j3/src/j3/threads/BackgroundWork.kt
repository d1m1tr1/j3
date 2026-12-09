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

/**
 * The state of a background command. [GONE] is for a task whose end was not seen: its session ended, or the thread
 * was loaded from disk. [word] is the state as the transcript keeps it.
 */
enum class BackgroundState(val word: String) {
  RUNNING("running"), FINISHED("finished"), FAILED("failed"), STOPPED("stopped"), GONE("gone"),
}

/** The state that [word] names. A word that this build does not know gives [BackgroundState.GONE]. */
fun backgroundState(word: String): BackgroundState = BackgroundState.entries.firstOrNull { it.word == word } ?: BackgroundState.GONE

/** The command as one line for the user: the first line of [command] that is not blank. Without one, that line of [title]. */
fun shownCommand(command: String?, title: String): String {
  fun firstLine(text: String?): String? = text?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
  return firstLine(command) ?: firstLine(title) ?: ""
}

/**
 * Collects what the updates of a turn say about each tool call. The ask and the start text can come in different
 * updates. Not thread-safe: the caller holds one lock for all calls.
 */
class BackgroundStarts {
  private val asked = HashSet<String>()
  private val texts = HashMap<String, BackgroundStart>()
  private val given = HashSet<String>()

  /**
   * Notes one update of the call [callId]. Gives the start once: when the call was asked to run in the background
   * and its output named the task. A call with the text and no ask gives nothing.
   */
  fun note(callId: String, asked: Boolean, start: BackgroundStart?): BackgroundStart? {
    if (callId in given) return null
    if (asked) this.asked += callId
    if (start != null) texts.putIfAbsent(callId, start)
    if (callId !in this.asked) return null
    val found = texts.remove(callId) ?: return null
    this.asked -= callId
    given += callId
    return found
  }
}

/** The key of the item of the background command that the tool call [toolKey] started. */
fun backgroundKey(toolKey: String): String = "bg-$toolKey"

/** The item of the background command that [call] started. It started when the call ended. A call with no end time started at [now]. */
fun backgroundItem(call: TranscriptItem.ToolCall, start: BackgroundStart, sessionId: String?, now: Long): TranscriptItem.Background =
  TranscriptItem.Background(
    backgroundKey(call.key), start.taskId, call.key, shownCommand(call.command, call.title), start.outputPath,
    startedAt = call.endedAt ?: now, sessionId = sessionId,
  )

/**
 * [item] with its end, and the notice of that end for the conversation. [at] is when the command ended, in epoch
 * milliseconds. A null [at] means that the time is not known: the notice then has no seconds.
 */
fun backgroundEnd(item: TranscriptItem.Background, state: BackgroundState, exit: Int?, at: Long?): Pair<TranscriptItem.Background, TranscriptItem.CommandEnded> {
  val seconds = at?.let { ((it - item.startedAt) / 1000).coerceAtLeast(0) }
  return item.copy(state = state.word, exit = exit, endedAt = at) to
    TranscriptItem.CommandEnded("bg-end-${item.toolKey}", item.command, state.word, exit, seconds)
}

/** The background commands of [items] that are in the state `running`, in order. */
fun runningBackground(items: List<TranscriptItem>): List<TranscriptItem.Background> =
  items.filterIsInstance<TranscriptItem.Background>().filter { backgroundState(it.state) == BackgroundState.RUNNING }
