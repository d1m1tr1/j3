package j3.ui.kit

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.window.PopupPositionProvider

/** How long the pointer rests before a tooltip shows, in ms: the platform's. */
const val TOOLTIP_DELAY_MS = 600

/** How far from the pointer a tooltip stands, under it or over it. */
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
 * Where a tooltip stands for a pointer at [pointer] of its content: [gapPx] under it; where there is no room under it, [gapPx]
 * over it; where there is room on neither side, on the side with more room, cut by the window. Never under the pointer: the
 * content would lose it, and the tooltip would go and come again (#106). It begins at the pointer, or ends there at the right
 * edge, and keeps [marginPx] from the sides of the window.
 */
internal class TipPlace(private val pointer: IntOffset, private val gapPx: Int, private val marginPx: Int) : PopupPositionProvider {
  override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
    val at = anchorBounds.topLeft + pointer
    val under = at.y + gapPx
    val over = at.y - gapPx - popupContentSize.height
    val y = when {
      under + popupContentSize.height <= windowSize.height - marginPx -> under
      over >= marginPx -> over
      windowSize.height - under >= at.y - gapPx -> under
      else -> over
    }
    val last = windowSize.width - marginPx - popupContentSize.width
    val x = if (at.x <= last) at.x else minOf(at.x - popupContentSize.width, last)
    return IntOffset(x.coerceAtLeast(marginPx), y)
  }
}

@OptIn(ExperimentalFoundationApi::class)
private object UnderPointer : TooltipPlacement {
  @Composable
  override fun positionProvider(cursorPosition: Offset): PopupPositionProvider {
    val density = LocalDensity.current
    return remember(cursorPosition, density) {
      with(density) { TipPlace(cursorPosition.round(), TOOLTIP_OFFSET.dp.roundToPx(), KitSpace.dp.s1.roundToPx()) }
    }
  }
}

/**
 * The kit's tooltip: [text] in `secondary` `ink` and the [shortcut] in `inkMuted`, in the popup frame with padding
 * `s1` × `s2`; while not [enabled], none. Built on Compose's tooltip area, the one Jewel's tooltip stands on: Jewel's own draws its frame in
 * Jewel's style. It stands near the pointer and never on it ([TipPlace]); with [above], over the content with its right edge 4 past it (board #74 M6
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
      else UnderPointer,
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
