package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import j3.ui.chat.LineIcon

/** The four states a dot shows, always beside the word that says the state. */
enum class DotState(val mark: KitMark) { Working(KitMark.Working), Waiting(KitMark.Waiting), Failed(KitMark.Failed), Idle(KitMark.Idle) }

/** A state's colour: `success`, `warning`, `danger`, `inkSubtle`. */
fun stateColor(state: DotState, colors: KitColors): Color = when (state) {
  DotState.Working -> colors.success
  DotState.Waiting -> colors.warning
  DotState.Failed -> colors.danger
  DotState.Idle -> colors.inkSubtle
}

/** The dot's colour, also [onSelection]: the state's colour, but Idle in `inkOnSelectionMuted` there, and white in High Contrast ([markOnSelection]). */
fun dotColor(state: DotState, onSelection: Boolean, mode: KitMode, colors: KitColors): Color {
  val color = stateColor(state, colors)
  return if (onSelection) markOnSelection(state.mark, color, mode, colors) else color
}

/**
 * A status dot of `dot` (8). It is not said: the word beside it is. With [pulse] a Working dot dims with the shared
 * pulse ([livePulse]) until it is [frozen] (the pointer or the focus in its row); the other states stay still.
 */
@Composable
fun StatusDot(state: DotState, modifier: Modifier = Modifier, onSelection: Boolean = false, pulse: Boolean = false, frozen: Boolean = false) {
  val color = dotColor(state, onSelection, Kit.mode, Kit.colors)
  val moving = if (pulse) modifier.livePulse(live = state == DotState.Working, frozen = frozen) else modifier
  Box(moving.size(Kit.size.dot.dp).clip(CircleShape).background(color, CircleShape).clearAndSetSemantics {})
}

/** A chip's own height (bundle.css). */
const val CHIP_H = 20

/** A chip has no colour of its own: `ink` on `surfaceControl` in every theme. It has no tone: a state is a word, not a chip. */
fun chipLook(colors: KitColors): PartLook = PartLook(colors.surfaceControl, null, colors.ink)

/** The ink of a chip's icon: the chip's own ink, or [iconColor] (a pull request's glyph says its state by its colour). */
fun chipIconInk(look: PartLook, iconColor: Color?): Color = iconColor ?: look.ink

/**
 * A chip: [text] in `badge` on `surfaceControl`, 20 high, padding 0 × `s2`, corner `radius-control`, with an optional
 * 12 [icon] in the chip's ink or in [iconColor].
 */
@Composable
fun Chip(text: String, modifier: Modifier = Modifier, icon: List<String>? = null, iconColor: Color? = null) {
  val look = chipLook(Kit.colors)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  Row(
    // 20 high, more when the font grows: its words are not cut at Appearance 18.
    modifier.height(maxOf(CHIP_H, Kit.px.badge.line).dp).clip(shape).background(look.ground, shape).padding(horizontal = KitSpace.dp.s2),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically,
  ) {
    if (icon != null) LineIcon(icon, chipIconInk(look, iconColor), size = CHIP_ICON.toFloat())
    BasicText(text, style = Kit.type.badge.copy(color = look.ink), maxLines = 1)
  }
}

/** The icon of a chip. */
const val CHIP_ICON = 12
