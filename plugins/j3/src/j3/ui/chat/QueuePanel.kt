package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import j3.sessions.QueuedMessage
import j3.sessions.chatWord
import j3.sessions.switchWord
import j3.ui.kit.AgentBadge
import j3.ui.kit.BadgeSize
import j3.ui.kit.FoldChevron
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitRowBehaviour
import j3.ui.kit.rememberRowShown
import j3.ui.kit.shown
import java.util.concurrent.ConcurrentHashMap

/** The messages that show before `Show n more`. */
private const val FIRST_ROWS = 3

/** The most of a preview that is measured and said: more than any row shows. */
private const val PREVIEW_MOST = 1000
private const val SAID_MOST = 200

/** The source of a row takes a quarter of it, and never more than this at the size 13. */
private const val SOURCE_MOST = 144

/** A narrower panel stands the source over the words, at the size 13. */
private const val NARROW = 480

private const val BASE_TYPE = 13f

/** How the queue of a thread is shown: whether it is [open], with [all] of its messages, and the message that is read ([row], its id). */
internal class QueueFold {
  var open by mutableStateOf(true)
  var all by mutableStateOf(false)
  var row by mutableStateOf<String?>(null)

  companion object {
    private val kept = ConcurrentHashMap<String, QueueFold>()

    /** The one of the thread [threadId]: kept as long as j3 runs, as its queue is. */
    fun of(threadId: String): QueueFold = kept.computeIfAbsent(threadId) { QueueFold() }
  }
}

/** Who sent [message], as its row names them. */
internal fun queueSource(message: QueuedMessage): String = when {
  message.note -> chatWord("queue.from.j3")
  else -> message.from?.title ?: chatWord("queue.from.you")
}

private fun attached(message: QueuedMessage): List<String> =
  message.attachments.map { it.name } +
  message.selections.map { chatWord("queue.lines", it.path.substringAfterLast('/'), it.startLine.toString(), it.endLine.toString()) } +
  message.quotes.map { chatWord("queue.quoted", it.title) }

private fun attachedWords(message: QueuedMessage): String? = attached(message).let { all ->
  if (all.isEmpty()) null else all.singleOrNull() ?: chatWord("queue.attached", all.size)
}

/** What a closed row shows of [message]: its first line with words, as it was written; with none, what is attached. */
internal fun queuePreview(message: QueuedMessage): String =
  message.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(PREVIEW_MOST) ?: attachedWords(message).orEmpty()

/** What stands behind the preview: the file that goes with [message], or how many. Null for none, and when the preview says it. */
internal fun queueAttached(message: QueuedMessage): String? = if (message.text.isBlank()) null else attachedWords(message)

/**
 * What a change of agent does to the queue: the messages of other threads that were [approvedForOther], each with the
 * sentence that says so, whether the agent [agentName] has taken no message yet ([opening]), and the way to give it one.
 */
internal class QueueSwitch(val approvedForOther: Map<String, String> = emptyMap(), val opening: Boolean = false, val agentName: String = "", val sendTo: (String) -> Unit = {})

/** Where the focus is among the rows. Kept outside the snapshot, and read when a row goes. */
private class RowFocus {
  var id: String? = null
  var at = 0
}

/**
 * The messages that wait, over the message box (`2026-12-24-queued-messages`): a heading that folds them, with their count
 * and what [head] says of them; the first three; and all the others on a press, in a room that scrolls. A press on a row
 * reads the message in its place, with what can be done with it. Nothing is drawn with no message. [toBox] gives the focus
 * to the message box, when the row that had it is gone and no other is there.
 */
