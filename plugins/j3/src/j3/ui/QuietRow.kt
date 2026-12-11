package j3.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/** The sizes of [QuietRow] (board `Panels`), in dp and sp. */
object QuietRowLook {
  const val HEIGHT = 28
  const val CORNER = 6
  const val PAD = 8
  const val GAP = 8
  const val ICON = 16
  const val NAME = 13
  const val SMALL = 12
}

/** The tone of the fact of a [QuietRow]: quiet, something that runs, a wait for the user, a failure. */
enum class RowFact { QUIET, LIVE, ASK, FAILED }

/**
 * What a screen reader hears: the name, the tail and the fact, with ", " between those that are not empty. After them it
 * hears `expanded` or `collapsed`. With [expanded] null the row says neither.
 */
fun quietRowSaid(name: String, tail: String, fact: String, expanded: Boolean? = null): String =
  listOf(name, tail, fact, when (expanded) { true -> "expanded"; false -> "collapsed"; null -> "" }).filter { it.isNotEmpty() }.joinToString(", ")

/**
 * One row of the Artifacts window and of Details (board `Panels`), one line of [QuietRowLook.HEIGHT]. It holds a 16 px
 * line [icon] in the quiet colour, the [name] and a dim [tail] after it. One [fact] stands at the right edge. The widths come
 * from [quietRowWidths]: the tail gives way first, then the name. The fact, [actions] and [trailing] give way only
 * to the icon. [strong] false draws the name dim. [live] gives the row the ground of a row that runs. [tip] is the tooltip.
 * [lead] is a mark that is drawn in the box of the icon, in place of the icon. [expanded] is for a row that opens in place:
 * a screen reader says `expanded` or `collapsed` after the fact.
 */
@Composable
fun QuietRow(
  icon: List<String>?, name: String, modifier: Modifier = Modifier, tail: String = "", fact: String = "", factTone: RowFact = RowFact.QUIET,
  strong: Boolean = true, live: Boolean = false, tip: String? = null,
  /** Drawn in place of the fact while the pointer or the keyboard focus is on the row. */ actions: (@Composable RowScope.() -> Unit)? = null,
  trailing: (@Composable RowScope.() -> Unit)? = null, lead: (@Composable () -> Unit)? = null, expanded: Boolean? = null, onMenu: (() -> Unit)? = null,
  onClick: (() -> Unit)? = null,
) {
  QuietRow(icon, AnnotatedString(name), modifier, AnnotatedString(tail), fact, factTone, strong, live, tip, actions, trailing, lead, expanded, onMenu, onClick)
}

