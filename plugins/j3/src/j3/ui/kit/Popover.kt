package j3.ui.kit

import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/** How long the pointer rests before a tooltip shows, in ms: the platform's. */
const val TOOLTIP_DELAY_MS = 600

/** How far under the pointer a tooltip stands. */
internal const val TOOLTIP_OFFSET = 16

/** The popup frame of the kit: `surfaceIsland`, a 1 px `border`, corner `radius-popup`, the popup shadow (High Contrast: none, its edge is `border`). */
@Composable
fun Modifier.kitPopupFrame(): Modifier {
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.popup)
  val shadow = colors.shadow
  val shadowed = if (shadow != null) shadow(shadow.blur.dp / 2, shape, ambientColor = kitShadowColor(shadow), spotColor = kitShadowColor(shadow)) else this
  return shadowed.background(colors.surfaceIsland, shape).border(1.dp, colors.border, shape)
}

/** The colour of [spec], with its opacity. */
fun kitShadowColor(spec: KitShadowSpec): androidx.compose.ui.graphics.Color = kitColor(spec.rgb).copy(alpha = spec.alphaPercent / 100f)

/** What a tooltip shows: [text] and its [shortcut] in the popup frame (the gallery draws it too). */
@Composable
fun KitTooltipBody(text: String, shortcut: String? = null) {
  Row(
    Modifier.kitPopupFrame().padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
  ) {
    BasicText(text, style = Kit.type.secondary.copy(color = Kit.colors.ink))
    if (shortcut != null) BasicText(shortcut, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
  }
}

/**
 * The kit's tooltip: [text] in `secondary` `ink` and the [shortcut] in `inkMuted`, in the popup frame with padding
 * `s1` × `s2`; while not [enabled], none. Built on Compose's tooltip area, the one Jewel's tooltip stands on: Jewel's own draws its frame in
 * Jewel's style. It stands under the pointer; with [above], over the content with its right edge 4 past it (board #74 M6
 * `.tip`), where it hides no row below.
 */
@Composable
fun KitTooltip(text: String, shortcut: String? = null, enabled: Boolean = true, above: Boolean = false, content: @Composable () -> Unit) {
  TooltipArea(
    // Not enabled: nothing is shown, and the content keeps its place in the composition.
    tooltip = { if (enabled) KitTooltipBody(text, shortcut) },
    delayMillis = TOOLTIP_DELAY_MS,
    tooltipPlacement =
      if (above) TooltipPlacement.ComponentRect(Alignment.TopEnd, Alignment.TopStart, DpOffset(KitSpace.dp.s1, -KitSpace.dp.s1_5))
      else TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, TOOLTIP_OFFSET.dp)),
  ) { Box { content() } }
}

/**
 * A popover's content in the popup frame of the kit, [padding] inside (`s4` on every side unless given: a row's card
 * takes `s2` × `s3`). The popup that holds it is the caller's (Jewel's popup).
 */
@Composable
fun Popover(modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(KitSpace.dp.s4), content: @Composable () -> Unit) {
  Box(modifier.kitPopupFrame().padding(padding)) { content() }
}
