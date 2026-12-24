package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.ui.ThreadStatus
import j3.ui.kit.BadgeSize
import j3.ui.kit.ButtonKind
import j3.ui.kit.ChatPanelSize
import j3.ui.kit.DotState
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.StatusDot
import j3.ui.kit.stateColor
import org.jetbrains.jewel.ui.component.Text

/*
 * What threads that message each other draw in a conversation, as the board `Talk` (2026-12-01) has it. A message of
 * another thread's agent is its own card, never drawn as the user's: the other thread's title, its agent, and `not
 * from you`, over the text as a quote. The text is drawn as plain text: nothing in it is read as Markdown.
 */

/** The width of a card of the board. */
private val CARD_MAX = ChatPanelSize.talkWidth

/** The title of another thread as a link that opens it; plain words when there is no way to open it. */
@Composable
private fun ThreadLink(title: String, threadId: String, open: ((String) -> Unit)?) {
  if (open == null) Text(title, style = Kit.type.body, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
  else Text(title, color = Kit.colors.link, style = Kit.type.body, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable(role = Role.Button) { open(threadId) })
}

/** The frame of a card: 10 by 12 around, a line of 1 px with corners of 8, on the ground of the board's cards. */
@Composable
private fun TalkFrame(content: @Composable () -> Unit) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Column(
    Modifier.widthIn(max = CARD_MAX).fillMaxWidth().background(Kit.colors.surfaceSunken, shape).border(KitSpace.stroke, Kit.colors.border, shape)
      .padding(horizontal = S.s4, vertical = S.s3),
    verticalArrangement = Arrangement.spacedBy(S.s2),
  ) { content() }
}

/**
 * Board `Talk` 1: `⇄ From <title> · <agent>`, `not from you` at the right, and the text under a line of 2 at its left.
 * j3's note about a thread that this thread started (`StartThread` 5): `From <title>` and dim ` · note from j3`, the
 * outcome word of the sentence bold.
 */
@Composable
internal fun FromThreadCard(item: TranscriptItem.FromThread, open: ((String) -> Unit)?) {
  TalkFrame {
    Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      // A note of j3 (#25, frame 5) has the drawing's talk icon; a message of an agent keeps the mark of messages.
      if (item.note) TalkIcon(Kit.colors.inkMuted) else Text("⇄", style = Kit.type.body, color = Kit.colors.accentText)
      Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
        Text("From ", style = Kit.type.body, maxLines = 1, softWrap = false)
        ThreadLink(item.fromTitle, item.fromThread, open)
        if (item.note) Text(j3.talk.NOTE_FROM_J3, color = Kit.colors.inkMuted, style = Kit.type.body, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        else Text(" · ${item.fromAgent}", style = Kit.type.body, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      }
      Text(j3.talk.NOT_FROM_YOU, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, softWrap = false)
    }
    Row(Modifier.height(IntrinsicSize.Min)) {
      Box(Modifier.width(S.s0_5).fillMaxHeight().background(Kit.colors.borderStrong))
      val parts = if (item.note) j3.talk.noteParts(item.text) else null
      SelectionContainer {
        if (parts == null) Text(item.text, style = Kit.type.chat, modifier = Modifier.padding(start = S.s2))
        else Text(androidx.compose.ui.text.buildAnnotatedString {
          append(parts.first)
          pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = Kit.type.chatStrong.fontWeight))
          append(parts.second)
          pop()
          append(parts.third)
        }, style = Kit.type.chat, modifier = Modifier.padding(start = S.s2))
      }
    }
  }
}

/**
 * Board `Talk` 2: the sender's card under `Ask each time`. `Send a message to another thread` and the sender's agent,
 * `To <title> · <agent> · <project>`, the text on the panel's ground, `Send once` and `Deny`. Once answered it is one
 * quiet line ([j3.talk.askOutcome]).
 */