/** [QuietRow] whose [name] and [tail] can hold styled spans, for example a span in a monospace font. */
@Composable
fun QuietRow(
  icon: List<String>?, name: AnnotatedString, modifier: Modifier = Modifier, tail: AnnotatedString = AnnotatedString(""), fact: String = "",
  factTone: RowFact = RowFact.QUIET, strong: Boolean = true, live: Boolean = false, tip: String? = null,
  actions: (@Composable RowScope.() -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null, lead: (@Composable () -> Unit)? = null,
  expanded: Boolean? = null, onMenu: (() -> Unit)? = null, onClick: (() -> Unit)? = null,
) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  var focused by remember { mutableStateOf(false) }
  var inside by remember { mutableStateOf(false) }
  // A press of the mouse also gives the row the focus: no ring then, until a key is used.
  var byPointer by remember { mutableStateOf(false) }
  val shown = LocalShown.current
  val over = shown?.hovered ?: hovered
  val ring = shown?.focused ?: (focused && !byPointer)
  val quiet = shadeColor(J3Palette.quiet)
  val shape = RoundedCornerShape(QuietRowLook.CORNER.dp)
  val ground = when {
    over || ring -> shadeColor(J3Palette.hover)
    live -> shadeColor(J3Palette.liveGround)
    else -> Color.Transparent
  }
  val said = quietRowSaid(name.text, tail.text, fact, expanded)
  val menu by androidx.compose.runtime.rememberUpdatedState(onMenu)
  var row = modifier.fillMaxWidth().height(QuietRowLook.HEIGHT.dp).clip(shape).background(ground, shape)
  if (ring) row = row.border(1.dp, shadeColor(J3Palette.focus), shape)
  row = row
    .onFocusChanged {
      focused = it.isFocused
      inside = it.hasFocus
      if (!it.hasFocus) byPointer = false
    }
    .pointerInput(Unit) {
      awaitPointerEventScope {
        while (true) {
          val event = awaitPointerEvent(PointerEventPass.Initial)
          if (event.type != PointerEventType.Press) continue
          byPointer = true
          // The right button opens the row's menu.
          if (event.buttons.isSecondaryPressed) menu?.invoke()
        }
      }
    }
    .hoverable(source)
  if (onClick != null) {
    row = row
      .onPreviewKeyEvent { event ->
        byPointer = false
        // Only the row's own focus: a button inside the row that has the focus gets its keys.
        if (!focused) return@onPreviewKeyEvent false
        val press = event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.Spacebar
        if (press && event.type == KeyEventType.KeyUp) onClick()
        press
      }
      .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
  }
  row = row.semantics(mergeDescendants = true) { contentDescription = said }.padding(horizontal = QuietRowLook.PAD.dp)
  val content = @Composable {
    QuietLine(row, icon, lead, quiet) {
      Text(name, color = if (strong) shadeColor(J3Palette.text) else shadeColor(J3Palette.dim), fontSize = QuietRowLook.NAME.sp, maxLines = 1, softWrap = false,
           overflow = TextOverflow.Ellipsis)
      Text(tail, color = quiet, fontSize = QuietRowLook.SMALL.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      Row(Modifier.clipToBounds(), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (actions != null && (over || inside || shown?.focused == true)) actions()
        else if (fact.isNotEmpty()) {
          Text(fact, color = factColor(factTone), fontSize = QuietRowLook.SMALL.sp, maxLines = 1, softWrap = false,
               style = JewelTheme.defaultTextStyle.copy(fontFeatureSettings = "tnum"))
        }
        trailing?.invoke(this)
      }
    }
  }
  if (tip != null) Tooltip(tooltip = { Text(tip) }) { content() } else content()
}

@Composable
private fun factColor(tone: RowFact): Color = when (tone) {
  RowFact.QUIET -> shadeColor(J3Palette.quiet)
  RowFact.LIVE -> shadeColor(J3Palette.live)
  RowFact.ASK -> shadeColor(J3Palette.stateAmber)
  RowFact.FAILED -> shadeColor(J3Palette.stateRed)
}

/** The widths a quiet row gives its parts, in pixels. [row] is the width of the whole row. */
data class QuietWidths(val row: Int, val name: Int, val tail: Int, val end: Int)

/**
 * The widths of the parts of a [QuietRow], as board `Panels` shares them. [room] is the width inside the paddings, or
 * null when it is unbounded. A part that is absent wants 0. A gap stands only between two parts that are drawn. The
 * end keeps its width, but it never takes the room of the icon. The name then has its width, up to all the room that
 * is left. The tail has what the name leaves, and it is not drawn when that is less than [tailMin].
 */
fun quietRowWidths(room: Int?, icon: Int, gap: Int, name: Int, tail: Int, end: Int, tailMin: Int): QuietWidths {
  if (room == null) {
    val parts = listOf(icon, name, tail, end).filter { it > 0 }
    return QuietWidths(parts.sum() + gap * maxOf(parts.size - 1, 0), name, tail, end)
  }
  val iconRoom = if (icon > 0) icon + gap else 0
  val endWidth = end.coerceAtMost(room - iconRoom).coerceAtLeast(0)
  val left = (room - iconRoom - if (endWidth > 0) endWidth + gap else 0).coerceAtLeast(0)
  val nameWidth = name.coerceAtMost(left)
  val tailRoom = (left - if (nameWidth > 0) nameWidth + gap else 0).coerceAtLeast(0)
  val tailWidth = tail.coerceAtMost(tailRoom).takeIf { it >= tailMin || it == tail } ?: 0
  return QuietWidths(maxOf(room, 0), nameWidth, tailWidth, endWidth)
}

/**
 * The line of a [QuietRow]: the icon, the name, the tail and the end, in this order. The widths are those of
 * [quietRowWidths]. The mark [lead] stands in place of the icon.
 */
@Composable
private fun QuietLine(modifier: Modifier, icon: List<String>?, lead: (@Composable () -> Unit)?, ink: Color, parts: @Composable () -> Unit) {
  val policy = remember {
    object : MeasurePolicy {
      fun widths(room: Int?, measurables: List<IntrinsicMeasurable>, height: Int, gap: Int, tailMin: Int): QuietWidths {
        val (mark, name, tail, end) = measurables
        return quietRowWidths(room, mark.maxIntrinsicWidth(height), gap, name.maxIntrinsicWidth(height), tail.maxIntrinsicWidth(height), end.maxIntrinsicWidth(height), tailMin)
      }

      override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else QuietRowLook.HEIGHT.dp.roundToPx()
        val gap = QuietRowLook.GAP.dp.roundToPx()
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth else null
        val shared = widths(room, measurables, height, gap, 16.dp.roundToPx())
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
        widths(null, measurables, height, QuietRowLook.GAP.dp.roundToPx(), 16.dp.roundToPx()).row

      override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int {
        val (mark, _, _, end) = measurables
        return quietRowWidths(null, mark.maxIntrinsicWidth(height), QuietRowLook.GAP.dp.roundToPx(), 0, 0, end.maxIntrinsicWidth(height), 0).row
      }

      override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int = QuietRowLook.HEIGHT.dp.roundToPx()

      override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int = QuietRowLook.HEIGHT.dp.roundToPx()
    }
  }
  Layout(content = {
    // The row says its own words: a mark with letters is not said a second time.
    if (lead != null) Box(Modifier.size(QuietRowLook.ICON.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) { lead() }
    else if (icon != null) j3.ui.chat.LineIcon(icon, ink, size = QuietRowLook.ICON.toFloat())
    else androidx.compose.foundation.layout.Spacer(Modifier)
    parts()
  }, modifier = modifier, measurePolicy = policy)
}
