package j3.ui.kit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import j3.ui.HoverPlace
import j3.ui.Line2
import j3.ui.PrTone
import j3.ui.RowKind
import j3.ui.RowTone
import j3.ui.SubagentRow
import j3.ui.ThreadRow
import j3.ui.ThreadStatus
import j3.ui.chat.LineIcon
import j3.ui.hoverPlace
import j3.ui.line2
import j3.ui.linesText
import j3.ui.oneLine
import j3.ui.rowSaid
import j3.ui.stateWord
import j3.ui.ANSWER_LINES
import j3.ui.answerAsked
import j3.ui.answerFits
import j3.ui.answerOffered

/**
 * The colours of one thread row of version A in one state: its [ground]; the [title] (in `bodyStrong` when
 * [titleStrong]); the state [word] and its [dot]; the [time]; [line2] in its tone; the [meta] (project, review
 * arrow, pin); the starter [link]; the glyph of a pull request on its chip ([prGlyph], null for none); the lines
 * [added] and [removed]. No colour has an alpha: nothing fades.
 */
data class ThreadRowLook(
  val ground: Color, val title: Color, val titleStrong: Boolean, val word: Color, val dot: Color, val time: Color, val line2: Color,
  val meta: Color, val link: Color, val prGlyph: Color?, val added: Color, val removed: Color,
)

/** The colour of [tone] as words on a row that is not selected. */
private fun toneColor(tone: RowTone, colors: KitColors): Color = when (tone) {
  RowTone.Quiet -> colors.inkMuted
  RowTone.Success -> colors.success
  RowTone.Warning -> colors.warning
  RowTone.Danger -> colors.danger
}

/**
 * The look of a thread row (Kit.png frame 3, plan #47 Call 12). Hover `surfaceControl` (High Contrast: no ground, an
 * outline); selected `selection`, its time and meta `inkOnSelectionMuted`, and its word, a line 2 with a tone, a read
 * title, the starter link and the lines changed `ink`; the dot keeps its state's colour, white in High Contrast
 * ([dotColor]). A [quietTitle] uses `body` in `inkMuted`. An [unread] row's time is `ink`. The glyph
 * of a pull request stands on its chip's `surfaceControl`: merged `prMerged`, open `success`, closed `danger`, draft `inkMuted`.
 */
fun threadRowLook(
  colors: KitColors, mode: KitMode, selected: Boolean, over: Boolean, quietTitle: Boolean, unread: Boolean, word: RowTone?, dot: DotState?,
  line2: RowTone, pr: PrTone?,
): ThreadRowLook {
  val c = colors
  val ground = when {
    selected -> c.selection
    over && c.hoverOutline == null -> c.surfaceControl
    else -> Color.Transparent
  }
  val quietOnRow = if (selected) c.inkOnSelectionMuted else c.inkMuted
  return ThreadRowLook(
    ground = ground,
    title = if (!quietTitle || selected) c.ink else c.inkMuted,
    titleStrong = !quietTitle,
    // A word without a dot is no live state: it is as quiet as the time beside it.
    word = if (dot == null) quietOnRow else if (selected) stateWordOnSelection(c) else toneColor(word ?: RowTone.Quiet, c),
    dot = dot?.let { dotColor(it, selected, mode, c) } ?: Color.Transparent,
    time = if (unread) c.ink else quietOnRow,
    line2 = when {
      line2 == RowTone.Quiet -> quietOnRow
      selected -> c.ink
      else -> toneColor(line2, c)
    },
    meta = quietOnRow,
    link = if (selected) c.ink else c.link,
    prGlyph = when (pr) {
      null -> null
      PrTone.Merged -> c.prMerged
      PrTone.Open -> c.success
      PrTone.Closed -> c.danger
      PrTone.Draft -> c.inkMuted
    },
    added = if (selected) c.ink else c.success,
    removed = if (selected) c.ink else c.danger,
  )
}

/** The heights of a thread row's two lines, from the type: line 1 holds the body, the badge and the dot; line 2 the secondary. */
data class RowSlots(val line1: Int, val line2: Int)

/** Line 1 is `max(body.line, badge, dot)` (18 at 13), line 2 the `secondary` line (16 at 13): they grow with the font. */
fun rowSlots(type: KitTypeSet, badge: Int, dot: Int): RowSlots = RowSlots(maxOf(type.body.line, badge, dot), type.secondary.line)

/** A project's mark: a square of 8 with corner 2; a thread with no project has its dashed outline. */
const val PROJECT_MARK = 8
private const val PROJECT_MARK_CORNER = 2
private const val PROJECT_MARK_DASH = 2f
private const val PROJECT_MARK_STROKE = 1f

/** The pin after a pinned row's title, and the glyph of a pull request on its chip. */
private const val ROW_GLYPH = 12

/** How far a subagent row's words stand in (frame 3 `.kid`). */
const val CHILD_INSET = 32

/** How far a review row stands in under the row it reviews. */
const val REVIEW_INSET = KitSpace.s4

/** The label bar: 2 wide at the row's left edge, `s2` from its top and bottom, corner 1. */
private const val LABEL_BAR = KitSpace.s0_5
private const val LABEL_BAR_CORNER = 1f

/**
 * Narrow rows give way (plan #47 Call 11): under a panel of 260 the project's name goes, under 220 only Done rows keep the mark. The
 * row is the panel less the list's padding (`s2` each side).
 */
private const val NAME_GOES = 260 - 2 * KitSpace.s2
private const val MARK_GOES = 220 - 2 * KitSpace.s2

/** The width of the outline of a row under the pointer in High Contrast. */
private const val HOVER_OUTLINE = 1

/**
 * Narrow rows: under a panel of 220 the chip of a pull request and the lines changed go too, before the state word and
 * the time, which never do.
 */
private const val CHIP_GOES = MARK_GOES

/** Under this width of a row `Reply done · ` goes first from line 2; `Background · 2` stays (#79 L1: about 280). */
const val ROW_REPLY_WORDS_MIN = 280 - 2 * KitSpace.s2

/** The test tags of a row's two lines. */
const val THREAD_ROW_LINE1 = "thread-row-line1"
const val THREAD_ROW_LINE2 = "thread-row-line2"

/** The test tag of the link to the starter on line 2. */
const val STARTER_LINK = "thread-row-starter"

/** The test tags of a row's card and of each of its lines. */
const val THREAD_ROW_CARD = "thread-row-card"
const val THREAD_ROW_CARD_LINE = "thread-row-card-line"