@Composable
internal fun TalkAskCard(item: TranscriptItem.TalkAsk, open: ((String) -> Unit)?, answer: (Boolean) -> Unit) {
  val dim = Kit.colors.inkMuted
  j3.talk.askOutcome(item.state, item.toTitle)?.let { said ->
    Text(said, color = dim, style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
    return
  }
  TalkFrame {
    Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      Text(j3.talk.ASK_CARD_TITLE, style = Kit.type.bodyStrong, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(item.agent, color = dim, style = Kit.type.secondary, maxLines = 1, softWrap = false)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(S.s3), verticalAlignment = Alignment.CenterVertically) {
      Text("To", style = Kit.type.body, color = dim)
      Row(verticalAlignment = Alignment.CenterVertically) {
        ThreadLink(item.toTitle, item.toThread, open)
        Text(" · ${item.toAgent} · ${item.toProject}", style = Kit.type.body, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      }
    }
    SelectionContainer {
      Text(item.text, style = Kit.type.chat, modifier = Modifier.fillMaxWidth().background(Kit.colors.surfaceIsland, RoundedCornerShape(KitRadius.dp.card)).padding(horizontal = S.s2, vertical = S.s1_5))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      PillButton(j3.talk.SEND_ONCE, primary = true, tip = "Sends this one message. The next one asks again") { answer(true) }
      PillButton(j3.talk.DENY, primary = false, tip = "Nothing is sent; the agent is told no") { answer(false) }
    }
  }
}

/**
 * Board `Talk` 3: six in a row without the user. A line of 3 in amber at the left, on the cards' ground, the
 * sentence, and `Continue` until it was pressed in either thread.
 */
@Composable
internal fun TalkPausedNotice(item: TranscriptItem.TalkPaused, onContinue: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, RoundedCornerShape(KitRadius.dp.control)).height(IntrinsicSize.Min).semantics { liveRegion = LiveRegionMode.Polite },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.width(S.s0_5).fillMaxHeight().background(Kit.colors.warning))
    Row(Modifier.weight(1f).padding(horizontal = S.s2, vertical = S.s1_5), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      Text(j3.talk.pausedNotice(item.otherTitle), style = Kit.type.body, modifier = Modifier.weight(1f))
      if (!item.continued) PillButton(j3.talk.CONTINUE, primary = false, tip = "Your word: the two threads may go on messaging") { onContinue() }
    }
  }
}

/** A thread that this thread's agent started, as the started card draws it now: its agent, and its state. */
data class StartedThread(val agentId: String, val agent: String, val status: ThreadStatus)

/**
 * The threads that the talk items of [items] link to, as they are in the store now ([get]): those the start items
 * made, those a stop's lines name, and the reviews that this thread asked for. [name] gives an agent's shown name. A thread that is gone is not in it.
 */
fun startedThreads(items: List<TranscriptItem>, get: (String) -> J3Thread?, name: (String) -> String?): Map<String, StartedThread> =
  items.asSequence().mapNotNull {
    when (it) {
      is TranscriptItem.TalkStart -> it.newThread
      is TranscriptItem.StartedStopped -> it.thread
      is TranscriptItem.StoppedBy -> it.byThread
      is TranscriptItem.Notice -> it.opinion?.review
      else -> null
    }
  }.distinct()
    .mapNotNull { id -> get(id)?.let { id to StartedThread(it.agentId, name(it.agentId) ?: it.agentId, j3.ui.threadStatus(it)) } }.toMap()

/** The title of a started thread as a link that opens it, read as `Open <title>`; plain words when it cannot be opened. */
@Composable
private fun StartedLink(title: String, threadId: String?, open: ((String) -> Unit)?, modifier: Modifier = Modifier, small: Boolean = false) {
  val style = if (small) Kit.type.secondary else Kit.type.body
  if (open == null || threadId == null) Text(title, modifier = modifier, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
  else Text(title, color = Kit.colors.link, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            modifier = modifier.semantics { contentDescription = j3.talk.openWords(title) }.clickable(role = Role.Button) { open(threadId) })
}

/** An agent's badge, as a thread's tab draws it: its letter on its colour, 16 px. Silent: the name follows it. */
@Composable
private fun AgentBadge(agentId: String?, name: String) {
  j3.ui.kit.AgentBadge(agentId ?: name.lowercase(), name, Modifier.clearAndSetSemantics {}, BadgeSize.Inline)
}

/** A project's mark, 8 px with corners of 2, in the project's colour, and its name. */
@Composable
private fun ProjectMark(name: String) {
  Row(horizontalArrangement = Arrangement.spacedBy(S.s1), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(S.s2).background(Kit.colors.projects[j3.ui.projectColor(name)], RoundedCornerShape(S.s0_5)))
    Text(name, style = Kit.type.body, maxLines = 1, softWrap = false)
  }
}

/** A thread's state: its dot and its word, in the colour the thread list gives it. */
@Composable
private fun StatusWord(status: ThreadStatus) {
  val state = when (status) {
    ThreadStatus.WORKING -> DotState.Working
    ThreadStatus.APPROVAL, ThreadStatus.QUESTION, ThreadStatus.CONTINUE -> DotState.Waiting
    ThreadStatus.FAILED, ThreadStatus.LIMITED -> DotState.Failed
    ThreadStatus.DONE_UNREAD, ThreadStatus.IDLE, ThreadStatus.SETTLED -> DotState.Idle
  }
  val colour = if (state == DotState.Idle) Kit.colors.inkMuted else stateColor(state, Kit.colors)
  Row(horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) {
    StatusDot(state)
    Text(status.label, color = colour, style = Kit.type.secondary, maxLines = 1, softWrap = false)
  }
}