@Composable
internal fun QueuePanel(
  messages: List<QueuedMessage>, answerable: Boolean, running: Boolean, sendNow: (String) -> Unit, edit: (String) -> Unit, remove: (String) -> Unit,
  switch: QueueSwitch = QueueSwitch(), head: QueueHead = QueueHead(QueueStatus.PLAIN), fold: QueueFold = remember { QueueFold() }, toBox: () -> Unit = {},
) {
  val first = messages.take(FIRST_ROWS)
  // The message that is read stays in sight, also when others came before it.
  val shown = if (fold.all) messages else first + messages.drop(FIRST_ROWS).filter { it.id == fold.row }
  val focus = remember { RowFocus() }
  val rows = remember { HashMap<String, FocusRequester>() }
  // The row that had the focus is gone: the nearest one takes it, or the box.
  val gone = focus.id?.takeIf { id -> messages.none { it.id == id } }
  val goneAt = focus.at
  LaunchedEffect(gone) {
    if (gone == null) return@LaunchedEffect
    if (focus.id == gone) focus.id = null
    val next = if (fold.open) shown.getOrNull(goneAt.coerceAtMost(shown.lastIndex)) else null
    if (next == null) toBox() else rows[next.id]?.requestFocus()
  }
  SideEffect {
    shown.indexOfFirst { it.id == focus.id }.takeIf { it >= 0 }?.let { focus.at = it }
    rows.keys.retainAll(messages.mapTo(HashSet()) { it.id })
  }
  if (messages.isEmpty()) return
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val title = queueTitle(messages.size)
  val announce by rememberUpdatedState(LocalAnnounce.current)
  // Each message that comes to need the user is said once, and the queue is not read out for it.
  val review = switch.approvedForOther.keys
  val told = remember { HashSet<String>() }
  LaunchedEffect(review) {
    val more = review - told
    told.retainAll(review)
    told += more
    if (more.isNotEmpty()) announce("$title, ${chatWord("queue.status.review")}")
  }
  // The row that `Review` opened: it gets the focus, as the link is gone.
  var wanted by remember { mutableStateOf<String?>(null) }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val scale = Kit.px.body.size / BASE_TYPE
    val narrow = maxWidth < (NARROW * scale).dp
    val source = minOf(maxWidth / 4, (SOURCE_MOST * scale).dp)
    // The box and its warning keep their place: this is measured before them, in what the panels over it left.
    val most = if (maxHeight == Dp.Infinity) Dp.Infinity else (maxHeight - roomOfBox()).coerceAtLeast(Kit.size.row1.dp + S.s1_5)
    Column(Modifier.fillMaxWidth().heightIn(max = most).clip(shape).background(colors.surfaceSunken, shape).border(KitSpace.stroke, colors.border, shape)) {
      Heading(title, head.status, fold.open) { fold.open = !fold.open }
      if (!fold.open) return@Column
      head.reason?.let { Said(it, colors.inkMuted) }
      // Said here when its row is not in sight.
      val hidden = messages.firstOrNull { it.id in review && it !in shown }
      if (hidden != null) Said(switch.approvedForOther.getValue(hidden.id), colors.warning) {
        QueueLink(chatWord("queue.review")) {
          fold.all = true
          fold.row = hidden.id
          wanted = hidden.id
        }
      }
      val room = roomOfRows()
      // Measured last: what stands over and under the rows is always there.
      Column(Modifier.weight(1f, fill = false).heightIn(max = room).verticalScroll(rememberScrollState())) {
        for (message in shown) key(message.id) {
          val open = fold.row == message.id
          val requester = remember { FocusRequester() }.also { rows[message.id] = it }
          val at = messages.indexOf(message)
          val view = RowView(message, chatWord("queue.place", at + 1, messages.size), switch.approvedForOther[message.id], narrow, source, open)
          val close = {
            fold.row = null
            requester.requestFocus()
          }
          Column(
            Modifier.fillMaxWidth()
              .onFocusChanged { if (it.hasFocus) { focus.id = message.id; focus.at = shown.indexOf(message) } else if (focus.id == message.id) focus.id = null }
              .onPreviewKeyEvent { event ->
                if (!open || event.key != Key.Escape) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyDown) close()
                true
              },
          ) {
            LaunchedEffect(wanted) {
              if (wanted != message.id) return@LaunchedEffect
              requester.requestFocus()
              wanted = null
            }
            Line()
            Summary(view, requester) { fold.row = if (open) null else message.id }
            if (open) Opened(view, at, minOf(room, most - Kit.size.controlH.dp * 2), answerable, running, switch, { sendNow(message.id) }, { edit(message.id); toBox() }, { remove(message.id) })
          }
        }
      }
      if (messages.size > FIRST_ROWS && (fold.all || messages.size > shown.size)) {
        Line()
        MoreRow(if (fold.all) chatWord("queue.showFewer") else chatWord("queue.showMore", messages.size - shown.size)) {
          if (fold.all && first.none { it.id == fold.row }) fold.row = null
          fold.all = !fold.all
        }
      }
    }
  }
}

/** The room of the rows: twelve lines, and less in a low window, where the box, its warning and a question go first. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun roomOfRows(): Dp {
  val line = Kit.px.body.line
  val most = (line * 12 + KitSpace.s2).dp
  val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
  return if (window <= 0.dp) most else (window * 0.3f).coerceIn((line * 5).dp, most)
}

/** What the box needs under the queue: two lines of words, its bar, its warning and the room between them. */
@Composable
private fun roomOfBox(): Dp = (Kit.px.chat.line * 2 + Kit.size.controlH + Kit.px.secondary.line).dp + S.s8

/** What a row draws. [place]: `message 2 of 5`. [other]: the sentence of a message that was approved for another agent. */
private class RowView(val message: QueuedMessage, val place: String, val other: String?, val narrow: Boolean, val source: Dp, val open: Boolean)

