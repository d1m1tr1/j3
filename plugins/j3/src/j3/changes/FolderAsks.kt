package j3.changes

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Why the files of a folder are to be listed. */
enum class AskWhy { SHOWN, CALL_ENDED, TURN_ENDED, COMMAND_ENDED, J3_WROTE, WINDOW_BACK, SLOW_LOOK, REPOSITORIES, RELOAD }

/** The kinds of tool call that write no file, in the words of the agent protocol. A call that starts a subagent is `think`: the subagent's own calls say what they do. */
private val ONLY_LOOKS = setOf("read", "search", "fetch", "think")

/** Whether a tool call of [kind] can write files: each kind but read, search, fetch and think. */
fun canWrite(kind: String): Boolean = kind.lowercase() !in ONLY_LOOKS

/**
 * Why the write of [now] over [before] says that files can have changed; null when it says nothing. A call says it
 * once, when it ends, and so does a background command. This runs for each word of an agent: it looks at the two items only.
 */
fun askOf(before: TranscriptItem?, now: TranscriptItem): AskWhy? = when (now) {
  is TranscriptItem.ToolCall -> AskWhy.CALL_ENDED.takeIf { now.endedAt != null && (before as? TranscriptItem.ToolCall)?.endedAt == null && canWrite(now.kind) }
  is TranscriptItem.Background -> AskWhy.COMMAND_ENDED.takeIf { before is TranscriptItem.Background && before.state == RUNNING && now.state != RUNNING }
  else -> null
}

/** The word of a [TranscriptItem.Background] that still runs. */
private const val RUNNING = "running"

/** The same for the record of a thread: a turn ended. */
fun askOf(before: J3Thread, now: J3Thread): AskWhy? = AskWhy.TURN_ENDED.takeIf { works(before.state) && !works(now.state) }

private fun works(state: ThreadState) = state == ThreadState.WORKING || state == ThreadState.WAITING

/** Whether a change in [asked] can be a change in [shown]: the same folder, or one in the other. */
fun concerns(asked: String, shown: String): Boolean {
  if (asked.isEmpty() || shown.isEmpty()) return false
  val one = asked.trimEnd('/') + "/"
  val other = shown.trimEnd('/') + "/"
  return one.startsWith(other) || other.startsWith(one)
}

/**
 * Whether an agent or a command of j3 works in [folder]: a turn runs or waits there, a subagent runs in the background,
 * or the folder is among [commands], the folders of background commands, or among [terminals], those of the open
 * terminals on screen. What the user types into a terminal tells j3 nothing. Reads what is given and nothing else.
 */
internal fun worksIn(folder: String, threads: List<J3Thread>, commands: Set<String>, terminals: Set<String>): Boolean =
  threads.any { (works(it.state) || it.backgroundAgents > 0) && concerns(it.workDir, folder) } || (commands + terminals).any { concerns(it, folder) }

/**
 * The one place that knows that the files of a folder can have changed. Agents' calls and turns ask through
 * [j3.threads.ThreadStore], and j3 asks where it writes into a folder itself. Whoever lists a folder follows
 * [counts] and lists it again when [of] went up. Asks come from any thread, and none is lost.
 */
@Service(Service.Level.APP)
internal class FolderAsks {
  private val _counts = MutableStateFlow<Map<String, Long>>(emptyMap())

  /** How often each folder was asked for. A number only goes up. */
  val counts: StateFlow<Map<String, Long>> = _counts

  /** The files of [folder] can have changed. [why] says what makes it so, to whoever reads the code of the caller. */
  @Suppress("UNUSED_PARAMETER")
  fun ask(folder: String, why: AskWhy) {
    val key = folder.trimEnd('/').ifEmpty { "/" }
    _counts.update { it + (key to (it[key] ?: 0) + 1) }
  }

  /** The sum of the counts that concern [folder]. */
  fun of(folder: String): Long = _counts.value.entries.sumOf { (asked, count) -> if (concerns(asked, folder)) count else 0 }

  companion object {
    fun getInstance(): FolderAsks = service()
  }
}
