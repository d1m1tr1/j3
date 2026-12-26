package j3.threads

/** What runs in the background. [word] is the kind as the transcript keeps it. */
enum class BackgroundKind(val word: String) { COMMAND("command"), SUBAGENT("subagent") }

/** The kind that [word] names. No word, and a word that this build does not know, give [BackgroundKind.COMMAND]. */
fun backgroundKind(word: String?): BackgroundKind = BackgroundKind.entries.firstOrNull { it.word == word } ?: BackgroundKind.COMMAND

/**
 * Work that the agent started in the background: the agent's id of the task, the file that gets its output, and
 * the [kind] of the work. A subagent can have an empty [outputPath]. [model] is the model of a subagent, when the
 * agent named it at the start; text of the agent, shown and never used.
 */
data class BackgroundStart(val taskId: String, val outputPath: String, val kind: BackgroundKind = BackgroundKind.COMMAND, val model: String? = null)

/** The words with which the agent's tool for subagents says that a subagent now runs in the background. */
const val LAUNCH_RECEIPT = "Async agent launched successfully"

/** The characters at the start of a text in which [isLaunchReceipt] looks for the receipt. */
private const val RECEIPT_HEAD_MAX = 200

/** The characters at the start of a receipt in which [parseSubagentStart] looks for the id and the path. */
private const val RECEIPT_READ_MAX = 4_000

/** The line of a receipt that names the subagent. The id ends at the first character that is no part of an id. */
private val RECEIPT_AGENT = Regex("(?m)^agentId: ([A-Za-z0-9_-]{1,64})(?![A-Za-z0-9_-])")

/** The line of a receipt that names the output file. */
private val RECEIPT_OUTPUT = Regex("(?m)^output_file: ([^\\r\\n]*)")

/**
 * Whether [text] is the note of the agent's tool about a subagent that it started in the background. Such a text is
 * for the agent. It is not the answer of the subagent. The text begins with [LAUNCH_RECEIPT], after white space and
 * after one line that opens a code fence. Only the first 200 characters are looked at.
 */
fun isLaunchReceipt(text: String?): Boolean {
  if (text.isNullOrEmpty()) return false
  var head = text.take(RECEIPT_HEAD_MAX).trimStart()
  if (head.startsWith("```")) {
    val lineEnd = head.indexOf('\n')
    if (lineEnd < 0) return false
    head = head.substring(lineEnd + 1).trimStart()
  }
  return head.startsWith(LAUNCH_RECEIPT)
}

/**
 * The background subagent that [text] names, when [text] is a launch receipt with a line `agentId: <id>`. The id has
 * at most 64 characters. The path is the rest of the line `output_file: <path>`, when it is absolute and has at
 * most 1024 characters. With no such path, the path is empty. Only the first 4 000 characters are read. An id that
 * goes on after them gives null, and such a path is empty.
 */
fun parseSubagentStart(text: String?, windows: Boolean = j3.agents.ON_WINDOWS): BackgroundStart? {
  if (text == null || !isLaunchReceipt(text)) return null
  val read = text.take(RECEIPT_READ_MAX)
  // The character after the part that is read. A field that it continues was cut by the limit, and is not whole.
  val next = text.getOrNull(RECEIPT_READ_MAX)
  val id = RECEIPT_AGENT.find(read)?.takeUnless { it.range.last == read.lastIndex && next != null && (next.isLetterOrDigit() || next == '_' || next == '-') }
             ?.groupValues?.get(1) ?: return null
  val path = RECEIPT_OUTPUT.find(read)?.takeUnless { it.range.last == read.lastIndex && next != null && next != '\r' && next != '\n' }
    ?.groupValues?.get(1)?.takeIf { j3.isWholePath(it, windows) && it.length <= OUTPUT_PATH_MAX }?.let { j3.pathForm(it, windows) }.orEmpty()
  return BackgroundStart(id, path, BackgroundKind.SUBAGENT)
}