@Composable
private fun Line() = Box(Modifier.fillMaxWidth().height(KitSpace.stroke).background(Kit.colors.border))

/** A sentence under the heading, with a link behind it. */
@Composable
private fun Said(words: String, ink: Color, link: @Composable () -> Unit = {}) {
  Row(Modifier.fillMaxWidth().padding(start = S.s3, end = S.s3, bottom = S.s1_5), horizontalArrangement = Arrangement.spacedBy(S.s3), verticalAlignment = Alignment.CenterVertically) {
    BasicText(words, Modifier.weight(1f, fill = false), style = Kit.type.secondary.copy(color = ink))
    link()
  }
}

/** The heading: its chevron, `Queued · 5`, and the state at its end. The whole row folds the queue. */
@Composable
private fun Heading(title: String, status: QueueStatus, open: Boolean, onFold: () -> Unit) {
  val colors = Kit.colors
  val state = rememberRowShown()
  val shown = state.shown()
  val shape = RoundedCornerShape(KitRadius.dp.control)
  Row(
    Modifier.fillMaxWidth().heightIn(min = Kit.size.row1.dp + S.s1_5).background(rowGround(shown.over)).kitFocusRing(shown.ring, shape)
      .kitRowBehaviour(state, j3.ui.quietRowSaid(title, status.words.orEmpty(), "", open), null, onFold).semantics { heading() }
      .padding(horizontal = S.s3),
    horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically,
  ) {
    FoldChevron(open, colors.inkMuted)
    BasicText(title, Modifier.weight(1f), style = Kit.type.bodyStrong.copy(color = colors.ink), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    status.words?.let { BasicText(it, style = Kit.type.secondary.copy(color = if (status == QueueStatus.REVIEW) colors.warning else colors.inkMuted), maxLines = 1, softWrap = false) }
  }
}

@Composable
private fun rowGround(over: Boolean): Color = if (over && Kit.colors.hoverOutline == null) Kit.colors.surfaceControl else Color.Transparent

/** The line of a message: who sent it and, while it is closed, how it begins. */
@Composable
private fun Summary(view: RowView, focus: FocusRequester, onPress: () -> Unit) {
  val colors = Kit.colors
  val state = rememberRowShown()
  val shown = state.shown()
  val message = view.message
  val source = queueSource(message)
  val preview = queuePreview(message)
  val attached = queueAttached(message)
  val said = listOfNotNull(source, preview.take(SAID_MOST), attached, view.other, view.place).filter { it.isNotEmpty() }.joinToString(", ")
  val ground = if (view.open && !shown.over) colors.selectionQuiet ?: Color.Transparent else rowGround(shown.over)
  Column(
    Modifier.fillMaxWidth().background(ground).kitFocusRing(shown.ring, RoundedCornerShape(KitRadius.dp.control)).focusRequester(focus)
      .kitRowBehaviour(state, j3.ui.quietRowSaid(said, "", "", view.open), null, onPress)
      .heightIn(min = Kit.size.row1.dp + S.s2 + S.s0_5).padding(horizontal = S.s3, vertical = S.s1_5),
    verticalArrangement = Arrangement.Center,
  ) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      if (view.open) Source(message, source, Modifier.weight(1f), whole = true)
      else if (view.narrow) Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
        Source(message, source, Modifier.fillMaxWidth())
        Preview(preview, attached, Modifier.padding(start = Kit.size.icon.dp + S.s2))
      }
      else {
        Source(message, source, Modifier.width(view.source))
        Preview(preview, attached, Modifier.weight(1f))
      }
      FoldChevron(view.open, colors.inkMuted)
    }
    if (!view.open && view.other != null) BasicText(view.other, Modifier.padding(start = Kit.size.icon.dp + S.s2), style = Kit.type.secondary.copy(color = colors.warning))
  }
}

/** The badge of the thread's agent, j3's mark of a message, or a person, and the name beside it. [whole]: in as many lines as it needs. */
@Composable
private fun Source(message: QueuedMessage, name: String, modifier: Modifier, whole: Boolean = false) {
  val from = message.from
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    // The row says the name: the mark says nothing.
    Box(Modifier.clearAndSetSemantics {}) {
      if (from != null && !message.note) AgentBadge(from.identity?.id.orEmpty(), from.agent, size = BadgeSize.Inline)
      else Mark(if (message.note) TALK_MARK else PERSON_MARK)
    }
    BasicText(name, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted), maxLines = if (whole) Int.MAX_VALUE else 1, softWrap = whole, overflow = TextOverflow.Ellipsis)
  }
}

private const val PERSON_MARK = "M11 5a3 3 0 1 1-6 0 3 3 0 1 1 6 0M2.5 14c0-5 11-5 11 0"
private const val TALK_MARK = "M3 4h10v7H7l-3 2.5V11H3z"

