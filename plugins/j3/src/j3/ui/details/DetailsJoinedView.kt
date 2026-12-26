package j3.ui.details

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import j3.agents.AgentDefinitions
import j3.sessions.QueueHold
import j3.setup.SetupFile
import j3.setup.SetupGroup
import j3.ui.kit.KitTooltipBody
import java.nio.file.Path
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.WorkBackground
import j3.threads.WorkCheck
import j3.threads.WorkMessage
import j3.threads.WorkRead
import j3.threads.WorkReview
import j3.threads.WorkReviewer
import j3.threads.WorkTasks
import j3.ui.kit.AgentBadge
import j3.ui.kit.BadgeSize
import j3.ui.kit.DotState
import j3.ui.kit.FOCUS_OFFSET_BUTTON
import j3.ui.kit.FoldChevron
import j3.ui.kit.IconButtonSize
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRing
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitSpace.stroke as KitStroke
import j3.ui.kit.KitTooltip
import j3.ui.kit.RingKind
import j3.ui.kit.StatusDot
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitPress
import j3.ui.kit.partShown
import j3.ui.kit.rememberRowShown
import j3.ui.shortElapsed
import org.jetbrains.jewel.ui.component.Text

/*
 * Plan 2.2 & 2.3: the approved joined Details panel (`docs/design/2026-12-25-details-joined`, J1 to J4).
 * Three quiet cards (work of now, results, project) and borderless reference rows below.
 * Empty parts leave no row. Works from 240 to 400 px wide, light, dark and high contrast.
 */

private const val NARROW_CUT_PX = 280
private const val PLACE_ICONS_CUT_PX = 295
private const val METER_W_PX = 36
private const val ASK_MAX_H_PX = 160
private const val KEY_W_NARROW_PX = 54
private const val KEY_W_WIDE_PX = 64
private const val KV_KEY_W_PX = 68
private const val USER_BADGE_PX = 14
private const val PROJECT_DOT_PX = 9
private const val GLYPH_STROKE_PX = 1.5f

private val NARROW_CUT = NARROW_CUT_PX.dp
private val PLACE_ICONS_CUT = PLACE_ICONS_CUT_PX.dp
private val METER_W = METER_W_PX.dp
private val METER_H = S.s1

@Composable
internal fun DetailsJoinedPanel(
  facts: DetailsFacts,
  folded: Set<String>,
  actions: DetailsActions,
  nowMs: Long = System.currentTimeMillis(),
) {
  val files = remember(facts.documents, facts.artifacts, facts.workspace?.folder) { threadFiles(facts) }
  Column(Modifier.fillMaxSize().background(Kit.colors.surfaceIsland)) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
      val narrow = maxWidth < NARROW_CUT
      val showPlaceIcons = maxWidth >= PLACE_ICONS_CUT
      Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = S.s2, vertical = S.s2),
        verticalArrangement = Arrangement.spacedBy(S.s2),
      ) {
        WorkCard(facts, actions, narrow, nowMs)
        ResultsCard(facts, files, actions, narrow, nowMs)
        facts.workspace?.let { ProjectCard(facts.threadId, it, actions, showPlaceIcons) }
        ReferenceCards(facts, folded, actions, narrow)
      }
    }
    facts.footer?.let {
      Text(it, color = Kit.colors.inkSubtle, style = Kit.type.secondary, modifier = Modifier.padding(horizontal = S.s3, vertical = S.s2))
    }
  }
}

@Composable
private fun JoinedCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Column(
    modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, shape).border(KitStroke, Kit.colors.border, shape)
      .padding(horizontal = S.s2, vertical = S.s2),
    verticalArrangement = Arrangement.spacedBy(S.s1_5),
  ) {
    content()
  }
}

@Composable
private fun rememberGroupOpen(threadId: String?, group: String, defaultOpen: Boolean, actions: DetailsActions): Pair<Boolean, () -> Unit> {
  val externalOpen = actions.groupOpen
  val externalToggle = actions.toggleGroup
  if (externalOpen != null && externalToggle != null) {
    return externalOpen(group, defaultOpen) to { externalToggle(group, defaultOpen) }
  }
  var local by remember(threadId, group) { mutableStateOf(defaultOpen) }
  return local to { local = !local }
}

/** What stands under the state word of card 1. */
internal enum class WorkLead { NOTHING, REQUEST, REPLY_ENDED, STEP, LIMIT, PROBLEM, STOPPED, LAST_WORDS }

internal fun workLead(facts: DetailsFacts, header: ActivityHeader): WorkLead = when {
  facts.needsYou != null -> WorkLead.REQUEST
  facts.inTerminal -> WorkLead.NOTHING
  header.dot == DotState.Working -> if (facts.live?.reply == true) WorkLead.REPLY_ENDED else WorkLead.STEP
  facts.isLimited -> WorkLead.LIMIT
  facts.failedProblem != null || facts.outcome == j3.threads.TurnOutcome.FAILED || header.dot == DotState.Failed -> WorkLead.PROBLEM
  header.label == detailsText("activity.stopped") -> WorkLead.STOPPED
  else -> WorkLead.LAST_WORDS
}

/** The dot beside the state word; null for none. */
internal fun workDot(facts: DetailsFacts, header: ActivityHeader): DotState? =
  if (facts.needsYou != null || (facts.isLimited && !facts.inTerminal)) DotState.Waiting else header.dot

/** Whether a message that waits has `Send now`. */
internal fun sendsNow(read: WorkRead, takesNoMessage: Boolean): Boolean = read != WorkRead.AFTER_ANSWER && !takesNoMessage

