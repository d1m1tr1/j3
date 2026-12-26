package j3.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.layout.width
import j3.ui.kit.RING_STEP
import j3.ui.kit.STEP_ROW_H
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import j3.sessions.LiveKind
import j3.ui.chat.LineIcon
import j3.ui.kit.IconButton
import j3.ui.kit.IconButtonSize
import j3.ui.kit.JUMP_ICON
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRing
import j3.ui.kit.KitSpace
import j3.ui.kit.RingKind
import j3.ui.kit.SUBAGENT_ICON
import j3.ui.kit.TERMINAL_ICON
import j3.ui.kit.TRIGGER_CHEVRON
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitPopupFrame
import j3.ui.kit.kitRowBehaviour
import j3.ui.kit.rememberRowShown
import j3.ui.kit.rowStopGlyph
import j3.ui.kit.shown

/** The output of a command's fold: its last lines, and how many lines it has (null: only the last part is kept, as Codex's). */
data class OutputView(val lines: List<String>, val total: Long?, val restarted: Boolean = false)

/** Whether the fold that reads an output is on screen: a fold scrolled out of sight reads nothing. */
internal val LocalFoldShown = androidx.compose.runtime.compositionLocalOf { true }

/** One step of a subagent's fold: still running, what it does, its time. [key] is its call. [asks]: it waits for the user's answer. */
data class StepView(val live: Boolean, val text: String, val time: String, val key: String = text, val asks: Boolean = false)

/** The last steps of a subagent, and how many it has. */
data class StepsView(val steps: List<StepView>, val total: Int)

/** What the groups of live work do and know, given by the window that draws them. */
class LiveActions(
  val groupFolded: (LiveGroup) -> Boolean = { it != LiveGroup.Background },
  val toggleGroup: (LiveGroup) -> Unit = {},
  val itemOpen: (String) -> Boolean = { false },
  val toggleItem: (String) -> Unit = {},
  val showInChat: (LiveItem) -> Unit = {},
  val stop: (LiveItem) -> Unit = {},
  val showAll: (LiveItem) -> Unit = {},
  /** The output of an open command's fold; read off the UI thread by the caller. Null while it is not read. */
  val output: @Composable (LiveItem) -> OutputView? = { null },
  val steps: (LiveItem) -> StepsView? = { null },
  /** Running now's Details focuses through this: the first Background item, else the Background head (#79 Call 14). */
  val focusFirst: androidx.compose.ui.focus.FocusRequester? = null,
)

/** The lines of output an open fold shows: always six (Ruling 17). */
internal const val FOLD_LINES = 6

/** The steps a subagent's fold shows. */
internal const val FOLD_STEPS = 3

/** Where a fold and a notice start: under the item's words, past the chevron, the gap and the mark (board: 38). */
private val foldIndent @Composable get() = (KitSpace.s1 + TRIGGER_CHEVRON + KitSpace.s1_5 + Kit.size.icon).dp

/** The head of a group: its chevron folds it; `Background · 3`. Click, Enter and Space fold it; said expanded or collapsed. */
@Composable
internal fun LiveGroupHead(label: String, count: String, folded: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
  val state = rememberRowShown()
  val shown = state.shown()
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val colors = Kit.colors
  Row(
    modifier.fillMaxWidth().height(Kit.size.row1.dp).clip(shape)
      .background(if (shown.over && colors.hoverOutline == null) colors.surfaceControl else androidx.compose.ui.graphics.Color.Transparent, shape)
      .kitFocusRing(shown.ring, shape)
      .kitRowBehaviour(state, "$label $count".trim(), null, onToggle)
      .semantics { stateDescription = detailsText(if (folded) "live.collapsed" else "live.expanded") }
      .padding(horizontal = KitSpace.dp.s1),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
  ) {
    LineIcon(if (folded) CHEVRON_RIGHT_ICON else CHEVRON_DOWN_ICON, colors.inkMuted, size = TRIGGER_CHEVRON.toFloat())
    BasicText(label, style = Kit.type.secondary.copy(color = colors.inkMuted), maxLines = 1)
    if (count.isNotEmpty()) BasicText("· $count", style = Kit.type.secondaryTnum.copy(color = colors.inkMuted), maxLines = 1)
  }
}

private val CHEVRON_RIGHT_ICON = listOf("M6 4l4 4-4 4")
private val CHEVRON_DOWN_ICON = listOf("M4 6l4 4 4-4")