private const val TASK_ID_MAX = 64
private const val OUTPUT_PATH_MAX = 1024

/**
 * The words of the agent's tool for a command that now runs in the background. The path is on one line. It ends
 * before the first full stop that a space, a line break or the end of the text follows.
 */
private val BACKGROUND_START = backgroundStart("/", 1)

/** As [BACKGROUND_START], with a path of Windows: a drive and a slash of either kind, or a share. */
private val BACKGROUND_START_WINDOWS = backgroundStart("(?:[A-Za-z]:[\\\\/]|\\\\\\\\)", 3)

/** The words with a path that begins with [root], of [rootLength] characters at the most. */
private fun backgroundStart(root: String, rootLength: Int) = Regex(
  "Command running in background with ID: ([A-Za-z0-9_-]{1,$TASK_ID_MAX})\\. " +
  "Output is being written to: ($root[^\\r\\n]{0,${OUTPUT_PATH_MAX - rootLength}}?)\\.(?=[ \\r\\n]|\\z)"
)

/**
 * The task that [text] names, when [text] is the output of a tool call that started a background command. Null when
 * the text names no task, or names one without an absolute output path of at most 1024 characters.
 */
fun parseBackgroundStart(text: String?, windows: Boolean = j3.agents.ON_WINDOWS): BackgroundStart? {
  if (text.isNullOrEmpty()) return null
  val found = (if (windows) BACKGROUND_START_WINDOWS else BACKGROUND_START).find(text) ?: return null
  return BackgroundStart(found.groupValues[1], j3.pathForm(found.groupValues[2], windows))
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
 * [text] as plain text of one line: each character that breaks a line, controls a terminal, or changes the direction
 * of the text is a space. The text is of the agent. Without this, a direction mark in it turns the words of j3
 * that stand after it on the line.
 */
fun plainLine(text: String): String = buildString(text.length) {
  for (c in text) {
    val control = c < ' ' || c in '\u007F'..'\u009F' || c == '\u2028' || c == '\u2029'
    val direction = c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069' || c == '\u200E' || c == '\u200F' || c == '\u061C'
    append(if (control || direction) ' ' else c)
  }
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

/** How much of a stop tool's output is kept to be read: one more than [stopConfirmed] reads, so a longer one still reads as too long. */
const val STOP_RECEIPT_KEPT = RECEIPT_READ_MAX + 1

/** The words with which the agent's stop tool says that it stopped a task (#79 Gate 0b). */
private const val STOPPED_TASK = "Successfully stopped task: "

/** Whether [message] begins with the stop words and [taskId], with no more of an id after it. */
private fun saysStopped(message: String, taskId: String): Boolean {
  val words = STOPPED_TASK + taskId
  if (!message.startsWith(words)) return false
  val next = message.getOrNull(words.length)
  return next == null || !(next.isLetterOrDigit() || next == '_' || next == '-')
}

/**
 * Whether [result], the output of a call of the agent's stop tool, says that it stopped the task [taskId]. The
 * tool's answer is JSON (#79 Gate 0b): its `message` begins with `Successfully stopped task: <taskId>`, and its
 * `task_id`, when it has one, is [taskId]. An answer that is not JSON counts when its text begins so. The words
 * anywhere else (in an echoed command, after other words) stop nothing; so does every other result, also one that
 * says the task had ended already. At most the first 4 000 characters are read.
 */
fun stopConfirmed(result: String?, taskId: String): Boolean {
  if (result.isNullOrEmpty() || taskId.isEmpty() || result.length > RECEIPT_READ_MAX) return false
  var text = result.trim()
  // The output can stand in a code fence.
  if (text.startsWith("```")) text = text.substringAfter('\n', "").substringBeforeLast("```").trim()
  val json = try { kotlinx.serialization.json.Json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject } catch (_: kotlinx.serialization.SerializationException) { null }
  if (json == null) return !text.startsWith("{") && saysStopped(text, taskId)
  fun field(name: String) = (json[name] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
  val message = field("message") ?: return false
  val id = field("task_id")
  return (id == null || id == taskId) && saysStopped(message, taskId)
}

/** The key of the item of the background command that the tool call [toolKey] started. */
fun backgroundKey(toolKey: String): String = "bg-$toolKey"

/**
 * The item of the background work that [call] started. It started when the call ended. A call with no end time
 * started at [now]. The item has the kind of [start]. [callId] is the agent's id of the call. It is kept for a
 * subagent only: the steps of the subagent name it as their parent.
 */
fun backgroundItem(call: TranscriptItem.ToolCall, start: BackgroundStart, sessionId: String?, now: Long, callId: String? = null): TranscriptItem.Background =
  TranscriptItem.Background(
    backgroundKey(call.key), start.taskId, call.key, shownCommand(call.command, call.title), start.outputPath,
    startedAt = call.endedAt ?: now, sessionId = sessionId, kind = start.kind.word, callId = callId.takeIf { start.kind == BackgroundKind.SUBAGENT },
    model = start.model.takeIf { start.kind == BackgroundKind.SUBAGENT },
  )

/** The most characters of one line of a whole command that Details shows. */
private const val WHOLE_LINE_MAX = 2_000

/** The most lines of a whole command that Details shows. */
private const val WHOLE_LINES_MAX = 200

/**
 * The whole command of a call as Details shows it (#79 Call 11): all its lines (at most [WHOLE_LINES_MAX]), each made
 * plain and with what looks like a secret masked, as a running command's line 2 is. Null for no command.
 */
fun wholeCommand(command: String?): String? {
  val lines = command?.lineSequence()?.take(WHOLE_LINES_MAX + 1)?.toList() ?: return null
  val shown = lines.take(WHOLE_LINES_MAX).map { line ->
    // A line that is cut, or was cut before (`…`), loses the word the cut goes through: it can be the start of a
    // secret that the patterns no longer know (as a running command's line 2 does).
    val cut = line.length > WHOLE_LINE_MAX || line.endsWith("…")
    val kept = line.take(WHOLE_LINE_MAX).let { if (cut) it.take(maxOf(it.indexOfLast { c -> c.isWhitespace() }, 0)) + "…" else it }
    j3.git.maskedLine(j3.ui.chat.visible(j3.ui.chat.plain(kept, WHOLE_LINE_MAX + 1, oneLine = true))).trimEnd()
  }
    .dropLastWhile { it.isBlank() }.dropWhile { it.isBlank() }
  if (shown.isEmpty()) return null
  return shown.joinToString("\n") + if (lines.size > WHOLE_LINES_MAX) "\n…" else ""
}

/** The key of the notice that says how [item] ended. One Codex tool call can launch several children. Each has its own end notice. */
fun endNoticeKey(item: TranscriptItem.Background): String = if (item.codex) "bg-end-${item.key}" else "bg-end-${item.toolKey}"

/**
 * [item] with its end, and the notice of that end for the conversation. [at] is when the command ended, in epoch
 * milliseconds. A null [at] means that the time is not known: the notice then has no seconds. The notice has the
 * kind of the item.
 */
fun backgroundEnd(item: TranscriptItem.Background, state: BackgroundState, exit: Int?, at: Long?): Pair<TranscriptItem.Background, TranscriptItem.CommandEnded> {
  val seconds = at?.let { ((it - item.startedAt) / 1000).coerceAtLeast(0) }
  return item.copy(state = state.word, exit = exit, endedAt = at) to
    TranscriptItem.CommandEnded(endNoticeKey(item), item.command, state.word, exit, seconds, kind = item.kind)
}

/** The background commands of [items] that are in the state `running`, in order. */
fun runningBackground(items: List<TranscriptItem>): List<TranscriptItem.Background> =
  items.filterIsInstance<TranscriptItem.Background>().filter { backgroundState(it.state) == BackgroundState.RUNNING }