/** How far in under its row a row's card stands, and how far before the row's right it ends (Kit.png frame 3 `tipcard`). */
internal const val CARD_IN = 32
internal const val CARD_END = 8

/** The least height of a line of the card, and the width of its icon's place (`tipcard`). */
private const val CARD_LINE = 20
private const val CARD_ICON = 16

/** The most lines one line of the card wraps to. */
private const val CARD_LINES = 3

internal val TALK_ICON = listOf("M3 4h10v7H7l-3 2.5V11H3z")
private val FOLDER_ICON = listOf("M2.5 4.5h4l1.5 1.5h5.5v7h-11z")
private val LAYERS_ICON = listOf("M8 2.5l5.5 3L8 8.5 2.5 5.5z", "M2.5 8.5L8 11.5l5.5-3", "M2.5 11L8 14l5.5-3")
private val FILE_ICON = listOf("M4 2.5h5l3 3v8H4z", "M9 2.5v3h3")
private val STARTER_ICON = listOf("M11.5 11.5L4.5 4.5", "M4.5 9.5v-5h5")

/**
 * A row's card (Kit.png frame 3 `tipcard`): a [Popover] with padding `s2` × `s3`, one line a [line][TipLine], gap
 * `s1`, each at least [CARD_LINE] high: its badge or icon in a place [CARD_ICON] wide, then its words in `secondary`,
 * the quiet parts ([j3.ui.tipParts]) in `inkMuted`.
 */
@Composable
fun KitThreadCard(lines: List<j3.ui.TipLine>, modifier: Modifier = Modifier) {
  val colors = Kit.colors
  Popover(modifier.testTag(THREAD_ROW_CARD), padding = androidx.compose.foundation.layout.PaddingValues(horizontal = KitSpace.dp.s3, vertical = KitSpace.dp.s2)) {
    Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1)) {
      for (line in lines) {
        Row(
          Modifier.heightIn(min = CARD_LINE.dp).testTag(THREAD_ROW_CARD_LINE),
          horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(Modifier.size(CARD_ICON.dp), contentAlignment = Alignment.Center) { CardIcon(line) }
          val parts = j3.ui.tipParts(line)
          val words = buildAnnotatedString {
            if (parts.lead.isNotEmpty()) withStyle(SpanStyle(color = colors.inkMuted)) { append(parts.lead); append(" ") }
            append(parts.text)
            if (parts.tail.isNotEmpty()) withStyle(SpanStyle(color = colors.inkMuted)) { append(" "); append(parts.tail) }
          }
          // Long words (a branch, a title, why a worktree is kept) wrap: the card is their only place under the pointer.
          BasicText(words, style = Kit.type.secondary.copy(color = colors.ink), maxLines = CARD_LINES, overflow = TextOverflow.Ellipsis)
        }
      }
    }
  }
}

/** The badge of the agent of [line], or the icon of its kind, in `inkMuted`. */
@Composable
private fun CardIcon(line: j3.ui.TipLine) {
  val muted = Kit.colors.inkMuted
  val icon = when (line.kind) {
    j3.ui.TipKind.State -> return line.dot?.let { StatusDot(it) } ?: Unit
    j3.ui.TipKind.Agent, j3.ui.TipKind.CheckedBy -> return AgentBadge(line.agentId ?: REPLAY_AGENT, line.text, size = BadgeSize.Inline)
    j3.ui.TipKind.Place -> if (line.text == j3.ui.OWN_WORKTREE || line.muted == j3.ui.OWN_WORKTREE) WORKTREE_ICON else FOLDER_ICON
    j3.ui.TipKind.Talked -> TALK_ICON
    j3.ui.TipKind.Subagents -> LAYERS_ICON
    j3.ui.TipKind.Pull -> PULL_ICON
    j3.ui.TipKind.ReadOnly -> FILE_ICON
    j3.ui.TipKind.WorktreeKept -> WORKTREE_ICON
    j3.ui.TipKind.StartedBy -> STARTER_ICON
  }
  LineIcon(icon, muted)
}

/**
 * Where a row's card stands: [inPx] in from the row's left and [gapPx] under it; where there is no room under the
 * row, over it; where there is room on neither side, on the side with more room, cut by the window. Never on the row:
 * the pointer on the row would be on the card.
 */
internal class CardPlace(private val inPx: Int, private val gapPx: Int) : androidx.compose.ui.window.PopupPositionProvider {
  override fun calculatePosition(
    anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize,
    layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize,
  ): androidx.compose.ui.unit.IntOffset {
    val under = anchorBounds.bottom + gapPx
    val over = anchorBounds.top - gapPx - popupContentSize.height
    val y = when {
      under + popupContentSize.height <= windowSize.height -> under
      over >= 0 -> over
      windowSize.height - under >= anchorBounds.top - gapPx -> under
      else -> over
    }
    return androidx.compose.ui.unit.IntOffset(anchorBounds.left + inPx, y)
  }
}

/**
 * [content], a row, with its card ([KitThreadCard] of [lines]) under it after [TOOLTIP_DELAY_MS] while the pointer is
 * [over] it. The card goes when the pointer leaves the row, presses or scrolls, and it takes no focus: the pointer that
 * moves onto it has left the row, so a press there is the press of what is under it.
 */
@Composable
fun KitThreadCardArea(lines: List<j3.ui.TipLine>, over: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  var shown by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
  var pressed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
  if (!over) pressed = false
  androidx.compose.runtime.LaunchedEffect(over, pressed, lines) {
    shown = false
    if (over && !pressed && lines.isNotEmpty()) {
      kotlinx.coroutines.delay(TOOLTIP_DELAY_MS.toLong())
      shown = true
    }
  }
  var width by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }
  val density = androidx.compose.ui.platform.LocalDensity.current
  Box(
    modifier.onSizeChanged { width = it.width }.pointerInput(Unit) {
      awaitPointerEventScope {
        while (true) {
          // A press or a scroll takes the card away until the pointer comes again.
          val type = awaitPointerEvent(PointerEventPass.Initial).type
          if (type == PointerEventType.Press || type == PointerEventType.Scroll) pressed = true
        }
      }
    },
  ) {
    content()
    if (shown && over && !pressed) {
      val inPx = with(density) { CARD_IN.dp.roundToPx() }
      val place = remember(inPx, density) { CardPlace(inPx, with(density) { KitSpace.dp.s1.roundToPx() }) }
      androidx.compose.ui.window.Popup(popupPositionProvider = place, properties = androidx.compose.ui.window.PopupProperties(focusable = false)) {
        val cardWidth = with(density) { (width - inPx - CARD_END.dp.roundToPx()).coerceAtLeast(0).toDp() }
        KitThreadCard(lines, Modifier.width(cardWidth))
      }
    }
  }
}

