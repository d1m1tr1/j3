package j3.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import j3.git.shownLine
import j3.threads.J3Thread
import j3.threads.TurnOutcome
import j3.ui.ThreadNow
import j3.ui.ThreadStatus
import j3.ui.chat.visible
import j3.ui.kit.DotState
import j3.ui.kit.Kit
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.StatusDot
import j3.ui.kit.sectionLabelSaid
import j3.ui.line2OfNow
import j3.ui.threadStatus
import j3.ui.worksBehind
import org.jetbrains.jewel.ui.component.Text

/** The latest state and turn, including turns that have no task list, checks or tools. No [dot] beside a state whose word has none in the list of threads. */
data class ActivityHeader(val label: String, val dot: DotState?, val turn: String, val detail: String? = null)

internal fun activityHeader(thread: J3Thread, turns: Int, started: Boolean, nowMs: Long): ActivityHeader {
  // As its row in the list of threads: the word of the terminal, and no dot. The time of the turn before is not that of the stay.
  if (j3.ui.inTerminal(thread)) return ActivityHeader(j3.ui.chat.visitWord("row.state"), null, if (turns > 0) detailsText("now.turn").format(turns) else "")
  val live = thread.state == j3.threads.ThreadState.WORKING || thread.state == j3.threads.ThreadState.WAITING
  val elapsed = when {
    live -> thread.turnStartedAt?.let { j3.ui.shortElapsed(((nowMs - it) / 1000).coerceAtLeast(0)) }
    else -> thread.turnDurationMs?.let { j3.ui.shortElapsed((it / 1000).coerceAtLeast(0)) }
  }
  val turn = if (turns > 0) listOfNotNull(detailsText("now.turn").format(turns), elapsed).joinToString(" · ") else ""
  fun idle(label: String, detail: String? = null) = ActivityHeader(label, DotState.Idle, turn, detail)
  fun preview(text: String?): String? = text?.lineSequence()?.firstOrNull()?.let { visible(shownLine(it)) }?.takeIf { it.isNotBlank() }
  return when (val status = threadStatus(thread, selected = true, nowMs = nowMs)) {
    ThreadStatus.APPROVAL, ThreadStatus.QUESTION -> ActivityHeader(BlockId.NEEDS_YOU.title, DotState.Waiting, turn)
    ThreadStatus.CONTINUE -> ActivityHeader(status.label, DotState.Waiting, turn, j3.talk.waitRowWords(thread))
    ThreadStatus.WORKING -> {
      val label = if (worksBehind(thread, status)) detailsText("activity.background") else status.label
      ActivityHeader(label, DotState.Working, turn)
    }
    ThreadStatus.FAILED -> ActivityHeader(status.label, DotState.Failed, turn, preview(thread.problem))
    ThreadStatus.LIMITED -> ActivityHeader(status.label, DotState.Waiting, turn)
    ThreadStatus.SETTLED -> idle(status.label)
    ThreadStatus.DONE_UNREAD -> idle(status.label, preview(thread.lastSaid))
    ThreadStatus.IDLE -> when (thread.outcome) {
      TurnOutcome.DONE -> idle(ThreadStatus.DONE_UNREAD.label, preview(thread.lastSaid))
      TurnOutcome.STOPPED -> idle(detailsText("activity.stopped"))
      TurnOutcome.LIMITED, TurnOutcome.FAILED, null -> idle(detailsText(if (started) "activity.idle" else "activity.draft"))
    }
  }
}

/** A pending request or a live wait takes precedence over the last turn's result. */
internal fun activityShown(facts: DetailsFacts): ActivityHeader {
  val now = facts.now
  val turn = now?.head?.ifBlank { null } ?: facts.activity?.turn.orEmpty()
  return when {
    facts.inTerminal && facts.activity != null -> facts.activity
    facts.needsYou != null || now?.waiting?.forUser == true -> ActivityHeader(BlockId.NEEDS_YOU.title, DotState.Waiting, turn)
    now?.doing is ThreadNow.ForResource || now?.doing is ThreadNow.ForCheck ->
      ActivityHeader(detailsText("activity.waiting"), DotState.Waiting, turn)
    facts.activity != null -> facts.activity.copy(turn = turn)
    now?.doing is ThreadNow.Running || now?.rows?.any { it.tone == Tone.RUNNING } == true ->
      ActivityHeader(ThreadStatus.WORKING.label, DotState.Working, turn)
    else -> ActivityHeader(BlockId.NOW.title, DotState.Idle, turn)
  }
}

