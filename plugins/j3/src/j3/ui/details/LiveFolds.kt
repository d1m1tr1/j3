package j3.ui.details

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import j3.sessions.FollowRead
import j3.sessions.LiveProvider
import j3.sessions.OutputFollow
import j3.sessions.TailRead
import j3.sessions.ThreadSession
import j3.threads.TranscriptItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** How often an open fold reads on, in milliseconds. */
internal const val FOLD_READ_MS = 1_000L


/** How long a step ran: tenths under a second (`0.4s`), else as an item says it. */
internal fun stepDuration(ms: Long): String = if (ms in 0 until 1000) "0.${ms / 100}s" else liveDuration(ms)

/**
 * The steps of the subagents whose calls are [keys], from [items]: the calls whose parent is the subagent's call, the
 * last [FOLD_STEPS] of them with how many there are. Whether a step runs is the one rule of [j3.threads.callRuns].
 */
internal fun subagentSteps(items: List<TranscriptItem>, keys: Set<String>, now: Long): Map<String, StepsView> {
  val calls = items.filterIsInstance<TranscriptItem.ToolCall>().filter { it.parent in keys }
  val requests = items.filterIsInstance<TranscriptItem.Permission>().associateBy { it.toolCallKey }
  return calls.groupBy { it.parent!! }.mapValues { (_, steps) ->
    StepsView(steps.takeLast(FOLD_STEPS).map { call ->
      val start = call.startedAt
      val time = if (start == null) "" else stepDuration((call.endedAt ?: now) - start)
      val request = requests[call.key]
      val asking = request?.resolved == false
      StepView(j3.threads.callRuns(call, request?.takeIf { it.resolved }, asking, within = true), j3.threads.plainLine(call.title), time, call.key, asks = asking && call.endedAt == null)
    }, steps.size)
  }
}

/**
 * The output of an open command's fold, read off the UI thread while the fold is shown (#79 Call 11): a reader with
 * an offset and a count reads on each second, in bounded steps; after the command's end it reads to the end of the
 * file and stops. A Codex command shows the part of its output that j3 keeps, with no count. Null until read.
 */
@Composable
internal fun rememberOutput(item: LiveItem, session: ThreadSession?): OutputView? {
  val entry = item.entry
  // No session that owns the item: nothing is read.
  if (session == null) return null
  if (entry.provider == LiveProvider.CODEX) {
    val kept by remember(entry.key, session) { session?.codexTails?.watch(entry.key) ?: MutableStateFlow(TailRead.Unreadable) }.collectAsState()
    // Each watch is held until the fold shuts: then it is let go.
    DisposableEffect(entry.key, session) { onDispose { session?.codexTails?.release(entry.key) } }
    return (kept as? TailRead.Text)?.let { OutputView(it.text.lines().takeLast(FOLD_LINES), null) }
  }
  val ended by rememberUpdatedState(item.ended)
  // In sight inside its window, and the window itself on screen: a hidden tab or a hidden Details reads nothing.
  val shown by rememberUpdatedState(LocalFoldShown.current && j3.ui.kit.LocalPanelShowing.current?.value != false)
  val view by produceState<OutputView?>(null, session, entry.key, entry.outputPath) {
    val follow = OutputFollow(entry.outputPath, entry.taskId, entry.owner.sessionId, keep = FOLD_LINES)
    var restarted = false
    while (true) {
      if (!shown) { delay(FOLD_READ_MS); continue }
      // The end as it was before this read: an end that comes during the read is read to the end at the next tick.
      val endedBefore = ended
      val read = withContext(Dispatchers.IO) { readFold(follow) }
      if (read == null) {
        // A file that cannot be read after the end is not read again.
        if (endedBefore) break
      }
      else {
        restarted = restarted || read.restarted
        value = read.copy(restarted = restarted)
      }
      if (endedBefore && follow.atEnd) break
      delay(FOLD_READ_MS)
    }
  }
  return view
}

/**
 * One tick of a fold's reader: one bounded read (64 KB), also after the command's end, until the end of the file; then the last lines and the count, cleaned here, off the UI thread. Null when the
 * file cannot be read.
 */
internal fun readFold(follow: OutputFollow): OutputView? {
  var restarted = false
  when (follow.step()) {
    FollowRead.Unreadable -> return null
    FollowRead.Restarted -> restarted = true
    FollowRead.Read -> {}
  }
  val part = follow.partLine()
  val lines = (follow.tail.toList() + listOfNotNull(part.ifEmpty { null })).takeLast(FOLD_LINES)
  return OutputView(lines, follow.lines + if (part.isEmpty()) 0 else 1, restarted)
}