/** The arrow before a review row's badge. */
private const val REVIEW_ARROW = "↳"

/** What the chevron of a row with subagents says. */
const val SHOW_SUBAGENTS = "Show subagents"
const val HIDE_SUBAGENTS = "Hide subagents"

private val PIN_ICON = listOf("M9.5 2.5l4 4-1.7.6-2.3 2.3.3 2.6-1.2 1.2-6-6 1.2-1.2 2.6.3 2.3-2.3z", "M5.5 10.5L2.5 13.5")
private val WORKTREE_ICON = listOf("M2.5 3.5h4v3h-4z", "M9.5 9.5h4v3h-4z", "M4.5 6.5v4.5h5")

/** A circle of radius [r] round ([x], [y]) as a path. */
private fun ring(x: Float, y: Float, r: Float) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"
private val MERGED_ICON = listOf(ring(4.5f, 3.5f, 1.5f), ring(4.5f, 12.5f, 1.5f), ring(11.5f, 11f, 1.5f), "M4.5 5v6M4.5 5c0 3 3 6 5.5 6")
private val PULL_ICON = listOf(ring(4.5f, 3.5f, 1.5f), ring(4.5f, 12.5f, 1.5f), ring(11.5f, 12.5f, 1.5f), "M4.5 5v6M11.5 11V6.5a2 2 0 0 0-2-2H7.5M9 3l-1.5 1.5L9 6")

/**
 * A thread row of version A (Kit.png frame 3), drawn from [row] by the kit's tokens only. Line 1: the label bar, the
 * agent badge (and the chevron of its subagents), the title, a pin, then the state word with its dot and time, or the
 * time, or `draft`, and a pull request's chip. Line 2, under the title: what the thread does or needs ([line2]), the
 * project and the lines changed. Read Done rows keep both lines and use a quiet title. [buttons] stand where [hoverPlace] says,
 * while the pointer is over the row or the focus is inside it; [answer] is under line 2. The row says
 * [rowSaid]. In a [KitList], [inList] is what the list shows of the row; else the row is a Tab stop of its own.
 */
