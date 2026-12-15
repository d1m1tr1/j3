package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** The stop square of the live pill's stop button. */
const val PILL_STOP_SQUARE = 12

/** What the live pill says: "plan.md, working · 14h 3m, open the thread". */
fun livePillSaid(name: String, words: String): String = "$name, $words, open the thread"

/** What the stop beside the pill says. */
fun pillStopSaid(name: String): String = "Stop $name"

/**
 * The live pill of the title bar: `controlH`, corner `radius-card`, `surfaceIsland`, a 1 px `border`, padding 0 × `s3`
 * (the lead's ruling: 10 snaps to 12), gap `s2`: a working dot, the thread's [name], its [words] ("working · 14h 3m")
 * in `success`, a chevron in `inkMuted`; `surfaceControl` under the pointer. The stop beside it is an icon button
 * with a 12 square in `danger`.
 */
@Composable
fun LivePill(name: String, words: String, onOpen: () -> Unit, onStop: () -> Unit, modifier: Modifier = Modifier) {
  val colors = Kit.colors
  val state = rememberRowShown()
  val shown = state.partShown()
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val ground = if (shown.hovered && colors.hoverOutline == null) colors.surfaceControl else colors.surfaceIsland
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically) {
    Row(
      Modifier.height(Kit.size.controlH.dp).kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON).clip(shape).background(ground, shape)
        .border(1.dp, if (shown.hovered && colors.hoverOutline != null) colors.hoverOutline else colors.border, shape)
        .kitPress(state, livePillSaid(name, words), Role.Button, true, onOpen).padding(horizontal = KitSpace.dp.s3),
      horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
    ) {
      StatusDot(DotState.Working)
      BasicText(name, style = Kit.type.body.copy(color = colors.ink), maxLines = 1)
      BasicText(words, style = Kit.type.secondaryTnum.copy(color = colors.success), maxLines = 1)
      FoldChevron(false, colors.inkMuted, Modifier.size(TRIGGER_CHEVRON.dp))
    }
    StopButton(pillStopSaid(name), onStop)
  }
}

/** The stop of a live pill: an icon button with a 12 square in `danger`. */
@Composable
private fun StopButton(said: String, onStop: () -> Unit) {
  val colors = Kit.colors
  val state = rememberRowShown()
  val shown = state.partShown()
  val look = iconButtonLook(shown.hovered, shown.pressed, true, false, colors)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  KitTooltip(said) {
    Box(
      Modifier.size(IconButtonSize.Header.px.dp).kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON).partFrame(look, shape).kitPress(state, said, Role.Button, true, onStop),
      contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(PILL_STOP_SQUARE.dp).clip(RoundedCornerShape(STOP_CORNER.dp)).background(colors.danger)) }
  }
}
