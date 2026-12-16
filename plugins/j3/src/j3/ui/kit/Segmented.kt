package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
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

/**
 * The look of one option: chosen, `selection` with a 1 px `accent` inset; under the pointer `surfaceControl` (High
 * Contrast: an outline in `hoverOutline`); a control that is not enabled has no fill and no inset, `inkSubtle` words.
 */
fun segmentLook(chosen: Boolean, hovered: Boolean, enabled: Boolean, colors: KitColors): SegmentLook = when {
  !enabled -> SegmentLook(Color.Transparent, null, colors.inkSubtle)
  chosen -> SegmentLook(colors.selection, colors.accent, colors.ink)
  hovered && colors.hoverOutline != null -> SegmentLook(Color.Transparent, colors.hoverOutline, colors.ink)
  hovered -> SegmentLook(colors.surfaceControl, null, colors.ink)
  else -> SegmentLook(Color.Transparent, null, colors.ink)
}

/** The edge and the lines between the options: `borderStrong`, `border` when the control is not enabled. */
fun segmentEdge(enabled: Boolean, colors: KitColors): Color = if (enabled) colors.borderStrong else colors.border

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
 * `controlH − 2` high with padding 0 × `s3` (0 × `s2` when [dense], as the archived list of ThreadListA.png A2 has it). One Tab stop; Left and Right move and choose (a radio group), Home and
 * End go to the ends. The chosen one is said as selected.
 */
@Composable
fun Segmented(options: List<String>, chosen: Int, onChoose: (Int) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, dense: Boolean = false) {
  require(options.size in 2..SEGMENTED_MAX) { "a segmented control holds 2 to 4 options, not ${options.size}: more than four: use a dropdown" }
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.control)
  var focused by remember { mutableStateOf(false) }
  var byPointer by remember { mutableStateOf(false) }
  val choose by rememberUpdatedState(onChoose)
  val current by rememberUpdatedState(chosen)
  val requester = remember { FocusRequester() }
  val edge = segmentEdge(enabled, colors)
  // The options are controlH − 2 high inside the 1 px edge: the control is controlH high, as bundle.css draws it.
  val optionH = Kit.size.controlH - 2
  // Pictures force the ring, and the pointer over the option after the chosen one ([j3.ui.LocalShown]).
  val forced = j3.ui.LocalShown.current
  var row = modifier.height(IntrinsicSize.Min).kitFocusRing(forced?.focused ?: (focused && !byPointer), shape, FOCUS_OFFSET_BUTTON).clip(shape).border(1.dp, edge, shape)
  if (enabled) {
    row = row
      .focusRequester(requester)
      .onFocusChanged { focused = it.isFocused; if (!it.isFocused) byPointer = false }
      .onKeyEvent { event ->
        byPointer = false
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        val next = segmentedMove(current, options.map { true }, event.key) ?: return@onKeyEvent false
        if (next != current && next >= 0) choose(next)
        true
      }
      .focusable()
  }
  Row(row.padding(1.dp).semantics { selectableGroup() }) {
    options.forEachIndexed { index, option ->
      if (index > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(edge))
      val source = remember { MutableInteractionSource() }
      val hovered by source.collectIsHoveredAsState()
      val look = segmentLook(index == chosen, if (forced?.hovered == true) index == (chosen + 1) % options.size else hovered, enabled, colors)
      var cell = Modifier.height(optionH.dp).background(look.ground)
      if (look.inset != null) cell = cell.border(1.dp, look.inset)
      if (enabled) {
        // A click (not any release: a drag that leaves is no choice), which also gives the control the focus.
        cell = cell.focusProperties { canFocus = false }.clickable(interactionSource = source, indication = null) {
          byPointer = true
          requester.requestFocus()
          choose(index)
        }
      }
      Box(
        cell.semantics(mergeDescendants = true) {
          role = Role.RadioButton
          selected = index == chosen
          if (!enabled) disabled()
        }.padding(horizontal = if (dense) KitSpace.dp.s2 else KitSpace.dp.s3),
        contentAlignment = Alignment.Center,
      ) { BasicText(option, style = Kit.type.body.copy(color = look.ink), maxLines = 1) }
    }
  }
}