@Composable
fun KitThreadRow(
  row: ThreadRow, modifier: Modifier = Modifier, inList: RowShown? = null, kidsOpen: Boolean = true, onToggleKids: () -> Unit = {},
  buttons: (@Composable RowScope.() -> Unit)? = null, onStarter: (String) -> Unit = {},
  onOpen: (() -> Unit)? = null, onMenu: (() -> Unit)? = null, customActions: List<CustomAccessibilityAction> = emptyList(),
  state: RowShownState = rememberRowShown(),
  /** Approve once or Deny of a selected approval ([answerOffered]): the choice's id. Null: the row answers nothing. */
  onAnswer: ((String) -> Unit)? = null,
  /** The request was answered from this row: its buttons are off. */
  answerPressed: Boolean = false,
  /** Told whether line 1 had no room for the state word and drew only its dot. */
  onWordDropped: (Boolean) -> Unit = {},
  /** What a drop on the row does, while files are over it: it stands at the end of the row's last line of words, in place of the project or the buttons. */
  dropWords: String? = null,
  /** The field for the name, in the place of the title while the thread is renamed. The row's buttons are away then. */
  nameField: (@Composable () -> Unit)? = null,
) {
  val colors = Kit.colors
  val mode = Kit.mode
  val own = state.shown()
  val shown = inList?.copy(over = own.over) ?: own
  // The dot of a working row holds still while the row is under the pointer or has the focus (#74, M4).
  val still = shown.over || shown.ring || shown.inside
  val one = oneLine(row)
  val quiet = one || (row.kind == RowKind.DONE && !row.unread)
  val word = stateWord(row)
  val second = line2(row)
  val look = threadRowLook(colors, mode, row.selected, shown.over, quiet, row.unread, word?.tone, word?.dot, second?.tone ?: RowTone.Quiet, row.prTone)
  val slots = rowSlots(Kit.px, badgeSide(BadgeSize.Inline, Kit.px.badge.line), Kit.size.dot)
  // Kit.png frame 3: a selected row that is not under the pointer keeps its time and project ("Selected approval").
  val buttonsDue = buttons != null && (shown.over || shown.ring || (inList == null && shown.inside && !state.byPointer))
  val showButtons = buttonsDue && dropWords == null && nameField == null
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val label = row.label?.let { KitLabels.of(it, dark = mode != KitMode.Light) }?.let { kitColor(it) }
    ?.let { if (row.selected) markOnSelection(KitMark.Label, it, mode, colors) else it }
  var frame = modifier.fillMaxWidth()
  if (row.reviews) frame = frame.padding(start = REVIEW_INSET.dp)
  frame = frame.heightIn(min = (if (one) Kit.size.row1 else Kit.size.row2).dp).clip(shape).background(look.ground, shape)
  if (shown.over && !row.selected && colors.hoverOutline != null) frame = frame.border(HOVER_OUTLINE.dp, colors.hoverOutline, shape)
  frame = frame.kitFocusRing(shown.ring, shape, FOCUS_OFFSET_ROW)
    .let { if (inList != null) it.kitListRowBehaviour(state, rowSaid(row), onMenu, onOpen, customActions, selected = row.selected) else it.kitRowBehaviour(state, rowSaid(row), onMenu, onOpen, customActions, selected = row.selected) }
  if (label != null) frame = frame.drawWithContent {
    drawContent()
    val inset = KitSpace.s2.dp.toPx()
    drawRoundRect(label, Offset(0f, inset), Size(LABEL_BAR.dp.toPx(), size.height - 2 * inset), CornerRadius(LABEL_BAR_CORNER.dp.toPx()))
  }
  val place = hoverPlace(row)
  val asked = onAnswer != null && answerAsked(row)
  val verticalInset = when {
    one -> 0.dp
    row.kind == RowKind.WORKING -> KitSpace.dp.s1_5
    else -> KitSpace.dp.s0_5
  }
  BoxWithConstraints(frame) {
    val room = maxWidth.value
    // Under a panel of 220 the gaps of line 1 are `s1`: the title keeps its start beside the word and the time. Line 2
    // starts under the title.
    val gap = if (room >= MARK_GOES) KitSpace.dp.s2 else KitSpace.dp.s1
    // A review row has its arrow before the badge: line 2 starts past it too.
    val arrowStyle = Kit.type.body.copy(color = look.meta)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val arrow = if (row.reviews) with(density) { measurer.measure(REVIEW_ARROW, arrowStyle).size.width.toDp() } + gap else 0.dp
    val inset = badgeSide(BadgeSize.Inline, Kit.px.badge.line).dp + gap + arrow
    // A row that answers in place: its buttons and Approve once and Deny are one group, which Tab from the list reaches.
    val groupAll = asked && inList != null
    // Tab into that group starts at the row's own buttons, then goes on to the answer.
    val enterButtons = groupAll && showButtons && place == HoverPlace.Line2
    Column(
      Modifier.fillMaxWidth()
        // Reachable only with a button to go to: the row's own, shown while the focus is on it.
        .then(if (groupAll) actionsGroup(inList!!, reachable = showButtons, requested = !enterButtons) else Modifier)
        .padding(horizontal = KitSpace.dp.s2)
        // A row that answers in place has more room over and under it (Kit.png frame 3, "Selected approval").
        .padding(top = if (asked) KitSpace.dp.s1_5 else verticalInset, bottom = if (asked) KitSpace.dp.s1 else verticalInset)
        .heightIn(min = (if (one) Kit.size.row1 else 0).dp),
      verticalArrangement = if (one) Arrangement.Center else Arrangement.spacedBy(KitSpace.dp.s0_5),
    ) {
      Row(Modifier.fillMaxWidth().height(slots.line1.dp).testTag(THREAD_ROW_LINE1), horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
        if (row.reviews) BasicText(REVIEW_ARROW, Modifier.clearAndSetSemantics {}, style = arrowStyle, maxLines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically) {
          Box(Modifier.clearAndSetSemantics {}) { AgentBadge(row.agentId, row.agentName, size = BadgeSize.Inline) }
          if (row.children.isNotEmpty()) {
            // In a list the keys fold it (Left and Right): it is no Tab stop there.
            Box(Modifier.focusProperties { canFocus = inList == null }.clickable(onClick = onToggleKids).semantics { contentDescription = if (kidsOpen) HIDE_SUBAGENTS else SHOW_SUBAGENTS; role = Role.Button }) {
              FoldChevron(kidsOpen, look.meta)
            }
          }
        }
        val title = if (look.titleStrong) Kit.type.bodyStrong else Kit.type.body
        val onLine1 = showButtons && place == HoverPlace.Line1
        // The chip stands at the right of the title's place, and goes before the title's start does (Call 11).
        val titleKept = with(density) { measurer.measure(TITLE_KEPT, title).size.width.toDp() }
        // The title's first letter and "…", and the pin after it when the row has one.
        // The text's own cut needs a little more than the two glyphs measured alone: `s0_5` more.
        val wordKept = if (nameField != null) FIELD_KEPT.dp else with(density) { measurer.measure(row.title.take(1) + ELLIPSIS, title).size.width.toDp() } + KitSpace.dp.s0_5 +
          if (row.pinMark) ROW_GLYPH.dp + KitSpace.dp.s1 else 0.dp
        // Where line 1 has no room for the badge, the title's start, the word and the time, the word goes and its dot
        // stays (the user, 2026-12-16); the card and the row's words still say it.
        val dropped = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
        val reported by androidx.compose.runtime.rememberUpdatedState(onWordDropped)
        androidx.compose.runtime.LaunchedEffect(dropped.value) { reported(dropped.value) }
        val settledProject = one && row.projectLabel.isNotEmpty()
        val settledProjectName = settledProject && room >= NAME_GOES
        TitleAndChip(
          Modifier.weight(1f), titleKept, gap,
          // A row of two lines has its chip on line 2, after the project (ThreadListA.png A4).
          chip = if (one && !onLine1 && dropWords == null && room >= CHIP_GOES && row.prTone != null) ({ RowChip(row, look) }) else null,
          end = if (one && dropWords != null) ({ KitDropTag(dropWords) }) else if (onLine1) null else ({
            RowEnd(row, look, word?.word, word?.dot, frozen = still, projectShown = settledProject, projectNameShown = settledProjectName)
          }),
          endShort = when {
            onLine1 || (one && dropWords != null) -> null
            word != null -> ({ RowEnd(row, look, word.word, word.dot, wordShown = false, frozen = still) })
            settledProjectName -> ({ RowEnd(row, look, null, null, frozen = still, projectShown = true, projectNameShown = false) })
            else -> null
          },
          dropped = if (word != null) dropped else null,
          wordKept = if (settledProjectName && word == null) titleKept else wordKept,
          endWidthFull = endWidth(row, word?.word, measurer, projectShown = settledProject, projectNameShown = settledProjectName),
        ) {
          if (nameField != null) nameField()
          else Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically) {
            BasicText(row.title, Modifier.weight(1f, fill = false), style = title.copy(color = look.title), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            if (row.pinMark) LineIcon(PIN_ICON, look.meta, size = ROW_GLYPH.toFloat())
          }
        }
        if (onLine1) RowButtons(if (groupAll) null else inList, buttons!!)
      }
      if (!one && asked && second != null) {
        AnswerLines(
          row, second, look, slots, inset, room, answerOffered(row), answerPressed, onAnswer!!, inList != null, onStarter,
          buttons = if (showButtons && place == HoverPlace.Line2) buttons else null, buttonsFocus = inList?.actionsFocus.takeIf { enterButtons },
          actionCount = if (buttons == null) 0 else j3.ui.hoverButtons(row).size, dropWords = dropWords,
        )
      }
      else if (!one) {
        Row(
          Modifier.fillMaxWidth().heightIn(min = slots.line2.dp).testTag(THREAD_ROW_LINE2).padding(start = inset),
          horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(Modifier.weight(1f)) { if (second != null) Line2Words(second, look, row.selected, inList != null, onStarter, wide = room >= ROW_REPLY_WORDS_MIN) }
          val project = @Composable {
            RowProject(
              row, look, nameShown = room >= NAME_GOES, markShown = row.kind == RowKind.DONE || room >= MARK_GOES,
              linesShown = room >= CHIP_GOES, chipShown = room >= CHIP_GOES,
            )
          }
          if (dropWords != null) Box(contentAlignment = Alignment.CenterEnd) {
            // The project gives only its height, unless the buttons had its place: a chip makes the line higher, and the row stays as high under the pointer.
            if (!buttonsDue || place != HoverPlace.Line2) Box(Modifier.layout { measurable, constraints -> measurable.measure(constraints).let { layout(0, it.height) {} } }) { project() }
            KitDropTag(dropWords)
          }
          else if (showButtons && place == HoverPlace.Line2) {
            Box(Modifier.height(slots.line2.dp), contentAlignment = Alignment.Center) {
              RowButtons(if (groupAll) null else inList, buttons!!)
            }
          }
          else project()
        }
      }
    }
  }
}

