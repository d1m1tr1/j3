package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import j3.ui.QuietWidths
import j3.ui.RowFact
import j3.ui.quietRowSaid
import j3.ui.quietRowWidths

/** The least width the tail of a row is drawn at; under it the tail is not drawn. */
const val ROW_TAIL_MIN = 16

/** The gap between the actions of a row. */
const val ROW_ACTION_GAP = KitSpace.s0_5

/** The colours of one [KitRow] in one state: its ground, the name, the tail and the fact. */
data class RowLook(val ground: Color, val name: Color, val tail: Color, val fact: Color)

/**
 * The colours of a row: hover `surfaceControl` (High Contrast: no ground, an outline), selected `selection` with
 * `inkOnSelectionMuted` meta and a state word in `ink` (the user's ruling), else no ground. A name that is not
 * [strong] is `inkMuted`. A selected row of a list that is not [active] has the inactive selection.
 */
fun rowLook(colors: KitColors, selected: Boolean, over: Boolean, strong: Boolean, tone: RowFact, active: Boolean = true): RowLook {
  val ground = when {
    selected && !active -> colors.selectionInactive
    selected -> colors.selection
    over && colors.hoverOutline == null -> colors.surfaceControl
    else -> Color.Transparent
  }
  val name = when {
    strong -> colors.ink
    selected -> colors.inkOnSelectionMuted
    else -> colors.inkMuted
  }
  val tail = if (selected) colors.inkOnSelectionMuted else colors.inkMuted
  val fact = when {
    selected && tone == RowFact.QUIET -> colors.inkOnSelectionMuted
    selected -> stateWordOnSelection(colors)
    tone == RowFact.LIVE -> colors.success
    tone == RowFact.ASK -> colors.warning
    tone == RowFact.FAILED -> colors.danger
    else -> colors.inkMuted
  }
  return RowLook(ground, name, tail, fact)
}

/**
 * One line of `Kit.size.row1`: a 16 [lead] slot, the [name] in `body`, the [tail] in `secondary` `inkMuted`, a [fact]
 * in `secondary` with tabular figures in its tone; [actions] stand in the fact's place while the pointer is over the
 * row or focus is inside it. Padding and gap `s2`, corner `radius-control`. The widths are those of
 * [quietRowWidths]. The row keeps the quiet row's tested keys ([kitRowBehaviour]) and its 2 px ring ([kitFocusRing]).
 * [state] is what the row shows; a list that draws its rows itself keeps it. In a [KitList], [inList] is what the list
 * shows of the row, and the row is no Tab stop of its own.
 */
