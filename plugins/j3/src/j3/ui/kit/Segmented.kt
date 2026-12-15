package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selectableGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import j3.ui.TabKey
import j3.ui.tabMove

/** The most options a segmented control holds; more go in a dropdown (the user's README). */
const val SEGMENTED_MAX = 4

/** A segmented option's look: its ground, the 1 px inset of the chosen one (null: none), its words. */
data class SegmentLook(val ground: Color, val inset: Color?, val ink: Color)

/** The look of one option: chosen, `selection` with a 1 px `accent` inset; under the pointer `surfaceControl`; disabled words `inkSubtle`. */
fun segmentLook(chosen: Boolean, hovered: Boolean, enabled: Boolean, colors: KitColors): SegmentLook = when {
  chosen -> SegmentLook(colors.selection, colors.accent, if (enabled) colors.ink else colors.inkSubtle)
  !enabled -> SegmentLook(Color.Transparent, null, colors.inkSubtle)
  hovered && colors.hoverOutline == null -> SegmentLook(colors.surfaceControl, null, colors.ink)
  else -> SegmentLook(Color.Transparent, null, colors.ink)
}

/** The option a key moves to, as tabs move: Left and Right, Home and End; null for another key. */
fun segmentedMove(chosen: Int, enabled: List<Boolean>, key: Key): Int? {
  val move = when (key) {
    Key.DirectionLeft -> TabKey.PREVIOUS
    Key.DirectionRight -> TabKey.NEXT
    Key.MoveHome -> TabKey.FIRST
    Key.MoveEnd -> TabKey.LAST
    else -> return null
  }
  return tabMove(chosen, enabled, move)
}

/**
 * A segmented control of 2 to 4 [options]: a `borderStrong` edge with `borderStrong` lines between the options, each
 * `controlH − 2` high with padding 0 × `s3`. One Tab stop; Left and Right move and choose (a radio group), Home and
 * End go to the ends. The chosen one is said as selected.
 */
@Composable
fun Segmented(options: List<String>, chosen: Int, onChoose: (Int) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
  require(options.size in 2..SEGMENTED_MAX) { "a segmented control holds 2 to 4 options, not ${options.size}: more than four: use a dropdown" }
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.control)
  var focused by remember { mutableStateOf(false) }
  var byPointer by remember { mutableStateOf(false) }
  val optionH = Kit.size.controlH - 2
  var row = modifier.height(IntrinsicSize.Min).kitFocusRing(focused && !byPointer, shape, FOCUS_OFFSET_BUTTON).clip(shape).border(1.dp, colors.borderStrong, shape)
  if (enabled) {
    row = row
      .onFocusChanged { focused = it.isFocused; if (!it.isFocused) byPointer = false }
      .onKeyEvent { event ->
        byPointer = false
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        val next = segmentedMove(chosen, options.map { true }, event.key) ?: return@onKeyEvent false
        if (next != chosen && next >= 0) onChoose(next)
        true
      }
      .focusable()
  }
  Row(row.semantics { selectableGroup() }) {
    options.forEachIndexed { index, option ->
      if (index > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(colors.borderStrong))
      val source = remember { MutableInteractionSource() }
      val hovered by source.collectIsHoveredAsState()
      val look = segmentLook(index == chosen, hovered, enabled, colors)
      var cell = Modifier.height(optionH.dp).background(look.ground)
      if (look.inset != null) cell = cell.border(1.dp, look.inset)
      if (enabled) {
        cell = cell.hoverable(source).pointerInput(index) {
          awaitPointerEventScope {
            while (true) {
              val event = awaitPointerEvent(PointerEventPass.Main)
              if (event.type == PointerEventType.Release) { byPointer = true; onChoose(index) }
            }
          }
        }
      }
      Box(
        cell.semantics(mergeDescendants = true) {
          role = Role.RadioButton
          selected = index == chosen
          if (enabled) onClick { onChoose(index); true }
        }.padding(horizontal = KitSpace.dp.s3),
        contentAlignment = Alignment.Center,
      ) { BasicText(option, style = Kit.type.body.copy(color = look.ink), maxLines = 1) }
    }
  }
}