/**
 * One item of live work (board #79 `item()`): the chevron, the state mark, the kind icon, the words on one line, the
 * end at rest; under the pointer or with the focus inside, Show in chat and Stop in place of the end. One Tab stop:
 * → opens its fold, ← shuts it, Enter toggles, a click on the row toggles; Tab goes to its buttons.
 */
@Composable
internal fun LiveItemRow(
  item: LiveItem,
  open: Boolean,
  act: LiveActions,
  focus: androidx.compose.ui.focus.FocusRequester? = null,
  waiting: Boolean = false,
) {
  val state = rememberRowShown()
  val shown = state.shown()
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val toggle = { act.toggleItem(item.key) }
  val words = remember { MutableInteractionSource() }
  val overWords by words.collectIsHoveredAsState()
  var rowWidth by remember { mutableIntStateOf(0) }
  Box(Modifier.onSizeChanged { rowWidth = it.width }) {
    Row(
      Modifier.fillMaxWidth().height(Kit.size.row1.dp).clip(shape)
        .background(if (shown.over && colors.hoverOutline == null) colors.surfaceControl else androidx.compose.ui.graphics.Color.Transparent, shape)
        .kitFocusRing(shown.ring, shape)
        .onPreviewKeyEvent { event ->
          if (!state.focused || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
          when (event.key) {
            Key.DirectionRight -> { if (!open) toggle(); true }
            Key.DirectionLeft -> { if (open) toggle(); true }
            else -> false
          }
        }
        .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
        .kitRowBehaviour(state, item.said, null, toggle)
        .semantics { stateDescription = detailsText(if (open) "live.expanded" else "live.collapsed") }
        .testTag("live-${item.key}")
        .padding(horizontal = KitSpace.dp.s1),
      horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5), verticalAlignment = Alignment.CenterVertically,
    ) {
      LineIcon(if (open) CHEVRON_DOWN_ICON else CHEVRON_RIGHT_ICON, colors.inkMuted, size = TRIGGER_CHEVRON.toFloat())
      val (kind, ink) = if (waiting && !item.ended) RingKind.Live to colors.warning else when (item.mark) {
        ItemMark.Ring -> RingKind.Live to colors.inkMuted
        ItemMark.Dashed -> RingKind.Dashed to colors.inkMuted
        ItemMark.Closed -> RingKind.Closed to colors.inkMuted
        ItemMark.Failed -> RingKind.Failed to colors.danger
      }
      KitRing(kind, ink, Kit.size.icon, turning = !item.ended, frozen = shown.over || shown.ring || shown.inside)
      LineIcon(if (item.kind == LiveKind.COMMAND) TERMINAL_ICON else SUBAGENT_ICON, colors.inkMuted, size = Kit.size.icon.toFloat())
      val style = (if (item.code) Kit.type.code else Kit.type.body).copy(color = if (item.ended) colors.inkMuted else colors.ink)
      Box(Modifier.weight(1f).hoverable(words)) {
        BasicText(item.what, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false)
      }
      val buttons = shown.over || shown.inside
      Row(Modifier.padding(start = KitSpace.dp.s2), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5), verticalAlignment = Alignment.CenterVertically) {
        if (buttons) {
          IconButton(JUMP_ICON, detailsText("live.showInChat"), { act.showInChat(item) }, size = IconButtonSize.Row, said = item.showSaid, onHoverGround = shown.over)
          item.stop?.let { look ->
            IconButton(rowStopGlyph, item.stopTip, { act.stop(item) }, size = IconButtonSize.Row, enabled = look.enabled, said = item.stopSaid,
                       focusableWhenDisabled = true, danger = true, onHoverGround = shown.over)
          }
        }
        else if (waiting && !item.ended) {
          BasicText("needs you", style = Kit.type.secondary.copy(color = colors.warning), maxLines = 1, softWrap = false)
        }
        else EndWords(item)
      }
    }
    // The whole command, under the pointer on the words: a popup like a tooltip, 4 below the row, from 38 to 8 short of its right.
    if (overWords && item.code) {
      val density = androidx.compose.ui.platform.LocalDensity.current
      val (at, below, wide) = with(density) { Triple(foldIndent.roundToPx(), (Kit.size.row1 + KitSpace.s1).dp.roundToPx(), (rowWidth - foldIndent.roundToPx() - KitSpace.dp.s2.roundToPx()).coerceAtLeast(0).toDp()) }
      Popup(alignment = Alignment.TopStart, offset = IntOffset(at, below)) {
        Box(Modifier.width(wide).kitPopupFrame().padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1_5)) {
          BasicText(item.entry.command, style = Kit.type.code.copy(color = colors.ink))
        }
      }
    }
  }
  item.notice?.let { notice ->
    BasicText(
      // Said once when it comes: a polite live region, which speaks when its words change.
      notice.text, Modifier.padding(start = foldIndent, bottom = KitSpace.dp.s1).semantics { contentDescription = notice.text; liveRegion = LiveRegionMode.Polite },
      style = Kit.type.secondary.copy(color = if (notice.warning) colors.warning else colors.inkMuted),
    )
  }
  if (open) {
    // A fold scrolled out of sight reads no output: it is shown while some of it is inside the window's view.
    var inView by remember { mutableStateOf(true) }
    Column(
      Modifier.padding(start = foldIndent, top = KitSpace.dp.s0_5, bottom = KitSpace.dp.s1_5).onGloballyPositioned { inView = it.boundsInWindow().height > 0f },
      verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5),
    ) {
      androidx.compose.runtime.CompositionLocalProvider(LocalFoldShown provides inView) {
        if (item.kind == LiveKind.COMMAND) CommandFold(item, act) else StepsFold(item, act)
      }
    }
  }
}