/** The icon `started` of the drawing: an arrow up and to the right, 16 px, its lines 1.2 px. */
@Composable
private fun StartedIcon(ink: Color) {
  Canvas(Modifier.size(Kit.size.icon.dp).clearAndSetSemantics {}) {
    val u = size.width / 16f
    val stroke = Stroke(width = 1.2f * u, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
    val path = androidx.compose.ui.graphics.Path().apply {
      moveTo(5 * u, 11 * u); lineTo(11 * u, 5 * u)
      moveTo(6 * u, 5 * u); lineTo(11 * u, 5 * u); lineTo(11 * u, 10 * u)
    }
    drawPath(path, ink, style = stroke)
  }
}

/** The icon `talk` of the drawing: a speech box with its tail at the lower left, 16 px, its lines 1.2 px. */
@Composable
private fun TalkIcon(ink: Color) {
  Canvas(Modifier.size(Kit.size.icon.dp).clearAndSetSemantics {}) {
    val u = size.width / 16f
    val stroke = Stroke(width = 1.2f * u, join = androidx.compose.ui.graphics.StrokeJoin.Round)
    val path = androidx.compose.ui.graphics.Path().apply {
      moveTo(3 * u, 4 * u); lineTo(13 * u, 4 * u); lineTo(13 * u, 11 * u); lineTo(7 * u, 11 * u)
      lineTo(4 * u, 13.5f * u); lineTo(4 * u, 11 * u); lineTo(3 * u, 11 * u); close()
    }
    drawPath(path, ink, style = stroke)
  }
}

/** The icon `stopped` of the drawing: a square with round corners, 7 px in 16, its lines 1.2 px. */
@Composable
private fun StoppedIcon(ink: Color) {
  Canvas(Modifier.size(Kit.size.icon.dp).clearAndSetSemantics {}) {
    val u = size.width / 16f
    drawRoundRect(ink, topLeft = androidx.compose.ui.geometry.Offset(4.5f * u, 4.5f * u), size = androidx.compose.ui.geometry.Size(7 * u, 7 * u),
                  cornerRadius = androidx.compose.ui.geometry.CornerRadius(1 * u), style = Stroke(width = 1.2f * u))
  }
}

/** A step line of the turn (frames 5 and 6): the [icon], the muted [word], the title as a link, and the time at the right. */
@Composable
private fun StepLine(icon: @Composable (Color) -> Unit, word: String, title: String, threadId: String?, at: Long?, open: ((String) -> Unit)?) {
  val dim = Kit.colors.inkMuted
  Row(Modifier.widthIn(max = CARD_MAX).fillMaxWidth().height(Kit.size.row1.dp).padding(horizontal = S.s2), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    icon(dim)
    Text(word, color = dim, style = Kit.type.body, maxLines = 1, softWrap = false)
    StartedLink(title, threadId, open, Modifier.weight(1f, fill = false))
    Box(Modifier.weight(1f))
    at?.let { Text(j3.talk.startClock(it), color = dim, style = Kit.type.secondary, maxLines = 1, softWrap = false) }
  }
}

/** Frame 6, in the starter: `Stopped <title>` and the time. [there] is false when the stopped thread is gone: no link then. */
@Composable
internal fun StartedStoppedLine(item: TranscriptItem.StartedStopped, there: Boolean, open: ((String) -> Unit)?) {
  StepLine({ StoppedIcon(it) }, j3.talk.STOPPED_WORD, item.title, item.thread.takeIf { there }, item.at, open)
}

/** Frame 6, in the stopped thread: the muted line `Stopped by <starter> · 14:09`. [there] is false when the starter is gone: no link then. */
@Composable
internal fun StoppedByLine(item: TranscriptItem.StoppedBy, there: Boolean, open: ((String) -> Unit)?) {
  val dim = Kit.colors.inkMuted
  Row(Modifier.widthIn(max = CARD_MAX).padding(horizontal = S.s2, vertical = S.s1), horizontalArrangement = Arrangement.spacedBy(S.s1), verticalAlignment = Alignment.CenterVertically) {
    Text(j3.talk.STOPPED_BY, color = dim, style = Kit.type.secondary, maxLines = 1, softWrap = false)
    StartedLink(item.byTitle, item.byThread.takeIf { there }, open, Modifier.weight(1f, fill = false), small = true)
    Text("· ${j3.talk.startClock(item.at)}", color = dim, style = Kit.type.secondary, maxLines = 1, softWrap = false)
  }
}

/** A row of facts of the card: the label at 90 px, then the value; a screen reader hears `<label>: <said>`. */
@Composable
private fun FactRow(label: String, said: String, value: @Composable () -> Unit) {
  Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "$label: $said" }, verticalAlignment = Alignment.CenterVertically) {
    Text(label, color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.width(ChatPanelSize.talkLabelWidth))
    Row(horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) { value() }
  }
}