/** Card 1: state and turn, what needs you, current step, tasks, background, waiting messages, ended, earlier open tasks, GitHub waits. */
@Composable
private fun WorkCard(
  facts: DetailsFacts,
  actions: DetailsActions,
  narrow: Boolean,
  nowMs: Long,
) {
  val header = shownHeader(facts)
  val card = facts.needsYou
  val work = facts.work
  val stateWord = when {
    card != null -> "Waits for you"
    header.label == BlockId.NEEDS_YOU.title -> "Waits for you"
    else -> header.label
  }
  val turnText = header.turn.replaceFirstChar { if (it.isLowerCase()) it.uppercase() else it.toString() }
  val isWorking = header.dot == DotState.Working && card == null
  val headerDot = workDot(facts, header)

  JoinedCard {
    // Header row: status dot + state word + right-aligned Turn N · elapsed
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      headerDot?.let { StatusDot(it) }
      Text(stateWord, color = Kit.colors.ink, style = Kit.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      if (turnText.isNotBlank()) {
        Text(turnText, color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
      }
    }

    // Auto-continue count shown from the 8th turn without the user (Spec B).
    turnsWithoutUserNote(facts.turnsWithoutUser)?.let { note ->
      Text(note, color = Kit.colors.warning, style = Kit.type.secondaryTnum, modifier = Modifier.padding(start = S.s4))
    }

    // State-specific lead block (J1 & J2)
    when (workLead(facts, header)) {
      WorkLead.NOTHING -> {}
      WorkLead.REQUEST -> card?.let { AskBox(it, actions) }
      WorkLead.REPLY_ENDED -> {
        val line = facts.live?.headerLine?.takeIf { it.isNotBlank() }
        if (line != null) {
          Text(line, color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.padding(start = S.s4))
        }
      }
      WorkLead.STEP -> {
        val step = work.step
        val stepText = step?.text?.takeIf { it.isNotBlank() } ?: "Writing the answer"
        val isCmd = step?.command == true
        val since = step?.since ?: work.replySince
        val elapsed = since?.let { shortElapsed(((nowMs - it) / 1000).coerceAtLeast(0)) } ?: ""
        val jump = step?.key?.takeIf { it.isNotEmpty() }?.let { key -> { actions.showInThread(key) } }
        StepPill(stepText, isCmd, elapsed, onClick = jump)
      }
      WorkLead.LIMIT -> {
        val note = facts.limitNote ?: "Usage limit reached."
        Text(note, color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.padding(start = S.s4))
        val hasGoOn = !facts.limitScheduled && facts.limitResetAt != null && actions.resumeAfterLimit != null
        val hasScheduled = facts.limitScheduled && facts.limitResetAt != null
        val hasChange = actions.changeAgent != null
        if (hasGoOn || hasScheduled || hasChange) {
          Row(Modifier.padding(start = S.s4), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
            if (hasScheduled) {
              Text("Will continue at ${facts.limitResetAt}", color = Kit.colors.inkMuted, style = Kit.type.secondary)
              actions.cancelContinue?.let { cancel ->
                LinkText("Cancel", small = true, onClick = cancel)
              }
              if (hasChange) Text("·", color = Kit.colors.inkMuted, style = Kit.type.secondary)
            }
            else if (hasGoOn) {
              LinkText("Go on at ${facts.limitResetAt}", small = true, onClick = actions.resumeAfterLimit!!)
              if (hasChange) Text("·", color = Kit.colors.inkMuted, style = Kit.type.secondary)
            }
            if (hasChange) {
              LinkText("Change agent", small = true, onClick = actions.changeAgent!!)
            }
          }
        }
      }
      WorkLead.PROBLEM -> {
        val msg = facts.failedProblem ?: header.detail ?: "The turn failed."
        Text(msg, color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.padding(start = S.s4))
      }
      WorkLead.STOPPED -> {
        Text("You stopped it.", color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.padding(start = S.s4))
      }
      WorkLead.LAST_WORDS -> {
        val said = facts.lastSaid ?: header.detail
        if (!said.isNullOrBlank()) {
          Text(said, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = S.s4))
        }
      }
    }

    // Tasks group with inline progress meter (J1, J2, J4)
    val tasks = work.tasks
    if (tasks != null && tasks.now.isNotEmpty()) {
      val defaultFolded = !isWorking && card == null || tasks.now.all { it.done }
      TasksGroup(tasks, defaultFolded = defaultFolded, key = facts.threadId, nowMs = nowMs, actions = actions)
    }

    // Background running group (commands & subagents, reusing live-item controls where backed by a LiveItem)
    if (work.background.isNotEmpty() || facts.live?.emptyLine == true) {
      BackgroundGroup(facts.threadId, work.background, facts.live, facts.waitingBackgroundKeys, nowMs, actions)
    }

    // Waiting messages group (NO "Send now" when held until user answers: #109 & Why.md)
    if (work.waiting.isNotEmpty()) {
      WaitingMessagesGroup(facts.threadId, work.waiting, facts.queueHold, facts.takesNoMessage, narrow, nowMs, actions)
    }

    // Ended background commands & subagents (folded by default, reusing live-item controls where available)
    if (work.ended.isNotEmpty()) {
      EndedGroup(facts.threadId, work.ended, facts.live, nowMs, actions)
    }

    // Left open in earlier turns (folded by default, with per-thread Clear cutoff)
    val leftOpen = tasks?.leftOpen.orEmpty()
    if (leftOpen.isNotEmpty()) {
      EarlierTasksGroup(facts.threadId, leftOpen, tasks?.leftOpenOverflow ?: 0, actions)
    }

    // GitHub waits
    if (facts.waits.isNotEmpty()) {
      WaitGroup(facts.waits, actions)
    }
  }
}

/** J2 Ask box: shows the complete retained, masked command (scrolling when very long) and leads to chat ("Show in chat"). */
@Composable
private fun AskBox(card: NeedsYou, actions: DetailsActions) {
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val commandText = card.fullCode ?: card.code
  val heading = when {
    commandText != null && card.lead == "Run" -> "Allow this command?"
    else -> card.lead
  }
  Column(
    Modifier.fillMaxWidth().background(Kit.colors.surfaceIsland, shape).border(KitStroke, Kit.colors.warning, shape).padding(S.s2),
    verticalArrangement = Arrangement.spacedBy(S.s1_5),
  ) {
    Text(heading, color = Kit.colors.ink, style = Kit.type.bodyStrong)
    commandText?.let { cmd ->
      Box(
        Modifier.fillMaxWidth().heightIn(max = ASK_MAX_H_PX.dp)
          .background(Kit.colors.surfaceControl, RoundedCornerShape(KitRadius.dp.control))
          .verticalScroll(rememberScrollState())
          .padding(horizontal = S.s1_5, vertical = S.s1),
      ) {
        Text(cmd, color = Kit.colors.ink, style = Kit.type.code)
      }
    }
    KitButton("Show in chat", { actions.showInThread(card.key) })
  }
}