/** A mark of lines on a grid of 16. */
@Composable
private fun Mark(path: String) {
  val drawn = remember(path) { PathParser().parsePathString(path).toPath() }
  val ink = Kit.colors.inkMuted
  Canvas(Modifier.size(Kit.size.icon.dp)) {
    scale(size.width / 16f, Offset.Zero) { drawPath(drawn, ink, style = Stroke(1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
  }
}

/** The words, cut at the end of their room, and what is attached behind them, which stays whole while there is room for it. */
@Composable
private fun Preview(words: String, attached: String?, modifier: Modifier) {
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    BasicText(words, Modifier.weight(1f), style = Kit.type.body.copy(color = Kit.colors.ink), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    if (attached != null) BasicText(attached, Modifier.weight(0.5f, fill = false), style = Kit.type.secondary.copy(color = Kit.colors.inkMuted), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
  }
}

/** The whole message under its line, in a room of its own that scrolls, and what can be done with it. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun Opened(view: RowView, at: Int, room: Dp, answerable: Boolean, running: Boolean, switch: QueueSwitch, onSend: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit) {
  val colors = Kit.colors
  val message = view.message
  val own = message.from == null
  // Another thread's message does not start an agent that has taken nothing yet: it goes after the user's own.
  val waits = !own && view.other == null && switch.opening
  val sight = remember { BringIntoViewRequester() }
  // Also when messages before it came or went: what is read does not leave the room of the rows.
  LaunchedEffect(at) {
    withFrameNanos {}
    sight.bringIntoView()
  }
  val quiet = Kit.type.secondary.copy(color = colors.inkMuted)
  Column(
    Modifier.fillMaxWidth().bringIntoViewRequester(sight).background(colors.selectionQuiet ?: Color.Transparent)
      .padding(start = S.s3 + Kit.size.icon.dp + S.s2, end = S.s3, bottom = S.s2),
    verticalArrangement = Arrangement.spacedBy(S.s1),
  ) {
    val rest = (Kit.size.controlH * 2 + Kit.px.secondary.line + KitSpace.s6).dp
    SelectionContainer {
      Column(Modifier.heightIn(max = (room - rest).coerceAtLeast((Kit.px.body.line * 2).dp)).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(S.s1)) {
        if (message.note) message.from?.let { BasicText(chatWord("queue.from.about", it.title), style = quiet) }
        if (message.text.isNotBlank()) BasicText(message.text, style = Kit.type.body.copy(color = colors.ink))
        for (name in attached(message)) BasicText(name, style = quiet)
      }
    }
    if (answerable) FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s3)) {
      if (view.other != null) QueueLink(switchWord("queued.sendTo", switch.agentName), switchWord("queued.sendTo.tip", switch.agentName)) { switch.sendTo(message.id) }
      else if (!waits) QueueLink(chatWord("queue.send"), chatWord("queue.send.tip"), onClick = onSend)
      if (own) QueueLink(chatWord("queue.edit"), chatWord("queue.edit.tip"), onClick = onEdit)
      QueueLink(chatWord("queue.remove"), chatWord("queue.remove.tip"), quiet = true, onClick = onRemove)
    }
    when {
      view.other != null -> BasicText(view.other, style = Kit.type.secondary.copy(color = colors.warning))
      waits -> BasicText(chatWord("queue.row.newAgent", switch.agentName), style = quiet)
      answerable && running -> BasicText(chatWord("queue.interrupt"), style = quiet)
    }
  }
}

@Composable
private fun QueueLink(words: String, tip: String? = null, quiet: Boolean = false, onClick: () -> Unit) {
  KitTooltip(tip.orEmpty(), enabled = tip != null) {
    BasicText(
      words, Modifier.clickable(onClickLabel = tip, role = Role.Button, onClick = onClick).padding(vertical = S.s1),
      style = Kit.type.body.copy(color = if (quiet) Kit.colors.inkMuted else Kit.colors.link), maxLines = 1, softWrap = false,
    )
  }
}

/** `Show 2 more`, or `Show fewer`, over the whole width. */
@Composable
private fun MoreRow(words: String, onPress: () -> Unit) {
  val state = rememberRowShown()
  val shown = state.shown()
  Row(
    Modifier.fillMaxWidth().background(rowGround(shown.over)).kitFocusRing(shown.ring, RoundedCornerShape(KitRadius.dp.control))
      .kitRowBehaviour(state, words, null, onPress).padding(horizontal = S.s3, vertical = S.s1_5),
  ) { BasicText(words, style = Kit.type.secondary.copy(color = Kit.colors.link), maxLines = 1) }
}
