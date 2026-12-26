package j3.dev

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [read] once [work] is done, as a dev command looks at what the work changed; null when it is not done within
 * [timeoutMs].
 */
internal suspend fun <T> settled(work: kotlinx.coroutines.Job, timeoutMs: Long, read: () -> T): T? =
  // Work that was cancelled or failed changed nothing to look at.
  if (withTimeoutOrNull(timeoutMs) { work.join() } == null || work.isCancelled) null else read()

/**
 * Runs the dev command [name] so that it never looks like silence. A command that throws is given to [report].
 * A command that still runs after [limitMs] is given to [report] too, and is left running in [scope]: the caller
 * goes on to the next command.
 */
internal suspend fun watched(scope: CoroutineScope, name: String, limitMs: Long, report: (String, Throwable?) -> Unit, block: suspend () -> Unit) {
  val job = scope.launch {
    try {
      block()
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      report("j3 dev $name: failed: ${e.message}", e)
    }
  }
  if (withTimeoutOrNull(limitMs) { job.join() } == null) {
    report("j3 dev $name: still running after ${limitMs / 1000} s; the next command is read", null)
  }
}

/**
 * How long the dev [command] may run before the next command is read, in milliseconds. A command has a minute.
 * `net-watch` has its seconds and a minute more. The pictures of the background work take longer than a minute, and
 * the real run of a background command waits for the command to end. The pictures of an own turn are of two themes,
 * and a real run of an own turn waits for the command of the agent and for the turn that its end causes. The real run
 * of a subagent waits for the start of the agent, for the subagent and for the last answer. The pictures of the
 * work log are seven in each theme. The count of the lists of Files is of a minute. A real check of models can try two
 * ways of 20 s each, with the close of each and a look at the agent's home. `motion-load` measures fourteen moments of 30 s, the first after 90 s.
 * `visit-real` can fetch the agent's adapter first, then waits for three answers and for the way into the terminal and back.
 */
internal fun devLimitMs(command: String): Long = netWatchSeconds(command)?.let { (it + 60) * 1000L } ?: if (command.startsWith("top-bar-column")) 180_000L else if (command.startsWith("model-check-real")) 120_000L else if (command.startsWith("browser-hand")) 900_000L else if (command.startsWith("motion-parts")) 1_500_000L else if (command.substringBefore(' ') in setOf("visit-real", "visit-real-finish")) 1_200_000L else when (command) {
  "background-shots" -> 180_000L
  "background-real" -> 240_000L
  "codex-background-real" -> 360_000L
  "codex-background-shots" -> 120_000L
  "own-turn-shots" -> 180_000L
  "pictures" -> 180_000L
  "browser-smoke", "browser-pass", "page-size-trial", "links-tabs-trial" -> 240_000L
  "motion-load" -> 660_000L
  "files-calm", "files-calm-own", "files-keep", "files-terminal" -> 120_000L
  "files-shots" -> 180_000L
  "p45 remove-project" -> 300_000L
  "p25-start" -> 300_000L
  "subagents-shots" -> 240_000L
  "worklog-shots" -> 300_000L
  "subagents-real" -> 420_000L
  "versions-run" -> 540_000L
  "fluent-run" -> 300_000L
  "own-turn-real", "own-turn-real-supervised" -> 300_000L
  else -> 60_000L
}

/**
 * What a thread shows of the own turns of its agent, in words of j3 only. [notice] is the state of the last notice
 * of a background command: one of the state words of j3, `other` for each other word, and null with no notice.
 * [noticeFirst] says that a notice stands before the first row of an own turn. [continued] says that the chat draws
 * work of an own turn under `Turn N, continued`. [command] says that an own turn ran the command that was asked for.
 * [answer] is `ended` when the answer of the own turns is that word, `other` for each other answer, and `none` with
 * no answer. A short word of the agent can be a name of the account, so no word of the agent is said.
 * [card] says that an own turn asked the user for a permission.
 */
internal data class OwnTurnSeen(val notice: String?, val noticeFirst: Boolean, val continued: Boolean, val command: Boolean, val answer: String, val card: Boolean) {
  /** The part of the line of a dev command. It holds no text of the agent. */
  fun words(): String = "notice=${notice ?: "none"} noticeFirst=$noticeFirst continued=$continued command=$command answer=$answer card=$card"
}

/** The one word that the dev runs of an own turn ask the agent to answer. */
internal const val OWN_TURN_ANSWER = "ended"

/** Reads [OwnTurnSeen] from the [items] of a thread. [command] is the command that the own turn was asked to run. */
internal fun ownTurnSeen(items: List<j3.threads.TranscriptItem>, command: String): OwnTurnSeen {
  // A request has the key of its tool call for this.
  fun ofOwn(item: j3.threads.TranscriptItem) = j3.threads.ownPart(if (item is j3.threads.TranscriptItem.Permission) item.toolCallKey else item.key) != null
  val own = items.filter(::ofOwn)
  val first = items.indexOfFirst(::ofOwn)
  val notices = items.withIndex().filter { it.value is j3.threads.TranscriptItem.CommandEnded }
  val said = own.filterIsInstance<j3.threads.TranscriptItem.AgentMessage>().joinToString("") { it.text }.trim()
  return OwnTurnSeen(
    notice = (notices.lastOrNull()?.value as? j3.threads.TranscriptItem.CommandEnded)?.state?.let { word -> j3.threads.BackgroundState.entries.firstOrNull { it.word == word }?.word ?: "other" },
    noticeFirst = first >= 0 && notices.any { it.index < first },
    continued = j3.ui.chat.chatBlocks(items, turnRunning = false).any { it is j3.ui.chat.ChatBlock.Activity && it.continued && it.steps.any(::ofOwn) },
    // The command that the call kept counts. The title counts only for a call that kept none.
    command = own.any { it is j3.threads.TranscriptItem.ToolCall && (it.command ?: it.title).trim() == command },
    answer = if (said.isEmpty()) "none" else if (said == OWN_TURN_ANSWER) OWN_TURN_ANSWER else "other",
    card = own.any { it is j3.threads.TranscriptItem.Permission && !it.automatic },
  )
}