@Composable
private fun StepPill(text: String, command: Boolean, elapsed: String, onClick: (() -> Unit)?) {
  val ground = Kit.colors.successSurface ?: Kit.colors.surfaceControl
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val borderMod = if (Kit.colors.successSurface == null) Modifier.border(KitStroke, Kit.colors.border, shape) else Modifier
  val clickMod = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
  Row(
    Modifier.fillMaxWidth().clip(shape).background(ground, shape).then(borderMod).then(clickMod).padding(horizontal = S.s2, vertical = S.s1),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(S.s1_5),
  ) {
    KitRing(RingKind.Live, Kit.colors.success, Kit.size.icon, turning = true, identity = text)
    Text(
      text,
      color = Kit.colors.ink,
      style = if (command) Kit.type.code else Kit.type.body,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
    if (elapsed.isNotEmpty()) {
      Text(elapsed, color = Kit.colors.success, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
    }
  }
}

@Composable
private fun TasksGroup(tasks: WorkTasks, defaultFolded: Boolean, key: String?, nowMs: Long, actions: DetailsActions) {
  val (open, toggle) = rememberGroupOpen(key, "tasks", defaultOpen = !defaultFolded, actions = actions)
  val doneCount = tasks.now.count { it.done }
  val total = tasks.now.size
  val fraction = if (total > 0) doneCount.toFloat() / total else 0f
  val state = rememberRowShown()
  val desc = "Tasks, $doneCount of $total, ${if (open) "expanded" else "collapsed"}"
  Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
    Row(
      Modifier.fillMaxWidth()
        .kitFocusRing(state.partShown().ring, RoundedCornerShape(KitRadius.dp.control))
        .kitPress(state, desc, Role.Button, true, onClick = toggle)
        .padding(vertical = S.s0_5),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(S.s1_5),
    ) {
      FoldChevron(open = open, color = Kit.colors.inkMuted)
      Text("Tasks", color = Kit.colors.inkMuted, style = Kit.type.secondary)
      Text("· $doneCount of $total", color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum)
      Spacer(Modifier.weight(1f))
      // Compact task progress meter (board J1)
      Box(Modifier.size(METER_W, METER_H).clip(RoundedCornerShape(S.s0_5)).background(Kit.colors.surfaceControl)) {
        Box(Modifier.fillMaxWidth(fraction).height(METER_H).background(Kit.colors.success))
      }
    }
    if (open) {
      Column(Modifier.padding(start = S.s1), verticalArrangement = Arrangement.spacedBy(S.s1)) {
        if (doneCount > 0) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
            MiniTick(Kit.colors.success)
            Text("$doneCount done", color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum)
          }
        }
        for (task in tasks.now) {
          if (task.done) continue
          val taskElapsed = task.since?.takeIf { task.running }?.let { shortElapsed(((nowMs - it) / 1000).coerceAtLeast(0)) }
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
            KitRing(
              if (task.running) RingKind.Live else RingKind.Closed,
              if (task.running) Kit.colors.success else Kit.colors.inkMuted,
              Kit.size.icon,
              turning = task.running,
              identity = task.text,
            )
            Text(
              task.text,
              color = if (task.running) Kit.colors.ink else Kit.colors.inkMuted,
              style = if (task.running) Kit.type.bodyStrong else Kit.type.secondary,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
            if (!taskElapsed.isNullOrEmpty()) {
              Text(taskElapsed, color = Kit.colors.success, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun BackgroundGroup(
  threadId: String?,
  items: List<WorkBackground>,
  live: LiveGroups?,
  waitingKeys: Set<String>,
  nowMs: Long,
  actions: DetailsActions,
) {
  val (fallbackOpen, fallbackToggle) = rememberGroupOpen(threadId, "background", defaultOpen = true, actions = actions)
  val hasLiveGroup = live != null
  val open = if (hasLiveGroup) !actions.live.groupFolded(LiveGroup.Background) else fallbackOpen
  val liveByKey = remember(live) { live?.background.orEmpty().associateBy { it.key } }
  val focusFirst = actions.live.focusFirst
  Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
    val headMod = if (items.isEmpty() && focusFirst != null) Modifier.focusRequester(focusFirst) else Modifier
    FoldGroupHead("Background", items.size.toString(), open, headMod) {
      if (hasLiveGroup) actions.live.toggleGroup(LiveGroup.Background) else fallbackToggle()
    }
    if (open) {
      if (items.isEmpty() && live?.emptyLine == true) {
        Text(detailsText("live.empty"), color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.padding(start = S.s4))
      }
      else {
        Column(Modifier.padding(start = S.s1), verticalArrangement = Arrangement.spacedBy(S.s1)) {
          for ((index, item) in items.withIndex()) {
            val rowFocus = if (index == 0) focusFirst else null
            val liveItem = liveByKey[item.key]
            val asks = item.key in waitingKeys || (liveItem != null && liveItem.toolKey in waitingKeys)
            if (liveItem != null) {
              LiveItemRow(liveItem, open = actions.live.itemOpen(liveItem.key), act = actions.live, focus = rowFocus, waiting = asks)
            }
            else {
              val elapsed = item.startedAt?.let { shortElapsed(((nowMs - it) / 1000).coerceAtLeast(0)) }.orEmpty()
              Row(
                Modifier.fillMaxWidth()
                  .then(if (rowFocus != null) Modifier.focusRequester(rowFocus) else Modifier)
                  .clip(RoundedCornerShape(KitRadius.dp.control))
                  .clickable { actions.showInThread(item.key) }
                  .padding(vertical = S.s0_5),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(S.s1_5),
              ) {
                FoldChevron(open = false, color = Kit.colors.inkMuted)
                KitRing(RingKind.Live, if (asks) Kit.colors.warning else Kit.colors.success, Kit.size.icon, turning = true, identity = item.key)
                j3.ui.chat.LineIcon(
                  if (item.kind == BackgroundKind.COMMAND) listOf("M2.5 4.5l3.5 3.5-3.5 3.5", "M8 11.5h5.5")
                  else listOf("M8 3.5a2.5 2.5 0 1 1 0 5 2.5 2.5 0 0 1 0-5z", "M3.5 13c.8-2 2.4-3 4.5-3s3.7 1 4.5 3"),
                  Kit.colors.inkMuted,
                )
                Text(
                  item.label,
                  color = Kit.colors.ink,
                  style = if (item.kind == BackgroundKind.COMMAND) Kit.type.code else Kit.type.secondary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f),
                )
                if (asks) {
                  Text("needs you", color = Kit.colors.warning, style = Kit.type.secondary, maxLines = 1, softWrap = false)
                }
                else if (elapsed.isNotEmpty()) {
                  Text(elapsed, color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun WaitingMessagesGroup(
  threadId: String?,
  messages: List<WorkMessage>,
  hold: QueueHold?,
  takesNoMessage: Boolean,
  narrow: Boolean,
  nowMs: Long,
  actions: DetailsActions,
) {
  val (open, toggle) = rememberGroupOpen(threadId, "waiting", defaultOpen = true, actions = actions)
  Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
    FoldGroupHead("Waiting messages", messages.size.toString(), open, onToggle = toggle)
    if (open) {
      Column(verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
        for (msg in messages) {
          val senderName = msg.from ?: "You"
          val age = if (msg.since > 0L) shortElapsed(((nowMs - msg.since) / 1000).coerceAtLeast(0)) else ""
          val (whenWords, warn) = when (msg.read) {
            WorkRead.AFTER_STEP -> "read after this step" to false
            WorkRead.AFTER_TURN -> "read after this turn" to false
            WorkRead.AFTER_ANSWER -> "held until you answer" to true
            WorkRead.HELD -> (if (hold == QueueHold.STOPPED) "held by your Stop" else "held") to true
          }
          val allowSendNow = sendsNow(msg.read, takesNoMessage)
          Row(Modifier.fillMaxWidth().padding(horizontal = S.s0_5), horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.Top) {
            if (msg.from == null) {
              val badgeShape = RoundedCornerShape(KitRadius.dp.control)
              Box(
                Modifier.padding(top = S.s0_5).size(USER_BADGE_PX.dp)
                  .background(Kit.colors.surfaceControl, badgeShape)
                  .border(KitStroke, Kit.colors.border, badgeShape),
                contentAlignment = Alignment.Center,
              ) {
                BasicText("Y", style = Kit.type.badge.copy(color = Kit.colors.inkMuted))
              }
            }
            else {
              Box(Modifier.padding(top = S.s0_5)) {
                AgentBadge(msg.fromAgent ?: "replay", senderName, size = BadgeSize.Inline)
              }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
              Text(msg.firstLine, color = Kit.colors.ink, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
              val meta = listOfNotNull(senderName, age.takeIf { it.isNotEmpty() }).joinToString(" ") + " · $whenWords"
              if (narrow) {
                Text(meta, color = if (warn) Kit.colors.warning else Kit.colors.inkMuted, style = Kit.type.secondaryTnum, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (allowSendNow) {
                  LinkText("Send now", small = true) { actions.sendQueuedNow(msg.id) }
                }
              }
              else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) {
                  Text(
                    meta,
                    color = if (warn) Kit.colors.warning else Kit.colors.inkMuted,
                    style = Kit.type.secondaryTnum,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                  )
                  if (allowSendNow) {
                    LinkText("Send now", small = true) { actions.sendQueuedNow(msg.id) }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun EndedGroup(threadId: String?, items: List<WorkBackground>, live: LiveGroups?, nowMs: Long, actions: DetailsActions) {
  val (open, toggle) = rememberGroupOpen(threadId, "ended", defaultOpen = false, actions = actions)
  val liveByKey = remember(live) { live?.ended.orEmpty().associateBy { it.key } }
  Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
    FoldGroupHead("Ended", items.size.toString(), open, onToggle = toggle)
    if (open) {
      Column(Modifier.padding(start = S.s1), verticalArrangement = Arrangement.spacedBy(S.s1)) {
        for (item in items) {
          val liveItem = liveByKey[item.key]
          if (liveItem != null) {
            LiveItemRow(liveItem, open = actions.live.itemOpen(liveItem.key), act = actions.live)
          }
          else {
            val stateWords = when (item.state) {
              BackgroundState.FINISHED -> item.exitCode?.let { "exit $it" } ?: "done"
              BackgroundState.FAILED -> item.exitCode?.let { "exit $it" } ?: "failed"
              BackgroundState.STOPPED -> "stopped"
              BackgroundState.GONE -> "end not known"
              BackgroundState.RUNNING -> ""
            }
            val ago = item.endedAt?.let { shortElapsed(((nowMs - it) / 1000).coerceAtLeast(0)) }
            val tail = listOfNotNull(stateWords.takeIf { it.isNotEmpty() }, ago).joinToString(" · ")
            Row(
              Modifier.fillMaxWidth().clip(RoundedCornerShape(KitRadius.dp.control)).clickable { actions.showInThread(item.key) }.padding(vertical = S.s0_5),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(S.s1_5),
            ) {
              when (item.state) {
                BackgroundState.FINISHED -> MiniTick(Kit.colors.success)
                BackgroundState.FAILED -> MiniCross(Kit.colors.danger)
                else -> KitRing(RingKind.Closed, Kit.colors.inkMuted, Kit.size.icon)
              }
              Text(
                item.label,
                color = Kit.colors.inkMuted,
                style = if (item.kind == BackgroundKind.COMMAND) Kit.type.code else Kit.type.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
              )
              if (tail.isNotEmpty()) {
                Text(tail, color = if (item.state == BackgroundState.FAILED) Kit.colors.danger else Kit.colors.inkMuted, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun EarlierTasksGroup(threadId: String?, tasks: List<j3.threads.WorkTask>, overflow: Int, actions: DetailsActions) {
  val (open, toggle) = rememberGroupOpen(threadId, "earlierTasks", defaultOpen = false, actions = actions)
  val countLabel = if (overflow > 0) "${tasks.size + overflow}" else tasks.size.toString()
  Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
      Box(Modifier.weight(1f)) {
        FoldGroupHead("Left open in earlier turns", countLabel, open, onToggle = toggle)
      }
      if (open) LinkText("Clear", small = true, onClick = actions.clearEarlierTasks)
    }
    if (open) {
      Column(Modifier.padding(start = S.s1), verticalArrangement = Arrangement.spacedBy(S.s1)) {
        if (overflow > 0) {
          Text("+$overflow older not shown", color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum)
        }
        for (task in tasks) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
            KitRing(RingKind.Closed, Kit.colors.inkMuted, Kit.size.icon)
            Text(task.text, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
          }
        }
      }
    }
  }
}

@Composable
private fun FoldGroupHead(label: String, count: String, open: Boolean, modifier: Modifier = Modifier, onToggle: () -> Unit) {
  val state = rememberRowShown()
  val desc = listOfNotNull(label, count.takeIf { it.isNotEmpty() }, if (open) "expanded" else "collapsed").joinToString(", ")
  Row(
    modifier.fillMaxWidth()
      .kitFocusRing(state.partShown().ring, RoundedCornerShape(KitRadius.dp.control))
      .kitPress(state, desc, Role.Button, true, onClick = onToggle)
      .padding(vertical = S.s0_5),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(S.s1_5),
  ) {
    FoldChevron(open = open, color = Kit.colors.inkMuted)
    Text(label, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    if (count.isNotEmpty()) Text("· $count", color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
  }
}

/** Card 2: Results (Checks, Files with expandable per-file list, Reviewer or Reviews, Related thread). Omitted when empty. */
@Composable
private fun ResultsCard(
  facts: DetailsFacts,
  threadFiles: List<ThreadFile>,
  actions: DetailsActions,
  narrow: Boolean,
  nowMs: Long,
) {
  val work = facts.work
  val hasChecks = work.checks != null
  val hasFiles = work.files != null || facts.changedFiles.isNotEmpty() || facts.changesProblem != null || threadFiles.isNotEmpty()
  val hasReviewer = work.reviewer != null && facts.reviewTarget == null
  val hasReviews = facts.reviewTarget != null
  val hasThread = work.threads.isNotEmpty()
  if (!hasChecks && !hasFiles && !hasReviewer && !hasReviews && !hasThread) return

  val resultKeys = buildList {
    if (hasChecks) add("Checks")
    if (hasFiles) add("Files")
    if (hasReviews) add("Reviews")
    else if (hasReviewer) add("Reviewer")
    if (hasThread) add("Thread")
  }
  val (filesOpen, toggleFiles) = rememberGroupOpen(facts.threadId, "files", defaultOpen = false, actions = actions)

  JoinedCard {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      val keyW = measuredColumnWidth(
        resultKeys,
        Kit.type.secondary,
        minWidth = if (narrow) KEY_W_NARROW_PX.dp else KEY_W_WIDE_PX.dp,
        maxWidth = maxWidth * 0.45f,
      )
      Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
        work.checks?.let { check -> ChecksRow(check, keyW, nowMs, actions) }
        if (hasFiles) {
          FilesRow(facts, threadFiles, keyW, narrow, filesOpen, onToggle = toggleFiles, actions = actions)
        }
        if (hasReviews) {
          val target = facts.reviewTarget!!
          KvRow("Reviews", keyW, narrow = false,
                value = { LinkText(target.title, small = true) { actions.openThread(target.threadId) } },
                trailing = {
                  val findingsText = when (target.findings) {
                    null -> ""
                    0 -> "no findings"
                    1 -> "1 finding"
                    else -> "${target.findings} findings"
                  }
                  if (findingsText.isNotEmpty()) Text(findingsText, color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
                })
        }
        else if (hasReviewer) {
          ReviewerResultRow(work.reviewer!!, facts, keyW, narrow, nowMs, actions)
        }
        work.threads.firstOrNull()?.let { rel ->
          val counts = "${rel.sent} sent · ${rel.received} back"
          KvRow("Thread", keyW, narrow = false,
                value = { LinkText(rel.title, small = true) { actions.openThread(rel.id) } },
                trailing = { Text(counts, color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false) })
        }
      }
    }
  }
}

@Composable
private fun ChecksRow(check: WorkCheck, keyW: Dp, nowMs: Long, actions: DetailsActions) {
  val age = check.at?.let { shortElapsed(((nowMs - it) / 1000).coerceAtLeast(0)) + " ago" }
  KvRow(
    key = "Checks", keyW = keyW, narrow = false,
    value = {
      Row(horizontalArrangement = Arrangement.spacedBy(S.s1), verticalAlignment = Alignment.CenterVertically) {
        Text(
          "${check.name} ${if (check.passed) "passed" else "failed"}",
          color = if (check.passed) Kit.colors.success else Kit.colors.danger,
          style = Kit.type.secondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f, fill = false),
        )
        if (!check.passed && check.exitCode != null) {
          Text("· exit ${check.exitCode}", color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
        }
      }
    },
    trailing = {
      if (!check.passed) LinkText("Show", small = true) { check.key?.takeIf { it.isNotEmpty() }?.let(actions.showInThread) ?: actions.openChanges() }
      else if (age != null) Text(age, color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
    },
  )
}

@Composable
private fun FilesRow(
  facts: DetailsFacts,
  threadFiles: List<ThreadFile>,
  keyW: Dp,
  narrow: Boolean,
  open: Boolean,
  onToggle: () -> Unit,
  actions: DetailsActions,
) {
  val wf = facts.work.files
  val problem = facts.changesProblem
  val expandable = facts.changedFiles.isNotEmpty() || threadFiles.isNotEmpty()
  var showAllChanged by remember(facts.threadId) { mutableStateOf(false) }
  val countState = rememberRowShown()
  val countDesc = if (expandable) "Files, ${if (open) "expanded" else "collapsed"}" else "Show changed files"
  Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
    KvRow(
      key = "Files", keyW = keyW, narrow = false,
      value = {
        Row(
          Modifier
            .kitFocusRing(countState.partShown().ring, RoundedCornerShape(KitRadius.dp.control))
            .kitPress(countState, countDesc, Role.Button, true, onClick = { if (expandable) onToggle() else actions.openChanges() }),
          horizontalArrangement = Arrangement.spacedBy(S.s1_5),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (wf != null) {
            val countWord = if (narrow) wf.count.toString() else if (wf.count == 1) "1 file" else "${wf.count} files"
            Text(countWord, color = Kit.colors.ink, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
            if (wf.totalsKnown && (wf.added > 0 || wf.removed > 0)) {
              Text("+${wf.added}", color = Kit.colors.success, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
              Text("−${wf.removed}", color = Kit.colors.danger, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
            }
          }
          else if (problem != null) {
            KitTooltip(problem) {
              Text("changes not read", color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
          else {
            val count = if (facts.changedFiles.isNotEmpty()) facts.changedFiles.size else threadFiles.size
            Text(
              if (count == 1) "1 file" else "$count files",
              color = Kit.colors.ink,
              style = Kit.type.secondaryTnum,
              maxLines = 1,
              softWrap = false,
            )
          }
        }
      },
      trailing = { LinkText("Show", small = true, onClick = if (wf != null || problem != null) actions.openChanges else onToggle) },
    )
    if (open) {
      if (facts.changedFiles.isNotEmpty()) {
        val visible = if (showAllChanged) facts.changedFiles else facts.changedFiles.take(12)
        val hidden = facts.changedFiles.size - visible.size
        Column(Modifier.padding(start = S.s4), verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
          for (file in visible) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
              Text(file.path.substringAfterLast('/'), color = Kit.colors.ink, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
              Row(horizontalArrangement = Arrangement.spacedBy(S.s1)) {
                Text("+${file.added}", color = Kit.colors.success, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
                Text("−${file.removed}", color = Kit.colors.danger, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
              }
            }
          }
          if (hidden > 0) {
            LinkText("Show all ($hidden more)", small = true) { showAllChanged = true }
          }
          else if (showAllChanged && facts.changedFiles.size > 12) {
            LinkText("Show fewer", small = true) { showAllChanged = false }
          }
          if (facts.changesNotListed > 0) {
            LinkText("+ ${facts.changesNotListed} more in Changes", small = true, onClick = actions.openChanges)
          }
        }
      }
      if (threadFiles.isNotEmpty()) {
        Box(Modifier.fillMaxWidth().padding(start = S.s2)) { ThreadFilesBody(facts, actions, threadFiles) }
      }
    }
  }
}

@Composable
private fun ReviewerResultRow(
  reviewer: WorkReviewer,
  facts: DetailsFacts,
  keyW: Dp,
  narrow: Boolean,
  nowMs: Long,
  actions: DetailsActions,
) {
  val host = j3.ui.LocalHostPanel.current
  var triggerBounds by remember { mutableStateOf<Rect?>(null) }
  val agentId = reviewer.agentId
  val agentName = agentId?.let { AgentDefinitions.byId(it)?.name ?: it } ?: "None"
  val hasChanges = (facts.work.files?.count ?: facts.changedFiles.size) > 0
  val runningAge = reviewer.since?.takeIf { reviewer.state == WorkReview.RUNS }?.let { shortElapsed(((nowMs - it) / 1000).coerceAtLeast(0)) }
  val baseRight = reviewerRightAction(reviewer, hasChanges, facts.reviewerSignIn, runningAge)
  val right = if (reviewer.state == WorkReview.CHOSEN && !hasChanges && facts.changesProblem != null) {
    baseRight.copy(label = "changes not read", clickable = false, tip = facts.changesProblem)
  }
  else baseRight

  val triggerState = rememberRowShown()
  val triggerContent: @Composable () -> Unit = {
    Row(
      Modifier
        .onGloballyPositioned { triggerBounds = it.boundsInRoot() }
        .kitFocusRing(triggerState.partShown().ring, RoundedCornerShape(KitRadius.dp.control))
        .kitPress(triggerState, "Reviewer: $agentName", Role.Button, true, onClick = { actions.pickReviewer(host(), triggerBounds) })
        .padding(end = S.s1, top = S.s0_5, bottom = S.s0_5),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(S.s1),
    ) {
      if (agentId != null) AgentBadge(agentId, agentName, size = BadgeSize.Inline)
      Text(agentName, color = if (agentId == null) Kit.colors.inkMuted else Kit.colors.ink, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
      FoldChevron(open = true, color = Kit.colors.inkMuted, modifier = Modifier.size(j3.ui.kit.TRIGGER_CHEVRON.dp))
    }
  }

  val rightContent: @Composable () -> Unit = {
    if (right.label.isNotEmpty()) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1)) {
        val actionClick: () -> Unit = {
          when (reviewer.state) {
            WorkReview.CHOSEN -> actions.startReview()
            WorkReview.RUNS, WorkReview.ENDED -> facts.reviewThreadId?.let(actions.openThread)
            WorkReview.CANNOT -> if (facts.reviewerSignIn && agentId != null) actions.signInReviewer(agentId) else actions.pickReviewer(host(), triggerBounds)
            WorkReview.NONE -> Unit
          }
        }
        KitTooltip(right.tip.orEmpty(), enabled = !right.tip.isNullOrBlank()) {
          if (right.clickable) LinkText(right.label, small = true, onClick = actionClick)
          else Text(right.label, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, softWrap = false)
        }
        if (right.stopIcon) {
          GlyphButton("Stop the review", stopSquare, box = IconButtonSize.Row.px.dp, picture = Kit.size.icon.dp, ink = Kit.colors.inkMuted) {
            facts.reviewThreadId?.let(actions.stopReview)
          }
        }
        if (right.againIcon) {
          GlyphButton("Review again", againGlyph, box = IconButtonSize.Row.px.dp, picture = Kit.size.icon.dp, ink = Kit.colors.inkMuted, onClick = actions.reviewAgain)
        }
      }
    }
  }

  KvRow("Reviewer", keyW, narrow = narrow && right.label.isNotEmpty(), value = triggerContent, trailing = rightContent)
}

@Composable
private fun KvRow(
  key: String,
  keyW: Dp,
  narrow: Boolean,
  value: @Composable () -> Unit,
  trailing: @Composable () -> Unit,
) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      Text(key, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(keyW))
      Box(Modifier.weight(1f)) { value() }
      if (!narrow) trailing()
    }
    if (narrow) {
      Box(Modifier.padding(start = keyW + S.s2)) { trailing() }
    }
  }
}

/** Card 3: Project on one line (square + name + branch · checkout + folder buttons) and compact commands row (J1, J4). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectCard(threadId: String?, space: Workspace, actions: DetailsActions, showIcons: Boolean) {
  val project = space.rows.firstOrNull { it.name == "Project" }
  val place = space.rows.firstOrNull { it.name == "Place" }
  val folder = space.rows.firstOrNull { it.name == "Folder" }
  val branch = space.rows.firstOrNull { it.name == "Branch" }?.value ?: space.checkoutBranch
    ?: place?.dim?.takeIf { it.startsWith("· ") }?.removePrefix("· ")
  val meta = listOfNotNull(branch, place?.value).joinToString(" · ")
  val folderTip = folder?.tip ?: space.folder
  var menuOpen by remember(threadId, space.folder) { mutableStateOf(false) }

  JoinedCard {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
      project?.dot?.let { Box(Modifier.size(PROJECT_DOT_PX.dp).background(Kit.colors.projects[it], RoundedCornerShape(S.s0_5))) }
      Box(Modifier.weight(1f)) {
        KitTooltip(folderTip) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
            Text(project?.value ?: "Project", color = Kit.colors.ink, style = Kit.type.bodyStrong, maxLines = 1, softWrap = false)
            if (meta.isNotEmpty()) {
              Text(meta, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
          }
        }
      }
      if (showIcons) {
        GlyphButton(detailsText("project.terminal"), terminalGlyph, box = IconButtonSize.Row.px.dp, onClick = actions.openTerminal)
        GlyphButton(detailsText("project.folder"), folderGlyph, box = IconButtonSize.Row.px.dp, onClick = actions.showFolder)
        GlyphButton("Folder actions", moreDotsGlyph, box = IconButtonSize.Row.px.dp) { menuOpen = !menuOpen }
      }
      else {
        GlyphButton("Folder actions", moreDotsGlyph, box = IconButtonSize.Row.px.dp) { menuOpen = !menuOpen }
      }
    }
    if (menuOpen) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s3), verticalArrangement = Arrangement.spacedBy(S.s1)) {
        if (!showIcons) {
          LinkText("Terminal", small = true) { menuOpen = false; actions.openTerminal() }
          LinkText("Show in Finder", small = true) { menuOpen = false; actions.showFolder() }
        }
        LinkText("Copy path", small = true) { menuOpen = false; actions.copyPath() }
      }
    }
    space.note?.let { Text(it, style = Kit.type.secondary, color = Kit.colors.warning) }
    space.problem?.let { Text(it, style = Kit.type.secondary, color = Kit.colors.danger) }
    ProjectCommandsStrip(threadId, space, actions)
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectCommandsStrip(threadId: String?, space: Workspace, actions: DetailsActions) {
  if (space.commands.isEmpty()) {
    if (space.canSetUp && (space.commandsNote != null || space.problem != null)) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
        space.commandsNote?.let { Text(it, style = Kit.type.secondary, color = Kit.colors.inkMuted) }
        LinkText(detailsText(if (space.problem == null) "project.setup" else "project.edit"), small = true, onClick = actions.setUpCommands)
      }
    }
    return
  }
  val (expanded, toggleExpanded) = rememberGroupOpen(threadId, "commands", defaultOpen = false, actions = actions)
  val hasMore = space.commands.size > 2
  FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalArrangement = Arrangement.spacedBy(S.s1)) {
    for ((index, row) in space.commands.withIndex()) {
      if (!expanded && row.terminal == null && index >= 2) continue
      val running = row.terminal != null
      val label = detailsText(if (running) "project.stop" else "project.run").format(row.name)
      val state = rememberRowShown()
      val shown = state.partShown()
      val shape = RoundedCornerShape(KitRadius.dp.control)
      val ink = if (running) Kit.colors.danger else Kit.colors.success
      val bg = if (shown.hovered || shown.pressed) Kit.colors.selection else Kit.colors.surfaceControl
      KitTooltip("$label\n${row.command}") {
        Row(
          Modifier.height(Kit.size.controlH.dp).kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON).background(bg, shape)
            .kitPress(state, label, Role.Button, true, onClick = { if (running) actions.stopCommand(row) else actions.runCommand(row) })
            .padding(horizontal = S.s2),
          horizontalArrangement = Arrangement.spacedBy(S.s1),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Canvas(Modifier.size(Kit.size.icon.dp)) { if (running) stopSquare(ink) else runTriangle(ink) }
          Text(row.name, style = Kit.type.secondary, color = Kit.colors.ink, maxLines = 1, softWrap = false)
        }
      }
    }
    Box(Modifier.align(Alignment.CenterVertically)) {
      if (hasMore) {
        LinkText(detailsText(if (expanded) "project.hideCommands" else "project.commands"), small = true, onClick = toggleExpanded)
      }
      else {
        LinkText(detailsText("project.commands"), small = true, onClick = actions.setUpCommands)
      }
    }
    if (hasMore && expanded) {
      Box(Modifier.align(Alignment.CenterVertically)) {
        LinkText(detailsText("project.edit"), small = true, onClick = actions.setUpCommands)
      }
    }
  }
}

private class CardSection(val id: BlockId, val open: Boolean, val content: @Composable () -> Unit)

@Composable
private fun CardHairline() {
  Box(
    Modifier.testTag("k3-hairline").fillMaxWidth().padding(vertical = S.s0_5).height(KitStroke).background(Kit.colors.border),
  )
}

internal fun snapshotCompareSaid(turn: String): String =
  if (turn.equals("Start", ignoreCase = true)) "Compare start with now" else "Compare ${turn.lowercase()} with now"

internal fun snapshotRestoreSaid(turn: String): String =
  if (turn.equals("Start", ignoreCase = true)) "Go back to start" else "Go back to before ${turn.lowercase()}"

/**
 * K3 reference cards under the project card: one card for the agent (head + Usage + Agent setup) and one card for
 * the thread (Notes + Snapshots + Thread info). Closed rows have no hairlines; an open section has a bold ink title
 * and a hairline above and below it inside the card (never at the card's own top or bottom edge).
 */
@Composable
private fun ReferenceCards(facts: DetailsFacts, folded: Set<String>, actions: DetailsActions, narrow: Boolean) {
  fun refOpen(id: BlockId): Boolean = actions.groupOpen?.invoke("ref:${id.name}", id.name !in folded) ?: (id.name !in folded)
  fun toggleRef(id: BlockId) {
    val toggle = actions.toggleGroup
    if (toggle != null) toggle("ref:${id.name}", id.name !in folded) else actions.toggle(id)
  }

  val agentRow = facts.thread.firstOrNull { it.name == "Agent" }
  val resolvedAgentName = facts.agentName?.takeIf { it.isNotBlank() }
    ?: facts.setup?.agent?.takeIf { it.isNotBlank() }
    ?: agentRow?.value?.takeIf { it.isNotBlank() }
  val resolvedAgentId = facts.agentId?.takeIf { it.isNotBlank() || resolvedAgentName != null && it.isEmpty() }
    ?: agentRow?.agent?.takeIf { it.isNotBlank() }
    ?: resolvedAgentName?.lowercase().orEmpty()
  val modelRow = facts.thread.firstOrNull { it.name == "Model" && it.dim.isEmpty() && it.link == null && it.action == null }
  val modelInHead = modelRow?.value?.takeIf { it.isNotBlank() }.orEmpty()
  val headShowsAgent = resolvedAgentName != null
  val headShowsModel = headShowsAgent && modelInHead.isNotEmpty()

  // Card 4 (K3): Agent card — badge + name (strong, ellipsized) + model/effort (muted, readable share), then Usage and Agent setup.
  val agentSections = buildList {
    facts.usage?.let { usage ->
      val open = refOpen(BlockId.USAGE)
      add(CardSection(BlockId.USAGE, open) {
        val turnVal = usage.grid.firstOrNull { it.name == "This turn" && it.value != "not reported" }?.value
        val contextPair = if (usage.used != null && usage.size != null) "${usage.used} ${usage.size}" else null
        val summary = if (narrow) {
          contextPair ?: turnVal?.let { "turn $it" } ?: usage.summary
        }
        else {
          listOfNotNull(turnVal?.let { "turn $it" }, contextPair).joinToString(" · ").ifEmpty { usage.summary }
        }
        RefRow(
          "Usage", summary, open = open, onToggle = { toggleRef(BlockId.USAGE) },
          extraTrailing = usage.percent?.let { pct ->
            {
              Box(Modifier.size(METER_W, METER_H).clip(RoundedCornerShape(S.s0_5)).background(Kit.colors.surfaceControl)) {
                val fill = when (j3.usage.meterLevel(pct)) {
                  j3.usage.MeterLevel.NORMAL -> Kit.colors.accent
                  j3.usage.MeterLevel.HIGH -> Kit.colors.warning
                  j3.usage.MeterLevel.FULL -> Kit.colors.danger
                }
                Box(Modifier.fillMaxWidth((pct / 100f).coerceIn(0f, 1f)).height(METER_H).background(fill))
              }
            }
          },
        ) {
          val usageKeys = buildList {
            if (usage.used != null && usage.size != null) add("Context")
            for (row in usage.grid) if (row.value != "not reported") add(row.name)
          }
          BoxWithConstraints(Modifier.fillMaxWidth().padding(start = S.s4 + S.s1_5, bottom = S.s1)) {
            val usageKeyW = measuredColumnWidth(usageKeys, Kit.type.secondary, minWidth = KV_KEY_W_PX.dp, maxWidth = maxWidth * 0.45f)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s1)) {
              if (usage.used != null && usage.size != null) {
                SimpleKv("Context", "${usage.used} ${usage.size}", usageKeyW)
              }
              for (row in usage.grid) {
                if (row.value == "not reported") continue
                SimpleKv(row.name, listOf(row.value, row.dim).filter { it.isNotBlank() }.joinToString(" "), usageKeyW)
              }
              for (line in usage.lines) Text(line, color = Kit.colors.ink, style = Kit.type.secondary)
              usage.command?.let { LinkText("Account limits", small = true, onClick = actions.askUsage) }
            }
          }
        }
      })
    }

    facts.setup?.let { setup ->
      val open = refOpen(BlockId.SETUP)
      add(CardSection(BlockId.SETUP, open) {
        val skillsCount = setup.groups.firstOrNull { it.group == SetupGroup.SKILLS }?.count ?: 0
        val summary = if (open) "" else if (skillsCount > 0) "$skillsCount ${if (skillsCount == 1) "skill" else "skills"}" else ""
        RefRow(
          "Agent setup", summary, open = open, onToggle = { toggleRef(BlockId.SETUP) },
          extraTrailing = if (!open) null else {
            {
              Row(horizontalArrangement = Arrangement.spacedBy(S.s0_5), verticalAlignment = Alignment.CenterVertically) {
                if (setup.folder != null) GlyphButton("Open the agent's setup folder", folderGlyph, box = IconButtonSize.Row.px.dp, onClick = actions.openSetupFolder)
                if (setup.cli != null) GlyphButton("Manage in a terminal", terminalGlyph, box = IconButtonSize.Row.px.dp, onClick = actions.manageSetup)
                GlyphButton("Read again", againGlyph, box = IconButtonSize.Row.px.dp, onClick = actions.readSetupAgain)
              }
            }
          },
        ) {
          K3SetupBody(facts.threadId.orEmpty(), setup, actions)
        }
      })
    }
  }

  if (headShowsAgent || agentSections.isNotEmpty()) {
    JoinedCard(Modifier.testTag("k3-agent-card")) {
      if (headShowsAgent) {
        val fullHead = listOf(resolvedAgentName!!, modelInHead).filter { it.isNotEmpty() }.joinToString(" · ")
        KitTooltip(fullHead) {
          Row(
            Modifier.fillMaxWidth().heightIn(min = Kit.size.row1.dp).padding(horizontal = S.s1)
              .semantics(mergeDescendants = true) { contentDescription = fullHead },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(S.s2),
          ) {
            AgentBadge(resolvedAgentId, resolvedAgentName, size = BadgeSize.Inline)
            BoxWithConstraints(Modifier.weight(1f)) {
              val headMaxW = maxWidth
              if (modelInHead.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s2)) {
                  Text(
                    resolvedAgentName,
                    color = Kit.colors.ink,
                    style = Kit.type.bodyStrong,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = headMaxW * 0.58f),
                  )
                  Text(
                    modelInHead,
                    color = Kit.colors.inkMuted,
                    style = Kit.type.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                  )
                }
              }
              else {
                Text(
                  resolvedAgentName,
                  color = Kit.colors.ink,
                  style = Kit.type.bodyStrong,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.fillMaxWidth(),
                )
              }
            }
          }
        }
      }
      agentSections.forEachIndexed { index, section ->
        val prevOpen = index > 0 && agentSections[index - 1].open
        val hasAbove = index > 0 || headShowsAgent
        if (hasAbove && (section.open || prevOpen)) CardHairline()
        androidx.compose.runtime.key(section.id) { section.content() }
      }
    }
  }

  // Card 5 (K3): Thread card — Notes, Snapshots, Thread info.
  val holds = facts.workspace?.rows.orEmpty().filter { it.name == "Holds" || it.name == "Waits for" }
  val rawInfoRows = facts.thread.filterNot { it.name == "Reviewer" } + holds
  val displayInfoRows = rawInfoRows.filterNot { row ->
    (headShowsAgent && row.name == "Agent" && row.dim.isEmpty() && row.link == null && row.action == null) ||
      (headShowsModel && row.name == "Model" && row.dim.isEmpty() && row.link == null && row.action == null)
  }

  val threadSections = buildList {
    facts.notes?.let { notes ->
      val open = refOpen(BlockId.NOTES)
      add(CardSection(BlockId.NOTES, open) {
        val summary = if (!notes.kept) "None yet"
        else if (narrow) notes.fact.split(" · ").firstOrNull { it.endsWith("open") } ?: notes.fact
        else notes.fact
        RefRow("Notes", summary, open = open, onToggle = { toggleRef(BlockId.NOTES) }) {
          val notesKeys = buildList {
            if (notes.decisionItems.isNotEmpty()) add("Decision")
            if (notes.openItems.isNotEmpty()) add("Open")
          }
          BoxWithConstraints(Modifier.fillMaxWidth().padding(start = S.s4 + S.s1_5, bottom = S.s1)) {
            val notesKeyW = measuredColumnWidth(notesKeys, Kit.type.secondary, minWidth = KV_KEY_W_PX.dp, maxWidth = maxWidth * 0.45f)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s1)) {
              for (item in notes.decisionItems) {
                SimpleKv("Decision", item, notesKeyW)
              }
              for (item in notes.openItems) {
                SimpleKv("Open", item, notesKeyW)
              }
              LinkText("Open notes", small = true, onClick = actions.openNotes)
            }
          }
        }
      })
    }

    facts.snapshots?.takeIf { it.rows.isNotEmpty() }?.let { snaps ->
      val open = refOpen(BlockId.SNAPSHOTS)
      add(CardSection(BlockId.SNAPSHOTS, open) {
        val totalSnaps = snaps.rows.size + snaps.older
        RefRow("Snapshots", totalSnaps.toString(), open = open, onToggle = { toggleRef(BlockId.SNAPSHOTS) }) {
          val turnColW = measuredColumnWidth(snaps.rows.map { it.turn }, Kit.type.secondaryTnum)
          Column(Modifier.fillMaxWidth().padding(start = S.s4 + S.s1_5, bottom = S.s1), verticalArrangement = Arrangement.spacedBy(S.s1)) {
            for (row in snaps.rows) {
              val cmpState = rememberRowShown()
              val cmpSaid = snapshotCompareSaid(row.turn)
              val cmpTip = snaps.whyNotCompare?.let { "$cmpSaid. $it" } ?: cmpSaid
              val restoreSaid = snapshotRestoreSaid(row.turn)
              Row(
                Modifier.fillMaxWidth().padding(end = S.s1),
                horizontalArrangement = Arrangement.spacedBy(S.s2),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Box(Modifier.weight(1f)) {
                  KitTooltip(cmpTip) {
                    Row(
                      Modifier.fillMaxWidth()
                        .kitFocusRing(cmpState.partShown().ring, RoundedCornerShape(KitRadius.dp.control))
                        .kitPress(cmpState, cmpSaid, Role.Button, snaps.whyNotCompare == null, onClick = { actions.compareSnapshot(row.index) }),
                      horizontalArrangement = Arrangement.spacedBy(S.s2),
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Text(row.turn, color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false, modifier = Modifier.width(turnColW))
                      Text(row.what, color = Kit.colors.ink, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    }
                  }
                }
                LinkText("Go back", small = true, enabled = snaps.whyNotRestore == null, said = restoreSaid) { actions.restoreSnapshot(row.index) }
              }
            }
            if (snaps.older > 0) {
              Text("${snaps.older} older", color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum)
            }
          }
        }
      })
    }

    if (displayInfoRows.isNotEmpty()) {
      val open = refOpen(BlockId.THREAD)
      add(CardSection(BlockId.THREAD, open) {
        val modeSummary = rawInfoRows.firstOrNull { it.name == "Mode" }?.value?.takeIf { it.isNotBlank() }
        val turnsSummary = rawInfoRows.firstOrNull { it.name == "Turns" }?.value?.toIntOrNull()?.let { "$it ${if (it == 1) "turn" else "turns"}" }
        val summary = modeSummary ?: turnsSummary ?: ""
        RefRow("Thread info", summary, open = open, onToggle = { toggleRef(BlockId.THREAD) }) {
          Box(Modifier.fillMaxWidth().padding(start = S.s4 + S.s1_5, bottom = S.s1)) {
            Facts(displayInfoRows, onLink = { link ->
              if (link.asksAgain) actions.askAgain() else link.opens?.let(actions.openThread) ?: actions.versionLink(link)
            }) { action, _, _ ->
              if (action == "label") actions.pickLabel()
            }
          }
        }
      })
    }
  }

  if (threadSections.isNotEmpty()) {
    JoinedCard(Modifier.testTag("k3-thread-card")) {
      threadSections.forEachIndexed { index, section ->
        val prevOpen = index > 0 && threadSections[index - 1].open
        if (index > 0 && (section.open || prevOpen)) CardHairline()
        androidx.compose.runtime.key(section.id) { section.content() }
      }
    }
  }
}

/** K3 Agent setup body: missing-files card, indented group rows with right-aligned counts ("28 · 3 used here" for Skills), and double-indented leaf rows. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun K3SetupBody(threadId: String, setup: Setup, actions: DetailsActions) {
  var toggled by remember(threadId) { mutableStateOf<Map<SetupGroup, Boolean>>(emptyMap()) }
  var expanded by remember(threadId) { mutableStateOf<Set<SetupGroup>>(emptySet()) }
  var moved by remember(threadId, setup.groups) { mutableStateOf<Set<Path>>(emptySet()) }
  val indent1 = S.s4 + S.s1_5
  val indent2 = S.s8 + S.s3
  Column(Modifier.fillMaxWidth().padding(bottom = S.s0_5), verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
    if (setup.missing.isNotEmpty()) {
      val shape = RoundedCornerShape(KitRadius.dp.card)
      Column(
        Modifier.fillMaxWidth().padding(start = indent1, top = S.s1, bottom = S.s1)
          .background(Kit.colors.surfaceIsland, shape).border(KitStroke, Kit.colors.border, shape)
          .padding(horizontal = S.s2, vertical = S.s1_5),
        verticalArrangement = Arrangement.spacedBy(S.s1),
      ) {
        Text(missingLine(setup.missing.size), style = Kit.type.secondary, color = Kit.colors.ink)
        Text(setup.missing.joinToString(" · "), color = Kit.colors.inkMuted, style = Kit.type.code)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s3)) {
          LinkText("Copy now", small = true) { actions.copySetupFiles(setup.missing) }
          LinkText("Always for this project", small = true) { actions.alwaysCopySetupFiles(setup.missing) }
        }
      }
    }
    for (group in setup.groups) {
      val closed = toggled[group.group] ?: groupClosedAtFirst(group.group)
      val usedCount = if (group.group == SetupGroup.SKILLS) group.rows.count { skillUsed(it, setup.used) } else 0
      val countText = if (group.group == SetupGroup.SKILLS && usedCount > 0) "${group.count} · $usedCount used here" else group.count.toString()
      val state = rememberRowShown()
      val groupNote = if (group.group == SetupGroup.COMMANDS) detailsText("setup.commands") else null
      val desc = listOfNotNull(group.title, group.count.toString(), if (closed) "collapsed" else "expanded", groupNote).joinToString(", ")
      Column(Modifier.fillMaxWidth()) {
        Row(
          Modifier.fillMaxWidth().height(Kit.size.row1.dp)
            .kitFocusRing(state.partShown().ring, RoundedCornerShape(KitRadius.dp.control))
            .kitPress(state, desc, Role.Button, true, onClick = { toggled = toggled + (group.group to !closed) })
            .padding(start = indent1, end = S.s1),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(S.s1_5),
        ) {
          FoldChevron(open = !closed, color = Kit.colors.inkMuted)
          Text(group.title, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
          Text(countText, color = Kit.colors.inkMuted, style = Kit.type.secondaryTnum, maxLines = 1, softWrap = false)
        }
        if (!closed) {
          val (rows, more) = shownRows(if (group.group == SetupGroup.SKILLS) usedFirst(group.rows, setup.used) else group.rows, group.group in expanded)
          BoxWithConstraints(Modifier.fillMaxWidth()) {
            val sourceMaxW = (maxWidth - indent2 - S.s1).coerceAtLeast(S.s8) * 0.4f
            Column(Modifier.fillMaxWidth()) {
              for ((index, row) in rows.withIndex()) {
                val gone = row.file != null && row.file in moved
                val file = row.file?.takeIf { !gone }
                val source = if (gone) "moved" else sourceShown(group.group, row.source)
                val name = setupName(group.group, row.name, index)
                val detail = setupDetail(group.group, row.detail)
                val isUsed = group.group == SetupGroup.SKILLS && skillUsed(row, setup.used)
                val tipText = listOf(name, source, detail).filter { it.isNotBlank() }.joinToString("\n")
                val spoken = listOfNotNull(
                  name,
                  source.takeIf { it.isNotEmpty() },
                  detail.takeIf { it.isNotEmpty() },
                  if (isUsed) "used here" else null,
                ).joinToString(", ")
                val rowState = rememberRowShown()
                val interactMod = if (file != null) {
                  Modifier
                    .kitFocusRing(rowState.partShown().ring, RoundedCornerShape(KitRadius.dp.control))
                    .kitPress(rowState, spoken, Role.Button, true, onClick = {
                      actions.openSetupFile(SetupFile(group.group, file, group.roots)) { moved = moved + file }
                    })
                }
                else {
                  Modifier
                    .onFocusChanged { rowState.focused = it.isFocused }
                    .focusable(interactionSource = rowState.source)
                    .kitFocusRing(rowState.partShown().ring, RoundedCornerShape(KitRadius.dp.control))
                    .semantics(mergeDescendants = true) { contentDescription = spoken }
                }
                Box(Modifier.fillMaxWidth()) {
                  KitTooltip(tipText, enabled = tipText.isNotEmpty()) {
                    Row(
                      Modifier.fillMaxWidth().height(Kit.size.row1.dp).padding(start = indent2, end = S.s1).then(interactMod),
                      horizontalArrangement = Arrangement.spacedBy(S.s1_5),
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                          name,
                          style = Kit.type.secondary,
                          color = if (file != null) Kit.colors.link else Kit.colors.ink,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                          modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isUsed) {
                          Box(Modifier.size(S.s1_5).background(Kit.colors.success, CircleShape))
                        }
                      }
                      if (source.isNotEmpty()) {
                        Text(
                          source,
                          color = Kit.colors.inkMuted,
                          style = Kit.type.secondary,
                          maxLines = 1,
                          softWrap = false,
                          overflow = TextOverflow.Ellipsis,
                          textAlign = TextAlign.End,
                          modifier = Modifier.widthIn(max = sourceMaxW),
                        )
                      }
                    }
                  }
                  if (rowState.partShown().ring && tipText.isNotEmpty()) {
                    Popup(alignment = Alignment.BottomStart) {
                      KitTooltipBody(tipText)
                    }
                  }
                }
              }
            }
          }
          if (more > 0) {
            Row(Modifier.fillMaxWidth().height(Kit.size.row1.dp).padding(start = indent2, end = S.s1), verticalAlignment = Alignment.CenterVertically) {
              LinkText("Show $more more", small = true) { expanded = expanded + group.group }
            }
          }
          group.note?.let {
            Text("Names only. $it", color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.padding(start = indent2, top = S.s0_5, bottom = S.s0_5))
          }
        }
      }
    }
  }
}

@Composable
private fun RefRow(
  label: String,
  summary: String,
  open: Boolean,
  onToggle: () -> Unit,
  extraTrailing: (@Composable () -> Unit)? = null,
  body: @Composable () -> Unit,
) {
  val state = rememberRowShown()
  val desc = listOfNotNull(label, if (open) "expanded" else "collapsed", summary.takeIf { it.isNotEmpty() }).joinToString(", ")
  Column(Modifier.fillMaxWidth()) {
    Row(
      Modifier.fillMaxWidth().height(Kit.size.row1.dp)
        .kitFocusRing(state.partShown().ring, RoundedCornerShape(KitRadius.dp.control))
        .kitPress(state, desc, Role.Button, true, onClick = onToggle)
        .padding(horizontal = S.s1),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(S.s1_5),
    ) {
      FoldChevron(open = open, color = Kit.colors.inkMuted)
      Text(
        label,
        color = if (open) Kit.colors.ink else Kit.colors.inkMuted,
        style = if (open) Kit.type.secondary.copy(fontWeight = FontWeight.SemiBold) else Kit.type.secondary,
        maxLines = 1,
        softWrap = false,
      )
      if (summary.isNotEmpty()) {
        Text(
          summary,
          color = Kit.colors.inkSubtle,
          style = Kit.type.secondaryTnum,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          textAlign = TextAlign.End,
          modifier = Modifier.weight(1f),
        )
      }
      else {
        Spacer(Modifier.weight(1f))
      }
      extraTrailing?.invoke()
    }
    if (open) body()
  }
}

@Composable
private fun measuredColumnWidth(
  labels: List<String>,
  style: androidx.compose.ui.text.TextStyle,
  minWidth: Dp? = null,
  maxWidth: Dp? = null,
): Dp {
  val measurer = androidx.compose.ui.text.rememberTextMeasurer()
  val density = androidx.compose.ui.platform.LocalDensity.current
  return remember(labels, style, minWidth, maxWidth, density) {
    val maxPx = labels.maxOfOrNull { measurer.measure(it, style = style, maxLines = 1, softWrap = false).size.width } ?: 0
    val measuredDp = with(density) { maxPx.toDp() } + S.s0_5
    val atLeast = if (minWidth != null) maxOf(minWidth, measuredDp) else measuredDp
    if (maxWidth != null) minOf(atLeast, maxWidth) else atLeast
  }
}

@Composable
private fun SimpleKv(key: String, value: String, keyW: Dp = KV_KEY_W_PX.dp) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    Text(key, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(keyW))
    Text(value, color = Kit.colors.ink, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
  }
}

@Composable
private fun MiniTick(color: Color) {
  Canvas(Modifier.size(Kit.size.icon.dp)) {
    val w = size.width
    val h = size.height
    drawLine(color, Offset(w * 0.18f, h * 0.55f), Offset(w * 0.42f, h * 0.78f), strokeWidth = GLYPH_STROKE_PX.dp.toPx(), cap = StrokeCap.Round)
    drawLine(color, Offset(w * 0.42f, h * 0.78f), Offset(w * 0.84f, h * 0.25f), strokeWidth = GLYPH_STROKE_PX.dp.toPx(), cap = StrokeCap.Round)
  }
}

@Composable
private fun MiniCross(color: Color) {
  Canvas(Modifier.size(Kit.size.icon.dp)) {
    val m = size.minDimension * 0.24f
    val stroke = GLYPH_STROKE_PX.dp.toPx()
    drawLine(color, Offset(m, m), Offset(size.width - m, size.height - m), strokeWidth = stroke, cap = StrokeCap.Round)
    drawLine(color, Offset(size.width - m, m), Offset(m, size.height - m), strokeWidth = stroke, cap = StrokeCap.Round)
  }
}