/** The end of an item at rest: its parts joined with ` · `, Stopped in `ink`, Failed in `danger`. */
@Composable
private fun EndWords(item: LiveItem) {
  val colors = Kit.colors
  val text = buildAnnotatedString {
    item.end.forEachIndexed { i, part ->
      if (i > 0) append(" · ")
      val color = when (part.tone) {
        EndTone.Muted -> colors.inkMuted
        EndTone.Ink -> colors.ink
        EndTone.Danger -> colors.danger
      }
      withStyle(SpanStyle(color = color)) { append(part.text) }
    }
  }
  BasicText(text, Modifier.padding(end = KitSpace.dp.s1), style = Kit.type.secondaryTnum.copy(color = colors.inkMuted), maxLines = 1, softWrap = false)
}

/**
 * The fold of a command: the whole command, the last six lines of its output (the last in `ink`), then
 * `Last 6 of 1,204 lines` and Show all; an ended command with no lines counted says its note instead.
 */
@Composable
internal fun CommandFold(item: LiveItem, act: LiveActions) {
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val box = Modifier.fillMaxWidth().clip(shape).background(colors.surfaceSunken, shape).border(KitSpace.stroke, colors.border, shape)
    .padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1_5)
  Box(box) { BasicText(item.entry.command, style = Kit.type.code.copy(color = colors.ink)) }
  val output = act.output(item)
  if (output?.restarted == true) BasicText(detailsText("live.restarted"), style = Kit.type.secondary.copy(color = colors.inkMuted))
  val lines = output?.lines.orEmpty().takeLast(FOLD_LINES)
  if (lines.isNotEmpty()) Column(box.testTag("live-output-${item.key}")) {
    lines.forEachIndexed { i, line ->
      // Ruling 17: a line too long is cut at the right edge.
      BasicText(line.ifEmpty { " " }, style = Kit.type.code.copy(color = if (i == lines.lastIndex) colors.ink else colors.inkMuted), maxLines = 1, overflow = TextOverflow.Clip, softWrap = false)
    }
  }
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
    val total = output?.total
    val foot = when {
      output != null && total == null -> detailsText("live.lastLines")
      total != null && total > 0 -> detailsText("live.lines").format(lines.size, "%,d".format(java.util.Locale.US, total))
      else -> item.note
    }
    foot?.let { BasicText(it, style = Kit.type.secondaryTnum.copy(color = colors.inkMuted)) }
    Spacer(Modifier.weight(1f))
    if (output != null && (total == null || total > 0)) FoldLink(detailsText("live.showAll")) { act.showAll(item) }
  }
  if (output?.total?.let { it > 0 } == true) item.note?.let { BasicText(it, style = Kit.type.secondary.copy(color = colors.inkMuted)) }
}

/** The fold of a subagent: its last three steps (a 12 ring, the step, its time), then `Last 3 of 9 steps` and Show in chat. */
@Composable
internal fun StepsFold(item: LiveItem, act: LiveActions) {
  val colors = Kit.colors
  val steps = act.steps(item)
  Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5)) {
    steps?.steps.orEmpty().takeLast(FOLD_STEPS).forEach { step -> androidx.compose.runtime.key(step.key) { StepRow(step) } }
  }
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
    steps?.let { BasicText(detailsText("live.steps").format(minOf(FOLD_STEPS, it.steps.size), it.total), style = Kit.type.secondaryTnum.copy(color = colors.inkMuted)) }
    Spacer(Modifier.weight(1f))
    FoldLink(detailsText("live.showInChat")) { act.showInChat(item) }
  }
}

