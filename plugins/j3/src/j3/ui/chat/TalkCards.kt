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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.ui.ThreadStatus
import j3.ui.J3Palette
import j3.ui.shadeColor
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

/*
 * What threads that message each other draw in a conversation, as the board `Talk` (2026-12-01) has it. A message of
 * another thread's agent is its own card, never drawn as the user's: the other thread's title, its agent, and `not
 * from you`, over the text as a quote. The text is drawn as plain text: nothing in it is read as Markdown.
 */

/** The width of a card of the board. */
private val CARD_MAX = 520.dp

/** The title of another thread as a link that opens it; plain words when there is no way to open it. */
@Composable
private fun ThreadLink(title: String, threadId: String, open: ((String) -> Unit)?) {
  if (open == null) Text(title, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
  else Text(title, color = shadeColor(J3Palette.link), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable(role = Role.Button) { open(threadId) })
}

/** The frame of a card: 10 by 12 around, a line of 1 px with corners of 8, on the ground of the board's cards. */
@Composable
private fun TalkFrame(content: @Composable () -> Unit) {
  val shape = RoundedCornerShape(8.dp)
  Column(
    Modifier.widthIn(max = CARD_MAX).fillMaxWidth().background(shadeColor(J3Palette.hover), shape).border(1.dp, shadeColor(J3Palette.line), shape)
      .padding(horizontal = 12.dp, vertical = 10.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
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
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      // A note of j3 (#25, frame 5) has the drawing's talk icon; a message of an agent keeps the mark of messages.
      if (item.note) TalkIcon(shadeColor(J3Palette.dim)) else Text("⇄", color = shadeColor(J3Palette.talkMark))
      Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
        Text("From ", maxLines = 1, softWrap = false)
        ThreadLink(item.fromTitle, item.fromThread, open)
        if (item.note) Text(j3.talk.NOTE_FROM_J3, color = shadeColor(J3Palette.dim), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        else Text(" · ${item.fromAgent}", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      }
      Text(j3.talk.NOT_FROM_YOU, color = shadeColor(J3Palette.dim), fontSize = 12.sp, maxLines = 1, softWrap = false)
    }
    Row(Modifier.height(IntrinsicSize.Min)) {
      Box(Modifier.width(2.dp).fillMaxHeight().background(shadeColor(J3Palette.strongLine)))
      val parts = if (item.note) j3.talk.noteParts(item.text) else null
      SelectionContainer {
        if (parts == null) Text(item.text, modifier = Modifier.padding(start = 10.dp))
        else Text(androidx.compose.ui.text.buildAnnotatedString {
          append(parts.first)
          pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold))
          append(parts.second)
          pop()
          append(parts.third)
        }, modifier = Modifier.padding(start = 10.dp))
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
  val dim = shadeColor(J3Palette.dim)
  j3.talk.askOutcome(item.state, item.toTitle)?.let { said ->
    Text(said, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    return
  }
  TalkFrame {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(j3.talk.ASK_CARD_TITLE, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(item.agent, color = dim, fontSize = 12.sp, maxLines = 1, softWrap = false)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("To", color = dim)
      Row(verticalAlignment = Alignment.CenterVertically) {
        ThreadLink(item.toTitle, item.toThread, open)
        Text(" · ${item.toAgent} · ${item.toProject}", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      }
    }
    SelectionContainer {
      Text(item.text, modifier = Modifier.fillMaxWidth().background(shadeColor(J3Palette.panel), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 6.dp))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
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
    Modifier.fillMaxWidth().background(shadeColor(J3Palette.hover), RoundedCornerShape(4.dp)).height(IntrinsicSize.Min).semantics { liveRegion = LiveRegionMode.Polite },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.width(3.dp).fillMaxHeight().background(shadeColor(J3Palette.ranRunning)))
    Row(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(j3.talk.pausedNotice(item.otherTitle), modifier = Modifier.weight(1f))
      if (!item.continued) PillButton(j3.talk.CONTINUE, primary = false, tip = "Your word: the two threads may go on messaging") { onContinue() }
    }
  }
}

/** A thread that this thread's agent started, as the started card draws it now: its agent, and its state. */
data class StartedThread(val agentId: String, val agent: String, val status: ThreadStatus)

/**
 * The threads that the talk items of [items] link to, as they are in the store now ([get]): those the start items
 * made, and those a stop's lines name. [name] gives an agent's shown name. A thread that is gone is not in it.
 */
fun startedThreads(items: List<TranscriptItem>, get: (String) -> J3Thread?, name: (String) -> String?): Map<String, StartedThread> =
  items.asSequence().mapNotNull {
    when (it) {
      is TranscriptItem.TalkStart -> it.newThread
      is TranscriptItem.StartedStopped -> it.thread
      is TranscriptItem.StoppedBy -> it.byThread
      else -> null
    }
  }.distinct()
    .mapNotNull { id -> get(id)?.let { id to StartedThread(it.agentId, name(it.agentId) ?: it.agentId, j3.ui.threadStatus(it)) } }.toMap()

/** The title of a started thread as a link that opens it, read as `Open <title>`; plain words when it cannot be opened. */
@Composable
private fun StartedLink(title: String, threadId: String?, open: ((String) -> Unit)?, modifier: Modifier = Modifier, small: Boolean = false) {
  val size = if (small) 12.sp else androidx.compose.ui.unit.TextUnit.Unspecified
  val height = if (small) 16.sp else androidx.compose.ui.unit.TextUnit.Unspecified
  if (open == null || threadId == null) Text(title, modifier = modifier, fontSize = size, lineHeight = height, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
  else Text(title, color = shadeColor(J3Palette.link), fontSize = size, lineHeight = height, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            modifier = modifier.semantics { contentDescription = j3.talk.openWords(title) }.clickable(role = Role.Button) { open(threadId) })
}

/** An agent's badge, as a thread's tab draws it: its letter on its colour, 16 px. Silent: the name follows it. */
@Composable
private fun AgentBadge(agentId: String?, name: String) {
  val mark = threadTabMark(agentId ?: name.lowercase(), name, ThreadStatus.IDLE) ?: return
  Box(Modifier.size(16.dp).background(shadeColor(mark.ground), RoundedCornerShape(4.dp)).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
    Text(mark.letter, color = shadeColor(mark.ink), fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
  }
}

/** A project's mark, 8 px with corners of 2, in the project's colour, and its name. */
@Composable
private fun ProjectMark(name: String) {
  Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(8.dp).background(shadeColor(J3Palette.projects[j3.ui.projectColor(name)]), RoundedCornerShape(2.dp)))
    Text(name, maxLines = 1, softWrap = false)
  }
}

/** A thread's state: its dot and its word, in the colour the thread list gives it. */
@Composable
private fun StatusWord(status: ThreadStatus) {
  val colour = j3.ui.subagentWordShade(status)?.let { shadeColor(it) } ?: shadeColor(J3Palette.dim)
  Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(8.dp).background(colour, CircleShape))
    Text(status.label, color = colour, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, softWrap = false)
  }
}

/** The icon `started` of the drawing: an arrow up and to the right, 16 px, its lines 1.2 px. */
@Composable
private fun StartedIcon(ink: Color) {
  Canvas(Modifier.size(16.dp).clearAndSetSemantics {}) {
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
  Canvas(Modifier.size(16.dp).clearAndSetSemantics {}) {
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
  Canvas(Modifier.size(16.dp).clearAndSetSemantics {}) {
    val u = size.width / 16f
    drawRoundRect(ink, topLeft = androidx.compose.ui.geometry.Offset(4.5f * u, 4.5f * u), size = androidx.compose.ui.geometry.Size(7 * u, 7 * u),
                  cornerRadius = androidx.compose.ui.geometry.CornerRadius(1 * u), style = Stroke(width = 1.2f * u))
  }
}

/** A step line of the turn (frames 5 and 6): the [icon], the muted [word], the title as a link, and the time at the right. */
@Composable
private fun StepLine(icon: @Composable (Color) -> Unit, word: String, title: String, threadId: String?, at: Long?, open: ((String) -> Unit)?) {
  val dim = shadeColor(J3Palette.dim)
  Row(Modifier.widthIn(max = CARD_MAX).fillMaxWidth().height(24.dp).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    icon(dim)
    Text(word, color = dim, maxLines = 1, softWrap = false)
    StartedLink(title, threadId, open, Modifier.weight(1f, fill = false))
    Box(Modifier.weight(1f))
    at?.let { Text(j3.talk.startClock(it), color = dim, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, softWrap = false) }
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
  val dim = shadeColor(J3Palette.dim)
  Row(Modifier.widthIn(max = CARD_MAX).padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(j3.talk.STOPPED_BY, color = dim, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, softWrap = false)
    StartedLink(item.byTitle, item.byThread.takeIf { there }, open, Modifier.weight(1f, fill = false), small = true)
    Text("· ${j3.talk.startClock(item.at)}", color = dim, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, softWrap = false)
  }
}

/** A row of facts of the card: the label at 90 px, then the value; a screen reader hears `<label>: <said>`. */
@Composable
private fun FactRow(label: String, said: String, value: @Composable () -> Unit) {
  Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "$label: $said" }, verticalAlignment = Alignment.CenterVertically) {
    Text(label, color = shadeColor(J3Palette.dim), fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.width(90.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { value() }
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
  val dim = shadeColor(J3Palette.dim)
  j3.talk.startOutcome(item.state, item.reason)?.let { said ->
    Text(said, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    return
  }
  if (item.state == "allowed") {
    // Frame 5: a step line of the turn.
    StepLine({ StartedIcon(it) }, "Started", item.title, item.newThread, item.at, open)
    return
  }
  val shape = RoundedCornerShape(6.dp)
  val waits = item.state == "asked"
  // Enter presses the focused button: `Don't start` when it has the focus, else Start, the one primary.
  var dontStartFocused by androidx.compose.runtime.remember(item.key) { androidx.compose.runtime.mutableStateOf(false) }
  Column(
    // On the island's ground, as drawn: the chat's ground in J3 Light is the sunken one, and the first message's box must show on the card.
    Modifier.widthIn(max = CARD_MAX).fillMaxWidth().background(shadeColor(J3Palette.panel), shape).border(1.dp, shadeColor(J3Palette.strongLine), shape).padding(16.dp)
      .semantics { isTraversalGroup = true }
      // Only while the focus is in the card: Enter in the message box never starts a thread.
      .onPreviewKeyEvent { event ->
        val plain = !event.isShiftPressed && !event.isMetaPressed && !event.isCtrlPressed && !event.isAltPressed
        if (waits && plain && event.type == KeyEventType.KeyDown && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
          answer(j3.talk.startCardEnter(dontStartFocused))
          true
        }
        else false
      },
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    if (!waits) {
      // Frame 2: what started, and its state now.
      Text(j3.talk.STARTED_CARD_TITLE, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        StartedLink(item.title, item.newThread.takeIf { started != null }, open, Modifier.weight(1f, fill = false))
        Text("·", color = dim)
        AgentBadge(started?.agentId ?: item.agentId, started?.agent ?: item.agent)
        Text(started?.agent ?: item.agent, maxLines = 1, softWrap = false)
        started?.let {
          Text("·", color = dim)
          StatusWord(it.status)
        }
      }
      item.at?.let { Text(j3.talk.pressedStart(it), color = dim, fontSize = 12.sp, lineHeight = 16.sp) }
      return@Column
    }
    // Frame 1: everything that would start, and nothing starts before Start.
    Text(j3.talk.START_CARD_TITLE, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
    Text(j3.talk.START_CARD_LINE, color = dim, fontSize = 12.sp, lineHeight = 16.sp)
    val (project, where) = j3.talk.placeParts(item.place)
    val mode = j3.talk.startModeWords(item.mode, item.starterMode)
    val (agentRow, placeRow, modeRow, titleRow) = j3.talk.START_CARD_ROWS
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      FactRow(agentRow, item.agent) {
        AgentBadge(item.agentId, item.agent)
        Text(item.agent, maxLines = 1, softWrap = false)
      }
      FactRow(placeRow, item.place) {
        ProjectMark(project)
        if (where.isNotEmpty()) Text("· $where", maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      FactRow(modeRow, mode) { Text(mode, maxLines = 1, overflow = TextOverflow.Ellipsis) }
      FactRow(titleRow, item.title) { Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    SelectionContainer {
      Text(item.text, fontSize = 14.sp, lineHeight = 22.sp,
           modifier = Modifier.fillMaxWidth().background(shadeColor(J3Palette.surfaceSunken), shape).padding(horizontal = 12.dp, vertical = 8.dp))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(j3.talk.startCardFoot(item.left), color = dim, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.weight(1f))
      OutlinedButton(onClick = { answer(false) }, modifier = Modifier.onFocusChanged { dontStartFocused = it.isFocused }) { Text(j3.talk.DONT_START) }
      DefaultButton(onClick = { answer(true) }) { Text(j3.talk.START_BUTTON) }
    }
  }
}