@Composable
fun KitRow(
  name: AnnotatedString, modifier: Modifier = Modifier, lead: (@Composable () -> Unit)? = null, tail: AnnotatedString = AnnotatedString(""),
  fact: String = "", factTone: RowFact = RowFact.QUIET, selected: Boolean = false, strong: Boolean = true, expanded: Boolean? = null,
  actions: (@Composable RowScope.() -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null,
  customActions: List<CustomAccessibilityAction> = emptyList(), onMenu: (() -> Unit)? = null, onClick: (() -> Unit)? = null,
  state: RowShownState = rememberRowShown(), inList: RowShown? = null, keepName: Boolean = false,
  /** Said after the fact and drawn by no word: what a mark in the [lead] stands for. */
  leadSaid: String = "",
  /** The key of the row among texts that can be selected: [rowSelected] with it says whether a word of the row is. */
  textKey: String? = null,
) {
  val colors = Kit.colors
  val type = Kit.type
  val size = Kit.size
  // In a list, the list has the focus: the ring and focus inside are the list's, the pointer the row's own.
  val own = state.shown()
  val shown = inList?.copy(over = own.over) ?: own
  // A list without the focus keeps its selection, in the inactive selection where the theme has one (High Contrast).
  val look = rowLook(colors, selected, shown.over, strong, factTone, active = inList == null || inList.listFocused)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  var row = modifier.fillMaxWidth().height(size.row1.dp).clip(shape).background(look.ground, shape)
  if (shown.over && !selected && colors.hoverOutline != null) row = row.border(1.dp, colors.hoverOutline, shape)
  row = row
    .kitFocusRing(shown.ring, shape, FOCUS_OFFSET_ROW)
    .let {
      val said = quietRowSaid(name.text, tail.text, listOf(fact, leadSaid).filter { it.isNotEmpty() }.joinToString(", "), expanded)
      if (inList != null) it.kitListRowBehaviour(state, said, onMenu, onClick, customActions, selected = selected)
      else it.kitRowBehaviour(state, said, onMenu, onClick, customActions, selected = selected)
    }
    .padding(horizontal = KitSpace.dp.s2)
  KitRowLine(row, lead, keepName && trailing == null && (actions == null || !(shown.over || shown.inside))) {
    fun own(text: AnnotatedString) = if (textKey == null) text else rowText(textKey, text)
    BasicText(own(name), style = type.body.copy(color = look.name), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    BasicText(own(tail), style = type.secondary.copy(color = look.tail), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    // In a list, Tab from the list goes to the actions of the row the focus is on ([RowShown.actionsFocus]).
    val actionsFocus = inList?.actionsFocus
    val reachable = actionsFocus != null && actions != null && (shown.over || shown.inside)
    val told = inList?.actionsFocused
    var end = if (reachable) Modifier.focusRequester(actionsFocus!!).focusGroup() else Modifier
    if (told != null) end = end.onFocusChanged { told(it.hasFocus) }
    val report = inList?.actionsShown
    androidx.compose.runtime.DisposableEffect(reachable, report) {
      report?.invoke(reachable)
      onDispose { if (reachable) report?.invoke(false) }
    }
    Row(end.clipToBounds(), horizontalArrangement = Arrangement.spacedBy(ROW_ACTION_GAP.dp), verticalAlignment = Alignment.CenterVertically) {
      if (actions != null && (shown.over || shown.inside)) actions()
      else if (fact.isNotEmpty()) BasicText(own(AnnotatedString(fact)), style = type.secondaryTnum.copy(color = look.fact), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      trailing?.invoke(this)
    }
  }
}

/** The line of a [KitRow]: the lead, the name, the tail and the end, at the widths of [quietRowWidths]. */
@Composable
private fun KitRowLine(modifier: Modifier, lead: (@Composable () -> Unit)?, keepName: Boolean, parts: @Composable () -> Unit) {
  val size = Kit.size
  val policy = remember(size, keepName) { kitRowPolicy(size.row1, keepName) }
  Layout(content = {
    // The row says its own words: a mark in the lead is not said a second time.
    // The slot is 16 wide at least; a tree puts its fold chevron in it too.
    if (lead != null) Box(Modifier.widthIn(min = size.icon.dp).height(size.icon.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) { lead() }
    else Spacer(Modifier)
    parts()
  }, modifier = modifier, measurePolicy = policy)
}

private fun kitRowPolicy(rowHeight: Int, keepName: Boolean): MeasurePolicy = object : MeasurePolicy {
  fun widths(room: Int?, measurables: List<IntrinsicMeasurable>, height: Int, gap: Int, tailMin: Int): QuietWidths {
    val (mark, name, tail, end) = measurables
    val icon = mark.maxIntrinsicWidth(height)
    val title = name.maxIntrinsicWidth(height)
    val fact = end.maxIntrinsicWidth(height)
    // Reserve up to half the text area for the name. Buttons always keep their full width.
    val available = if (room != null && keepName) (room - icon - gap * 2).coerceAtLeast(0) else null
    val limit = available?.let { it - minOf(title, it / 2) } ?: fact
    return quietRowWidths(room, icon, gap, title, tail.maxIntrinsicWidth(height), minOf(fact, limit), tailMin)
  }

  override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
    val height = if (constraints.hasBoundedHeight) constraints.maxHeight else rowHeight.dp.roundToPx()
    val gap = KitSpace.dp.s2.roundToPx()
    val room = if (constraints.hasBoundedWidth) constraints.maxWidth else null
    val shared = widths(room, measurables, height, gap, ROW_TAIL_MIN.dp.roundToPx())
    val (mark, name, tail, end) = measurables
    fun fixed(width: Int) = Constraints(maxWidth = width, maxHeight = height)
    val markPlaced = mark.measure(Constraints(maxHeight = height))
    val namePlaced = name.measure(fixed(shared.name))
    val tailPlaced = tail.measure(fixed(shared.tail))
    val endPlaced = end.measure(fixed(shared.end))
    val width = shared.row.coerceIn(constraints.minWidth, constraints.maxWidth)
    return layout(width, height) {
      fun middle(h: Int) = (height - h) / 2
      var x = 0
      markPlaced.place(x, middle(markPlaced.height))
      if (markPlaced.width > 0) x += markPlaced.width + gap
      if (shared.name > 0) {
        namePlaced.place(x, middle(namePlaced.height))
        x += shared.name + gap
      }
      if (shared.tail > 0) tailPlaced.place(x, middle(tailPlaced.height))
      if (shared.end > 0) endPlaced.place(width - shared.end, middle(endPlaced.height))
    }
  }

  override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
    widths(null, measurables, height, KitSpace.dp.s2.roundToPx(), ROW_TAIL_MIN.dp.roundToPx()).row

  override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int {
    val (mark, _, _, end) = measurables
    return quietRowWidths(null, mark.maxIntrinsicWidth(height), KitSpace.dp.s2.roundToPx(), 0, 0, end.maxIntrinsicWidth(height), 0).row
  }

  override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int = rowHeight.dp.roundToPx()

  override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int = rowHeight.dp.roundToPx()
}