/**
 * The row's buttons. In a list, on the row the focus is on, Tab from the list goes to them ([RowShown.actionsFocus]),
 * as it goes to a [KitRow]'s actions.
 */
@Composable
private fun RowButtons(inList: RowShown?, buttons: @Composable RowScope.() -> Unit) {
  val group = if (inList != null) actionsGroup(inList, reachable = true) else Modifier
  Row(group, horizontalArrangement = Arrangement.spacedBy(ROW_ACTION_GAP.dp), verticalAlignment = Alignment.CenterVertically) { buttons() }
}

/**
 * The group of a row's actions in a list: on the row the focus is on, the list's Tab goes to it, and it tells the list
 * when the focus is inside it ([RowShown.actionsFocus], [RowShown.actionsFocused], [RowShown.actionsShown]).
 */
@Composable
private fun actionsGroup(inList: RowShown, reachable: Boolean, requested: Boolean = true): Modifier {
  val actionsFocus = inList.actionsFocus.takeIf { reachable }
  val told = inList.actionsFocused
  // Not [requested]: the list's Tab goes to a part inside the group, which holds the requester itself.
  var group: Modifier = if (actionsFocus != null) (if (requested) Modifier.focusRequester(actionsFocus) else Modifier).focusGroup() else Modifier
  if (told != null) group = group.onFocusChanged { told(it.hasFocus) }
  val report = inList.actionsShown
  androidx.compose.runtime.DisposableEffect(actionsFocus, report) {
    report?.invoke(actionsFocus != null)
    onDispose { if (actionsFocus != null) report?.invoke(false) }
  }
  return group
}

/** How much of a title stays beside a chip: its start and the ellipsis. */
private const val TITLE_KEPT = "Mmm…"

/** The width of [RowEnd] with [word] or a settled row's project, measured from their words. */
@Composable
private fun endWidth(
  row: ThreadRow, word: String?, measurer: androidx.compose.ui.text.TextMeasurer,
  projectShown: Boolean = false, projectNameShown: Boolean = false,
): androidx.compose.ui.unit.Dp {
  val density = androidx.compose.ui.platform.LocalDensity.current
  val time = if (row.kind == RowKind.DRAFT) row.chip else row.time
  val projectWidth = if (projectShown && row.projectLabel.isNotEmpty()) {
    PROJECT_MARK.dp + if (projectNameShown) KitSpace.dp.s1 + with(density) { measurer.measure(row.projectLabel, Kit.type.secondary).size.width.toDp() } else 0.dp
  }
  else null
  val parts = listOfNotNull(
    projectWidth,
    word?.let { Kit.size.dot.dp },
    word?.let { with(density) { measurer.measure(it, Kit.type.secondary).size.width.toDp() } },
    time.takeIf { it.isNotEmpty() }?.let { with(density) { measurer.measure(it, Kit.type.secondaryTnum).size.width.toDp() } },
  )
  val gap = if (projectShown) KitSpace.dp.s2 else KitSpace.dp.s1_5
  return parts.fold(0.dp) { sum, it -> sum + it } + gap * (parts.size - 1).coerceAtLeast(0)
}

/** The least of a title that line 1 keeps beside the state word is its first letter and this (ThreadListA.png A1 at 200: "R…"). */
private const val ELLIPSIS = "…"

/** The least of the field for the name that line 1 keeps beside the state word (ThreadName.png N2 at 200: the word is away there). */
private const val FIELD_KEPT = 80

/**
 * Line 1 after the badge: [title] from the left, the [chip] and the [end] (the state word, its dot and the time) at
 * the right, [gap] between them. The end never gives way; where the title would keep less than [wordKept] beside it,
 * [endShort] (the dot and the time) stands in its place and [dropped] says so; [endWidthFull] is the end's width,
 * measured from its words, so only the end that is drawn is composed. The chip stands only where the title keeps
 * [titleKept] beside it.
 */
@Composable
private fun TitleAndChip(
  modifier: Modifier, titleKept: androidx.compose.ui.unit.Dp, gap: androidx.compose.ui.unit.Dp, chip: (@Composable () -> Unit)?,
  end: (@Composable () -> Unit)? = null, endShort: (@Composable () -> Unit)? = null, dropped: androidx.compose.runtime.MutableState<Boolean>? = null,
  wordKept: androidx.compose.ui.unit.Dp = titleKept, endWidthFull: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp.Hairline,
  title: @Composable () -> Unit,
) {
  androidx.compose.ui.layout.SubcomposeLayout(modifier) { constraints ->
    val loose = constraints.copy(minWidth = 0)
    val free = loose.copy(maxWidth = androidx.compose.ui.unit.Constraints.Infinity)
    val space = gap.roundToPx()
    val width = constraints.maxWidth
    val short = endShort != null && width - endWidthFull.roundToPx() - space < wordKept.roundToPx()
    dropped?.value = short
    val endPlaced = when {
      short -> subcompose("short", endShort!!).map { it.measure(free) }
      end != null -> subcompose("end", end).map { it.measure(free) }
      else -> emptyList()
    }
    val endWidth = endPlaced.maxOfOrNull { it.width } ?: 0
    val left = width - if (endWidth > 0) endWidth + space else 0
    val chipMeasured = if (chip == null) emptyList() else subcompose("chip", chip).map { it.measure(free) }
    val chipWidth = chipMeasured.maxOfOrNull { it.width } ?: 0
    val withChip = chipWidth > 0 && left - chipWidth - space >= titleKept.roundToPx()
    val chipPlaced = if (withChip) chipMeasured else emptyList()
    val titleMax = if (withChip) left - chipWidth - space else left
    val titlePlaced = subcompose("title", title).map { it.measure(loose.copy(maxWidth = titleMax.coerceAtLeast(0))) }
    val height = listOfNotNull(titlePlaced.maxOfOrNull { it.height }, chipPlaced.maxOfOrNull { it.height }, endPlaced.maxOfOrNull { it.height }).maxOrNull() ?: 0
    layout(width, height) {
      for (t in titlePlaced) t.place(0, (height - t.height) / 2)
      for (c in chipPlaced) c.place(left - c.width, (height - c.height) / 2)
      for (e in endPlaced) e.place(width - e.width, (height - e.height) / 2)
    }
  }
}

