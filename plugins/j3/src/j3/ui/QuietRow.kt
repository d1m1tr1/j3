package j3.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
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

/** What a screen reader hears: the name, the tail and the fact, with ", " between those that are not empty. */
fun quietRowSaid(name: String, tail: String, fact: String): String = listOf(name, tail, fact).filter { it.isNotEmpty() }.joinToString(", ")

/**
 * One row of the Artifacts window and of Details (board `Panels`): one line of [QuietRowLook.HEIGHT], a 16 px line
 * [icon] in the quiet colour, the [name], a dim [tail] after it, and one [fact] at the right edge. The name gives way
 * first, then the tail. The fact, [actions] and [trailing] never give way. [strong] false draws the name dim. [live]
 * gives the row the ground of a row that runs. [tip] is the tooltip.
 */
@Composable
fun QuietRow(
  icon: List<String>?, name: String, modifier: Modifier = Modifier, tail: String = "", fact: String = "", factTone: RowFact = RowFact.QUIET,
  strong: Boolean = true, live: Boolean = false, tip: String? = null,
  /** Drawn in place of the fact while the pointer or the keyboard focus is on the row. */ actions: (@Composable RowScope.() -> Unit)? = null,
  trailing: (@Composable RowScope.() -> Unit)? = null, onMenu: (() -> Unit)? = null, onClick: (() -> Unit)? = null,
) {
  QuietRow(icon, AnnotatedString(name), modifier, AnnotatedString(tail), fact, factTone, strong, live, tip, actions, trailing, onMenu, onClick)
}

/** [QuietRow] whose [name] and [tail] can hold styled spans, for example a span in a monospace font. */
@Composable
fun QuietRow(
  icon: List<String>?, name: AnnotatedString, modifier: Modifier = Modifier, tail: AnnotatedString = AnnotatedString(""), fact: String = "",
  factTone: RowFact = RowFact.QUIET, strong: Boolean = true, live: Boolean = false, tip: String? = null,
  actions: (@Composable RowScope.() -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null, onMenu: (() -> Unit)? = null,
  onClick: (() -> Unit)? = null,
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
    live -> shadeColor(J3Palette.rowGround)
    else -> Color.Transparent
  }
  val said = quietRowSaid(name.text, tail.text, fact)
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
        val press = event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.Spacebar
        if (press && event.type == KeyEventType.KeyUp) onClick()
        press
      }
      .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
  }
  row = row.semantics(mergeDescendants = true) { contentDescription = said }.padding(horizontal = QuietRowLook.PAD.dp)
  val content = @Composable {
    QuietLine(row, icon, quiet) {
      Text(name, color = if (strong) shadeColor(J3Palette.text) else shadeColor(J3Palette.dim), fontSize = QuietRowLook.NAME.sp, maxLines = 1, softWrap = false,
           overflow = TextOverflow.Ellipsis)
      Text(tail, color = quiet, fontSize = QuietRowLook.SMALL.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (actions != null && (over || inside)) actions()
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

/**
 * The line of a [QuietRow]: the icon, the name, the tail and the end, in this order. The end gets its whole width.
 * The name gives way first, down to half of the room that is left; then the tail gives way.
 */
@Composable
private fun QuietLine(modifier: Modifier, icon: List<String>?, ink: Color, parts: @Composable () -> Unit) {
  Layout(content = {
    if (icon != null) j3.ui.chat.LineIcon(icon, ink, size = QuietRowLook.ICON.toFloat()) else androidx.compose.foundation.layout.Spacer(Modifier)
    parts()
  }, modifier = modifier) { measurables, constraints ->
    val gap = QuietRowLook.GAP.dp.roundToPx()
    val (mark, name, tail, end) = measurables
    val width = constraints.maxWidth
    val height = constraints.maxHeight.takeIf { it != Constraints.Infinity } ?: QuietRowLook.HEIGHT.dp.roundToPx()
    val loose = Constraints(maxHeight = height)
    val markPlaced = mark.measure(loose)
    val endPlaced = end.measure(loose)
    val markRoom = if (markPlaced.width > 0) markPlaced.width + gap else 0
    val endRoom = if (endPlaced.width > 0) endPlaced.width + gap else 0
    val room = (width - markRoom - endRoom).coerceAtLeast(0)
    val nameWants = name.maxIntrinsicWidth(height)
    val tailWants = tail.maxIntrinsicWidth(height)
    val tailGap = if (tailWants > 0) gap else 0
    val nameWidth = when {
      nameWants + tailGap + tailWants <= room -> nameWants
      else -> maxOf(room - tailGap - tailWants, minOf(nameWants, room / 2)).coerceAtLeast(0)
    }
    val tailWidth = (room - nameWidth - tailGap).coerceIn(0, tailWants)
    val namePlaced = name.measure(Constraints(maxWidth = nameWidth, maxHeight = height))
    val tailPlaced = tail.measure(Constraints(maxWidth = tailWidth, maxHeight = height))
    layout(width, height) {
      fun middle(h: Int) = (height - h) / 2
      var x = 0
      markPlaced.place(x, middle(markPlaced.height))
      x += markRoom
      namePlaced.place(x, middle(namePlaced.height))
      x += namePlaced.width + tailGap
      if (tailWidth > 0) tailPlaced.place(x, middle(tailPlaced.height))
      endPlaced.place(width - endPlaced.width, middle(endPlaced.height))
    }
  }
}