/** A step of a subagent's fold: a 12 ring that turns while the step runs and holds still under the pointer, its words, its time. */
@Composable
private fun StepRow(step: StepView) {
  val colors = Kit.colors
  val pointer = remember { MutableInteractionSource() }
  val over by pointer.collectIsHoveredAsState()
  Row(
    // The ring says nothing: the row says its words, its time, and whether it runs or waits.
    Modifier.fillMaxWidth().height(STEP_ROW_H.dp).hoverable(pointer).semantics(mergeDescendants = true) {
      val state = if (step.asks) detailsText("live.state.asks") else if (step.live) detailsText("live.state.running") else ""
      contentDescription = listOf(step.text, step.time, state).filter { it.isNotEmpty() }.joinToString(", ")
    },
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5), verticalAlignment = Alignment.CenterVertically,
  ) {
    KitRing(if (step.live) RingKind.Live else if (step.asks) RingKind.Ask else RingKind.Closed, if (step.asks) colors.warning else colors.inkMuted, RING_STEP, turning = step.live, frozen = over)
    BasicText(step.text, Modifier.weight(1f).clearAndSetSemantics {}, style = Kit.type.secondary.copy(color = colors.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
    BasicText(step.time, Modifier.clearAndSetSemantics {}, style = Kit.type.secondaryTnum.copy(color = colors.inkMuted), maxLines = 1)
  }
}

/** A link of a fold: `link` words, a Tab stop, Enter acts. */
@Composable
private fun FoldLink(text: String, onClick: () -> Unit) {
  val state = rememberRowShown()
  val shown = state.shown()
  BasicText(
    text,
    Modifier.kitFocusRing(shown.ring, RoundedCornerShape(KitRadius.dp.control)).kitRowBehaviour(state, text, null, onClick),
    style = Kit.type.secondary.copy(color = Kit.colors.link),
  )
}

/**
 * The groups of live work of Details › Now (board #79 L2, L3): after the reply, `Reply · done` folds the reply's
 * steps ([reply], folded by default); then `Background · N` (open) and `Ended · M` (folded). While a turn runs only
 * the Background group, under the steps. No group is drawn that [groups] does not have.
 */
@Composable
internal fun LiveGroupsView(groups: LiveGroups, act: LiveActions, reply: @Composable () -> Unit) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1)) {
    if (groups.reply) {
      val folded = act.groupFolded(LiveGroup.Reply)
      LiveGroupHead(groupHead(LiveGroup.Reply), detailsText("live.group.reply.count"), folded, { act.toggleGroup(LiveGroup.Reply) })
      if (!folded) Column(Modifier.padding(start = (KitSpace.s1 + TRIGGER_CHEVRON + KitSpace.s1_5).dp), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5)) { reply() }
    }
    else reply()
    groups.background?.let { items ->
      val folded = act.groupFolded(LiveGroup.Background)
      // Running now's Details focuses the first item, or the head when the items ended meanwhile.
      val headFocus = act.focusFirst?.takeIf { items.isEmpty() || folded }
      LiveGroupHead(groupHead(LiveGroup.Background), items.size.toString(), folded, { act.toggleGroup(LiveGroup.Background) },
                    if (headFocus != null) Modifier.focusRequester(headFocus) else Modifier)
      if (!folded) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5)) {
        if (items.isEmpty() && groups.emptyLine) BasicText(
          LIVE_EMPTY_LINE,
          Modifier.padding(start = (KitSpace.s1 + TRIGGER_CHEVRON + KitSpace.s2 + KitSpace.s0_5).dp, top = KitSpace.dp.s1_5, bottom = KitSpace.dp.s2, end = KitSpace.dp.s2),
          style = Kit.type.secondary.copy(color = Kit.colors.inkSubtle),
        )
        items.forEachIndexed { i, item -> androidx.compose.runtime.key(item.key) { LiveItemRow(item, act.itemOpen(item.key), act, act.focusFirst.takeIf { i == 0 }) } }
      }
    }
    groups.ended?.let { items ->
      val folded = act.groupFolded(LiveGroup.Ended)
      LiveGroupHead(groupHead(LiveGroup.Ended), items.size.toString(), folded, { act.toggleGroup(LiveGroup.Ended) })
      if (!folded) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5)) {
        for (item in items) androidx.compose.runtime.key(item.key) { LiveItemRow(item, act.itemOpen(item.key), act) }
      }
    }
  }
}
