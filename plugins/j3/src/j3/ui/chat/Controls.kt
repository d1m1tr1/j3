package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import j3.ui.J3Palette
import j3.ui.ThemeKeys
import j3.ui.shadeColor
import j3.ui.themeColor
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/**
 * A button that is a picture: a square with no outline, lighter under the pointer. [tip] is its tooltip and what a
 * screen reader says. [glyph] draws the picture, 15 dp wide, in the colour it is given.
 */
@Composable
internal fun IconBox(tip: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 26.dp, enabled: Boolean = true, ink: Color = shadeColor(J3Palette.soft), glyph: DrawScope.(Color) -> Unit) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  Tooltip(tooltip = { Text(tip) }) {
    Box(
      modifier.size(size).clip(RoundedCornerShape(6.dp)).background(if (hovered && enabled) themeColor(ThemeKeys.HOVER, J3Palette.hover) else Color.Transparent)
        .hoverable(source).clickable(enabled = enabled, onClick = onClick).semantics { contentDescription = tip },
      contentAlignment = Alignment.Center,
    ) {
      Canvas(Modifier.size(if (size < 26.dp) 12.dp else 15.dp)) { glyph(if (enabled) ink else ink.copy(alpha = 0.4f)) }
    }
  }
}

/** A line of a glyph drawn on a field of 24 by 24, as the boards draw theirs. */
internal fun DrawScope.stroke24(ink: Color, x1: Float, y1: Float, x2: Float, y2: Float, width: Float = 1.8f) {
  val unit = size.width / 24f
  drawLine(ink, Offset(x1 * unit, y1 * unit), Offset(x2 * unit, y2 * unit), strokeWidth = width * unit, cap = StrokeCap.Round)
}

/** `+`. */
internal fun DrawScope.plusGlyph(ink: Color) {
  stroke24(ink, 12f, 5f, 12f, 19f)
  stroke24(ink, 5f, 12f, 19f, 12f)
}

/** `×`. */
internal fun DrawScope.crossGlyph(ink: Color) {
  stroke24(ink, 6f, 6f, 18f, 18f, 2f)
  stroke24(ink, 18f, 6f, 6f, 18f, 2f)
}
