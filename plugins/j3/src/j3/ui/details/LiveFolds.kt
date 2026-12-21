package j3.ui.details

import androidx.compose.runtime.Composable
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

/** The most bounded reads one tick of a fold takes: a long file is caught up with over a few ticks. */
private const val FOLD_STEPS_PER_TICK = 16

/**
 * The steps of the subagents whose calls are [keys], from [items]: the calls whose parent is the subagent's call, the
 * last [FOLD_STEPS] of them with how many there are. A step runs while its call has no end.
 */
internal fun subagentSteps(items: List<TranscriptItem>, keys: Set<String>, now: Long): Map<String, StepsView> {
  val calls = items.filterIsInstance<TranscriptItem.ToolCall>().filter { it.parent in keys }
  return calls.groupBy { it.parent!! }.mapValues { (_, steps) ->
    StepsView(steps.takeLast(FOLD_STEPS).map { call ->
      val start = call.startedAt
      val time = if (start == null) "" else liveDuration((call.endedAt ?: now) - start)
      StepView(call.endedAt == null, j3.threads.plainLine(call.title), time)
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
  if (entry.provider == LiveProvider.CODEX) {
    val kept by remember(entry.key, session) { session?.codexTails?.watch(entry.key) ?: MutableStateFlow(TailRead.Unreadable) }.collectAsState()
    return (kept as? TailRead.Text)?.let { OutputView(it.text.lines().takeLast(FOLD_LINES), null) }
  }
  val ended by rememberUpdatedState(item.ended)
  val view by produceState<OutputView?>(null, entry.key, entry.outputPath) {
    val follow = OutputFollow(entry.outputPath, entry.taskId, entry.owner.sessionId, keep = FOLD_LINES)
    while (true) {
      val read = withContext(Dispatchers.IO) {
        var last = FollowRead.Read
        for (i in 0 until FOLD_STEPS_PER_TICK) {
          last = follow.step()
          if (last == FollowRead.Unreadable || follow.atEnd) break
        }
        last
      }
      if (read != FollowRead.Unreadable) {
        val part = follow.partLine()
        val lines = (follow.tail.toList() + listOfNotNull(part.ifEmpty { null })).takeLast(FOLD_LINES)
        value = OutputView(lines, follow.lines + if (part.isEmpty()) 0 else 1)
      }
      // After the end the reader reads to the end of the file, and stops.
      if (ended && follow.atEnd) break
      delay(FOLD_READ_MS)
    }
  }
  return view
}