/**
 * The drawing `StartThread`: under Ask each time the card that says what would start (frame 1), and after Start
 * the card of what started, with its state now (frame 2). Under Allowed one line (frame 5): `Started <title>` and the
 * time. A no and a card that waits no more are one quiet line ([j3.talk.startOutcome]). [started] is the new thread
 * as it is now; null when it is gone. [answer] is true for `Start`.
 */
@Composable
internal fun TalkStartCard(item: TranscriptItem.TalkStart, started: StartedThread?, open: ((String) -> Unit)?, answer: (Boolean) -> Unit) {
  val dim = Kit.colors.inkMuted
  j3.talk.startOutcome(item.state, item.reason)?.let { said ->
    Text(said, color = dim, style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
    return
  }
  if (item.state == "allowed") {
    // Frame 5: a step line of the turn.
    StepLine({ StartedIcon(it) }, "Started", item.title, item.newThread, item.at, open)
    return
  }
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val waits = item.state == "asked"
  // Enter presses the focused button: `Don't start` when it has the focus, else Start, the one primary.
  var dontStartFocused by androidx.compose.runtime.remember(item.key) { androidx.compose.runtime.mutableStateOf(false) }
  Column(
    // On the island's ground, as drawn: the chat's ground in J3 Light is the sunken one, and the first message's box must show on the card.
    Modifier.widthIn(max = CARD_MAX).fillMaxWidth().background(Kit.colors.surfaceIsland, shape).border(KitSpace.stroke, Kit.colors.borderStrong, shape).padding(S.s4)
      .semantics { isTraversalGroup = true }
      // Only while the focus is in the card: Enter in the message box never starts a thread.
      .onPreviewKeyEvent { event ->
        val plain = !event.isShiftPressed && !event.isMetaPressed && !event.isCtrlPressed && !event.isAltPressed
        if (waits && plain && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
          if (event.type == KeyEventType.KeyDown) answer(j3.talk.startCardEnter(dontStartFocused))
          true
        }
        else false
      },
    verticalArrangement = Arrangement.spacedBy(S.s3),
  ) {
    if (!waits) {
      // Frame 2: what started, and its state now.
      Text(j3.talk.STARTED_CARD_TITLE, style = Kit.type.bodyStrong, modifier = Modifier.semantics { heading() })
      Row(horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) {
        StartedLink(item.title, item.newThread.takeIf { started != null }, open, Modifier.weight(1f, fill = false))
        Text("·", style = Kit.type.body, color = dim)
        AgentBadge(started?.agentId ?: item.agentId, started?.agent ?: item.agent)
        Text(started?.agent ?: item.agent, style = Kit.type.body, maxLines = 1, softWrap = false)
        started?.let {
          Text("·", style = Kit.type.body, color = dim)
          StatusWord(it.status)
        }
      }
      item.at?.let { Text(j3.talk.pressedStart(it), color = dim, style = Kit.type.secondary) }
      return@Column
    }
    // Frame 1: everything that would start, and nothing starts before Start.
    Text(j3.talk.START_CARD_TITLE, style = Kit.type.bodyStrong, modifier = Modifier.semantics { heading() })
    Text(j3.talk.START_CARD_LINE, color = dim, style = Kit.type.secondary)
    val (project, where) = j3.talk.placeParts(item.place)
    val mode = j3.talk.startModeWords(item.mode, item.starterMode)
    val (agentRow, placeRow, modeRow, titleRow) = j3.talk.START_CARD_ROWS
    Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
      FactRow(agentRow, item.agent) {
        AgentBadge(item.agentId, item.agent)
        Text(item.agent, style = Kit.type.body, maxLines = 1, softWrap = false)
      }
      FactRow(placeRow, item.place) {
        ProjectMark(project)
        if (where.isNotEmpty()) Text("· $where", style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      FactRow(modeRow, mode) { Text(mode, style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis) }
      FactRow(titleRow, item.title) { Text(item.title, style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    SelectionContainer {
      Text(item.text, style = Kit.type.chat,
           modifier = Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, shape).padding(horizontal = S.s3, vertical = S.s2))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      Text(j3.talk.startCardFoot(item.left), color = dim, style = Kit.type.secondary, modifier = Modifier.weight(1f))
      KitButton(j3.talk.DONT_START, { answer(false) }, Modifier.onFocusChanged { dontStartFocused = it.isFocused })
      KitButton(j3.talk.START_BUTTON, { answer(true) }, kind = ButtonKind.Primary)
    }
  }
}