/** The chip of the row's pull request: its number, and the glyph in the colour of its state. */
@Composable
private fun RowChip(row: ThreadRow, look: ThreadRowLook) {
  val tone = row.prTone ?: return
  Chip(row.prNumber.orEmpty(), icon = if (tone == PrTone.Merged) MERGED_ICON else PULL_ICON, iconColor = look.prGlyph)
}

/** The end of line 1: the state word with its dot (a Working one pulses until it is [frozen]) and the time; or for a settled row its project square (and name when wide) before the time. */
@Composable
private fun RowEnd(
  row: ThreadRow, look: ThreadRowLook, word: String?, dot: DotState?, wordShown: Boolean = true, frozen: Boolean = false,
  projectShown: Boolean = false, projectNameShown: Boolean = false,
) {
  Row(horizontalArrangement = Arrangement.spacedBy(if (projectShown) KitSpace.dp.s2 else KitSpace.dp.s1_5), verticalAlignment = Alignment.CenterVertically) {
    if (projectShown && row.projectLabel.isNotEmpty()) {
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically) {
        ProjectMark(row.projectMark, look)
        if (projectNameShown) BasicText(row.projectLabel, style = Kit.type.secondary.copy(color = look.meta), maxLines = 1, softWrap = false)
      }
    }
    if (word != null) {
      if (dot != null) Box(Modifier.livePulse(live = dot == DotState.Working, frozen = frozen).size(Kit.size.dot.dp).clip(CircleShape).background(look.dot, CircleShape).clearAndSetSemantics {})
      if (wordShown) BasicText(word, style = Kit.type.secondary.copy(color = look.word), maxLines = 1, softWrap = false)
    }
    val time = if (row.kind == RowKind.DRAFT) row.chip else row.time
    val timeColor = if (word != null) look.meta else look.time
    if (time.isNotEmpty()) BasicText(time, style = Kit.type.secondaryTnum.copy(color = timeColor), maxLines = 1, softWrap = false)
  }
}

/** The end of line 2: the project's mark and name, the lines changed of an unread row, and the chip of its pull request. */
@Composable
private fun RowProject(row: ThreadRow, look: ThreadRowLook, nameShown: Boolean, markShown: Boolean, linesShown: Boolean, chipShown: Boolean = false) {
  Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
    if (markShown && row.projectLabel.isNotEmpty()) {
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically) {
        ProjectMark(row.projectMark, look)
        if (nameShown) BasicText(row.projectLabel, style = Kit.type.secondary.copy(color = look.meta), maxLines = 1, softWrap = false)
      }
    }
    val lines = row.lines
    // A pull request's chip stands in place of the lines changed (spec 3).
    if (lines != null && row.unread && linesShown && !(chipShown && row.prTone != null)) {
      val (added, removed) = linesText(lines)
      BasicText(
        buildAnnotatedString {
          withStyle(SpanStyle(color = look.added)) { append(added) }
          append(" ")
          withStyle(SpanStyle(color = look.removed)) { append(removed) }
        },
        style = Kit.type.code.copy(lineHeight = Kit.type.secondary.lineHeight), maxLines = 1, softWrap = false,
      )
    }
    if (chipShown) RowChip(row, look)
  }
}

/** A project's mark: the square in the project's colour, or for no project its dashed outline in the meta's ink. */
@Composable
private fun ProjectMark(index: Int?, look: ThreadRowLook) {
  val colors = Kit.colors
  val mode = Kit.mode
  if (index != null) {
    val color = colors.projects[Math.floorMod(index, colors.projects.size)]
    val shown = if (look.ground == colors.selection) markOnSelection(KitMark.Project, color, mode, colors) else color
    Box(Modifier.size(PROJECT_MARK.dp).clip(RoundedCornerShape(PROJECT_MARK_CORNER.dp)).background(shown).clearAndSetSemantics {})
  }
  else {
    Canvas(Modifier.size(PROJECT_MARK.dp).clearAndSetSemantics {}) {
      val stroke = PROJECT_MARK_STROKE.dp.toPx()
      drawRoundRect(
        look.meta, Offset(stroke / 2, stroke / 2), Size(size.width - stroke, size.height - stroke), CornerRadius(PROJECT_MARK_CORNER.dp.toPx()),
        style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(PROJECT_MARK_DASH.dp.toPx(), PROJECT_MARK_DASH.dp.toPx()))),
      )
    }
  }
}