/** Use the thread list's masked command, including its handling of a secret that crosses the preview boundary. */
internal fun activityBody(now: Now, card: NeedsYou?): Now {
  val body = nowBesideCard(now, card) ?: return now
  val running = body.doing as? ThreadNow.Running ?: return body
  val line = body.waiting ?: return body
  val masked = line2OfNow(running, 0) ?: return body
  return body.copy(waiting = line.copy(lead = masked.lead, code = masked.code.orEmpty()))
}

/** How the words under the header are drawn: the small muted line of the board, or the body's words. */
internal enum class DetailLook { Line, Body }

/** A Done thread's last words are the board's small muted line, as `The reply ended 3m ago.` is (Ruling 22); a failure's problem keeps the body's words. */
internal fun detailLook(header: ActivityHeader): DetailLook = if (header.dot == DotState.Idle) DetailLook.Line else DetailLook.Body

/**
 * The header as the live work says it, after the reply: `Working in background` while something lives; once nothing
 * does, no more `Working in background` from facts that were read before the last end. A request or a failure keeps
 * its own header (Ruling 18).
 */
internal fun liveHeader(header: ActivityHeader, live: LiveGroups?): ActivityHeader {
  if (live == null || !live.reply || header.dot == DotState.Waiting || header.dot == DotState.Failed) return header
  live.header?.let { return header.copy(label = it, dot = DotState.Working) }
  return if (header.label == detailsText("activity.background")) header.copy(label = ThreadStatus.DONE_UNREAD.label, dot = DotState.Idle) else header
}

/** The header of [facts] as it is drawn. */
internal fun shownHeader(facts: DetailsFacts): ActivityHeader = activityShown(facts).let { if (facts.inTerminal) it else liveHeader(it, facts.live) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThreadActivity(facts: DetailsFacts, actions: DetailsActions, onFold: (() -> Unit)? = null) {
  val header = shownHeader(facts)
  val card = facts.needsYou
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(S.s1)) {
      Row(
        Modifier.align(Alignment.CenterVertically),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(S.s2),
      ) {
        header.dot?.let { StatusDot(it) }
        Text(header.label, color = Kit.colors.ink, style = Kit.type.bodyStrong)
      }
      Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
        if (header.turn.isNotBlank()) Text(header.turn, color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum)
        if (onFold != null && card == null) GlyphButton(sectionLabelSaid(BlockId.NOW.title, null, true), chevronDown, onClick = onFold)
      }
    }
    if (card != null) {
      if (card.age.isNotBlank()) {
        Text(detailsText("activity.requestAge").format(card.age), color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum)
      }
      NeedsYouCard(card, actions)
    }
    val live = facts.live
    // While work lives after the reply: `The reply ended 3m ago.` under the header (Ruling 15: no second sentence).
    live?.headerLine?.let { Text(it, Modifier.padding(start = S.s4), color = Kit.colors.inkMuted, style = Kit.type.secondary) }
    if (live?.headerLine == null) header.detail?.let {
      when (detailLook(header)) {
        DetailLook.Line -> Text(it, Modifier.padding(start = S.s4), color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        DetailLook.Body -> Text(it, color = Kit.colors.ink, style = Kit.type.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
    }
    val steps: @Composable () -> Unit = {
      facts.now?.let { NowBody(activityBody(it, card), actions) }
        // A reply with nothing to list folds its last words (Ruling 14).
        ?: facts.lastSaid?.let { Text(it, color = Kit.colors.ink, style = Kit.type.body, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
    if (live == null || (!live.reply && live.background == null && live.ended == null)) steps()
    else LiveGroupsView(live, actions.live, steps)
    WaitGroup(facts.waits, actions)
  }
}