/** The words of line 2: the lead, the code in the code style, the tail; the worktree icon before a branch; the starter as a link. */
@Composable
private fun Line2Words(line: Line2, look: ThreadRowLook, selected: Boolean, inList: Boolean, onStarter: (String) -> Unit, wide: Boolean = true) {
  val secondary = Kit.type.secondary
  val code = Kit.type.code
  Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically) {
    if (line.branchIcon) LineIcon(WORKTREE_ICON, look.line2, size = ROW_GLYPH.toFloat())
    val starter = line.starter
    if (starter == null) {
      // The live work after the words: its parts in the line's ink, the dots between them in the meta ink (#79 L1); a
      // failure's words keep their tone, and the work after them is in the meta ink.
      val work = line.backgroundWords(wide)
      val workInk = if (line.tone == RowTone.Quiet) look.line2 else look.meta
      val words = buildAnnotatedString {
        append(line.lead)
        line.code?.let { withStyle(SpanStyle(fontFamily = code.fontFamily, fontSize = code.fontSize)) { append(it) } }
        append(line.tail)
      }
      val after = buildAnnotatedString {
        work.forEachIndexed { i, part ->
          if (i > 0 || line.words.isNotEmpty()) withStyle(SpanStyle(color = look.meta)) { append(j3.ui.LIVE_DOT) }
          withStyle(SpanStyle(color = workInk)) { append(part) }
        }
      }
      if (work.isEmpty()) BasicText(words, style = secondary.copy(color = look.line2), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      else if (line.words.isEmpty()) BasicText(after, style = secondary.copy(color = look.line2), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      // A failure's words are cut first: the live work after them stays whole (Ruling 18).
      else Row {
        BasicText(words, Modifier.weight(1f, fill = false), style = secondary.copy(color = look.line2), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        BasicText(after, style = secondary.copy(color = look.line2), maxLines = 1, softWrap = false)
      }
    }
    else {
      BasicText(line.lead.trimEnd(), style = secondary.copy(color = look.line2), maxLines = 1, softWrap = false)
      val id = starter.threadId
      if (id == null) BasicText(starter.title, style = secondary.copy(color = look.line2), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      else BasicText(
        AnnotatedString(starter.title),
        // In a list the row's Open button reaches the starter by key: the link is no Tab stop there.
        Modifier.testTag(STARTER_LINK).focusProperties { canFocus = !inList }.clickable(role = Role.Button) { onStarter(id) },
        style = secondary.copy(color = look.link, textDecoration = TextDecoration.Underline), maxLines = 1, softWrap = false,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

/**
 * Line 2 of a selected row that waits for an answer (plan #47 Call 14). When the row [offered] buttons and the words of
 * the request fit whole in [ANSWER_LINES] lines at line 2's width and the font ([answerFits], measured here), they are
 * drawn whole, then `Approve once` (primary, its tooltip names the request) and `Deny`, off while [pressed]. Else
 * line 2 is cut as on any row and `Open the thread to answer` stands under it. At the right stand the row's [buttons]
 * while they show, else the project. While files are over the row, [dropWords] stand there, and the words are cut beside
 * them: the row keeps its height, so the pointer stays on it.
 */
@Composable
private fun AnswerLines(
  row: ThreadRow, second: Line2, look: ThreadRowLook, slots: RowSlots, inset: androidx.compose.ui.unit.Dp, room: Float, offered: Boolean, pressed: Boolean,
  onAnswer: (String) -> Unit, inList: Boolean, onStarter: (String) -> Unit, buttons: (@Composable RowScope.() -> Unit)?,
  buttonsFocus: androidx.compose.ui.focus.FocusRequester?, actionCount: Int, dropWords: String?,
) {
  val measurer = androidx.compose.ui.text.rememberTextMeasurer()
  val code = Kit.type.code
  val style = Kit.type.secondary.copy(color = look.line2)
  val words = buildAnnotatedString {
    append(second.lead)
    second.code?.let { withStyle(SpanStyle(fontFamily = code.fontFamily, fontSize = code.fontSize)) { append(it) } }
    append(second.tail)
  }
  val inkAsked = Kit.colors.inkOnSelectionMuted
  androidx.compose.ui.layout.SubcomposeLayout(Modifier.fillMaxWidth().padding(start = inset).testTag(THREAD_ROW_LINE2)) { constraints ->
    val any = androidx.compose.ui.unit.Constraints()
    // Reserve the wider end so that the request wraps the same way with and without the buttons.
    val project = subcompose("project") {
      RowProject(row, look, nameShown = room >= NAME_GOES, markShown = room >= MARK_GOES, linesShown = room >= CHIP_GOES, chipShown = room >= CHIP_GOES)
    }.single().measure(any)
    val end = if (buttons == null) project else subcompose("actions") {
      Row(
        (if (buttonsFocus != null) Modifier.focusRequester(buttonsFocus) else Modifier).focusGroup(), horizontalArrangement = Arrangement.spacedBy(ROW_ACTION_GAP.dp), verticalAlignment = Alignment.CenterVertically,
      ) { buttons() }
    }.single().measure(any)
    val actionsWidth = actionCount * IconButtonSize.Row.px.dp.roundToPx() + (actionCount - 1).coerceAtLeast(0) * ROW_ACTION_GAP.dp.roundToPx()
    val endWidth = maxOf(project.width, actionsWidth)
    val gap = KitSpace.dp.s2.roundToPx()
    val width = (constraints.maxWidth - endWidth - if (endWidth > 0) gap else 0).coerceAtLeast(0)
    val whole = measurer.measure(
      words, style, overflow = TextOverflow.Clip, softWrap = true, maxLines = ANSWER_LINES, constraints = androidx.compose.ui.unit.Constraints(maxWidth = width),
    )
    val fits = offered && answerFits(whole.lineCount, whole.hasVisualOverflow)
    val tag = if (dropWords == null) null else subcompose("drop") { KitDropTag(dropWords) }.single().measure(any)
    val beside = if (tag == null) width else minOf(width, (constraints.maxWidth - tag.width - gap).coerceAtLeast(0))
    val slot = slots.line2.dp.roundToPx()
    val text = subcompose("words") {
      if (fits) BasicText(words, style = style, maxLines = whole.lineCount, overflow = TextOverflow.Ellipsis)
      else Box(Modifier.heightIn(min = slots.line2.dp), contentAlignment = Alignment.CenterStart) { Line2Words(second, look, row.selected, inList, onStarter) }
    }.map { it.measure(androidx.compose.ui.unit.Constraints(maxWidth = beside)) }
    val below = subcompose("below") {
      val ask = row.answer
      if (fits && ask?.allowId != null) {
        // Side by side, or Deny under Approve once where the two do not fit: neither label is ever cut.
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(
          Modifier.padding(vertical = KitSpace.dp.s1_5), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5),
        ) {
          KitTooltip(j3.ui.approveOnceTip(second)) { KitButton("Approve once", { onAnswer(ask.allowId) }, kind = ButtonKind.Primary, enabled = !pressed) }
          val deny = ask.denyId
          KitButton("Deny", { if (deny != null) onAnswer(deny) }, enabled = !pressed && deny != null)
        }
      }
      else Box(Modifier.heightIn(min = slots.line2.dp), contentAlignment = Alignment.CenterStart) {
        BasicText("Open the thread to answer", style = Kit.type.secondary.copy(color = inkAsked), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      }
    }.map { it.measure(androidx.compose.ui.unit.Constraints(maxWidth = constraints.maxWidth)) }
    val line = maxOf(text.maxOfOrNull { it.height } ?: 0, if (fits) whole.size.height else 0, slot)
    layout(constraints.maxWidth, line + below.sumOf { it.height }) {
      for (placeable in text) placeable.place(0, 0)
      (tag ?: end).let { it.place(constraints.maxWidth - it.width, ((slot - it.height) / 2).coerceAtLeast(0)) }
      var y = line
      for (placeable in below) { placeable.place(0, y); y += placeable.height }
    }
  }
}

/** The dot of a subagent in [status]. */
private fun childDot(status: ThreadStatus): DotState = when (status) {
  ThreadStatus.WORKING -> DotState.Working
  ThreadStatus.APPROVAL, ThreadStatus.QUESTION, ThreadStatus.CONTINUE -> DotState.Waiting
  ThreadStatus.FAILED, ThreadStatus.LIMITED -> DotState.Failed
  ThreadStatus.DONE_UNREAD, ThreadStatus.IDLE, ThreadStatus.SETTLED -> DotState.Idle
}

/** The tone of a subagent's word in [status]. */
internal fun childTone(status: ThreadStatus): RowTone = when (childDot(status)) {
  DotState.Working -> RowTone.Success
  DotState.Waiting -> RowTone.Warning
  DotState.Failed -> RowTone.Danger
  DotState.Idle -> RowTone.Quiet
}

/**
 * A subagent under its thread's row (frame 3 `.kid`): `row1`, its words [CHILD_INSET] in, a [StatusDot], the task in
 * `secondary` `inkMuted`, the word in its state's tone and the time in `inkMuted`. A press opens its line ([onOpen]).
 * It says its task, word and time. The dot of a working subagent pulses with its thread's.
 */
@Composable
fun KitThreadChild(child: SubagentRow, onOpen: () -> Unit, modifier: Modifier = Modifier, inList: RowShown? = null, state: RowShownState = rememberRowShown()) {
  val colors = Kit.colors
  val own = state.shown()
  val shown = inList?.copy(over = own.over) ?: own
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val look = threadRowLook(colors, Kit.mode, selected = false, over = shown.over, quietTitle = true, unread = false, word = childTone(child.status), dot = childDot(child.status),
    line2 = RowTone.Quiet, pr = null)
  val said = listOf(child.task, child.word, child.time).filter { it.isNotEmpty() }.joinToString(", ")
  var frame = modifier.fillMaxWidth().height(Kit.size.row1.dp).clip(shape).background(look.ground, shape)
  if (shown.over && colors.hoverOutline != null) frame = frame.border(HOVER_OUTLINE.dp, colors.hoverOutline, shape)
  frame = frame.kitFocusRing(shown.ring, shape, FOCUS_OFFSET_ROW)
    .let { if (inList != null) it.kitListRowBehaviour(state, said, null, onOpen) else it.kitRowBehaviour(state, said, null, onOpen) }
    .padding(start = CHILD_INSET.dp, end = KitSpace.dp.s2)
  Row(frame, horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
    StatusDot(childDot(child.status), pulse = true, frozen = shown.over || shown.ring || shown.inside)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val text = Kit.type.secondary
    val time = Kit.type.secondaryTnum.copy(color = look.meta)
    val kept = with(density) { measurer.measure(TITLE_KEPT, text).size.width.toDp() }
    val wordWidth = with(density) { measurer.measure(child.word, text).size.width.toDp() }
    val timeWidth = if (child.time.isEmpty()) 0.dp else with(density) { measurer.measure(child.time, time).size.width.toDp() } + KitSpace.dp.s1
    val clock: @Composable () -> Unit = {
      if (child.time.isNotEmpty()) BasicText(child.time, style = time, maxLines = 1, softWrap = false)
    }
    TitleAndChip(Modifier.weight(1f), kept, KitSpace.dp.s2, chip = null, endShort = clock, endWidthFull = wordWidth + timeWidth, end = {
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically) {
        BasicText(child.word, style = text.copy(color = look.word), maxLines = 1, softWrap = false)
        clock()
      }
    }) {
      BasicText(child.task, style = text.copy(color = look.meta), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
  }
}

/** The names of the grounds a thread row stands on, for [kitInks]: plain, under the pointer, selected. */
internal enum class RowGround { Plain, Hover, Selected }

/**
 * Every pair a thread row draws, from [threadRowLook] itself, on each of its grounds in [mode] (High Contrast's hover
 * has no ground: the island). Words at 4.5 to 1, the dot and the glyph of a pull request at 3.
 */
internal fun threadRowInks(mode: KitMode, c: KitColors, add: (String, Color, Color, Double) -> Unit) {
  for (ground in RowGround.entries) {
    val selected = ground == RowGround.Selected
    val over = ground == RowGround.Hover
    fun at(quietTitle: Boolean = false, unread: Boolean = false, word: RowTone? = null, dot: DotState? = null, line2: RowTone = RowTone.Quiet) =
      threadRowLook(c, mode, selected, over, quietTitle, unread, word, dot, line2, null)
    val base = at()
    val under = if (base.ground == Color.Transparent) c.surfaceIsland else base.ground
    val g = ground.name.lowercase()
    add("row $g title strong", base.title, under, j3.ui.TEXT_CONTRAST)
    add("row $g title read", at(quietTitle = true).title, under, j3.ui.TEXT_CONTRAST)
    for (tone in listOf(RowTone.Success, RowTone.Warning, RowTone.Danger)) add("row $g word $tone", at(word = tone).word, under, j3.ui.TEXT_CONTRAST)
    for (dot in DotState.entries) add("row $g dot $dot", at(dot = dot).dot, under, j3.ui.QUIET_CONTRAST)
    add("row $g time", base.time, under, j3.ui.TEXT_CONTRAST)
    add("row $g time unread", at(unread = true).time, under, j3.ui.TEXT_CONTRAST)
    for (tone in RowTone.entries) add("row $g line2 $tone", at(line2 = tone).line2, under, j3.ui.TEXT_CONTRAST)
    add("row $g meta", base.meta, under, j3.ui.TEXT_CONTRAST)
    add("row $g link", base.link, under, j3.ui.TEXT_CONTRAST)
    add("row $g added", base.added, under, j3.ui.TEXT_CONTRAST)
    add("row $g removed", base.removed, under, j3.ui.TEXT_CONTRAST)
  }
  for (pr in PrTone.entries) add("row pr $pr on chip", threadRowLook(c, mode, false, false, true, false, null, null, RowTone.Quiet, pr).prGlyph!!, c.surfaceControl, j3.ui.QUIET_CONTRAST)
}
