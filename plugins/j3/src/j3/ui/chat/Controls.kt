package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import j3.ui.J3Palette
import j3.ui.ThemeKeys
import j3.ui.shadeColor
import j3.ui.themeColor
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/**
 * A button that is a picture: a square with no outline, lighter under the pointer, with a ring while it has the keyboard. [tip] is its tooltip and what a
 * screen reader says. [glyph] draws the picture, 15 dp wide, in the colour it is given.
 */
@Composable
internal fun IconBox(tip: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 26.dp, enabled: Boolean = true, ink: Color = shadeColor(J3Palette.soft), glyph: DrawScope.(Color) -> Unit) {
  val source = remember { MutableInteractionSource() }
  val under by source.collectIsHoveredAsState()
  val focused by source.collectIsFocusedAsState()
  val hovered = j3.ui.LocalShown.current?.hovered ?: under
  val ring = org.jetbrains.jewel.foundation.theme.JewelTheme.globalColors.outlines.focused
  Tooltip(tooltip = { Text(tip) }) {
    Box(
      modifier.size(size).clip(RoundedCornerShape(6.dp)).background(if (hovered && enabled) themeColor(ThemeKeys.HOVER, J3Palette.hover) else Color.Transparent)
        .then(if (focused) Modifier.border(1.dp, ring, RoundedCornerShape(6.dp)) else Modifier)
        .hoverable(source).clickable(interactionSource = source, indication = androidx.compose.foundation.LocalIndication.current, enabled = enabled, onClick = onClick).semantics { contentDescription = tip },
      contentAlignment = Alignment.Center,
    ) {
      // A button that is off has a colour of its own: a faded one could not be seen on the panel.
      val off = Color(0xFF000000L or j3.ui.diff.iconInk(enabled = false, dark = org.jetbrains.jewel.foundation.theme.JewelTheme.isDark).toLong())
      Canvas(Modifier.size(if (size < 26.dp) 12.dp else 15.dp)) { glyph(if (enabled) ink else off) }
    }
  }
}

/**
 * A button with a word: the main one of its row on the accent ([primary]), any other in an outline. [tip] is its
 * tooltip; none for null.
 */
@Composable
internal fun PillButton(label: String, primary: Boolean, tip: String?, modifier: Modifier = Modifier, enabled: Boolean = true,
  corner: Dp = 6.dp, horizontal: Dp = 10.dp, vertical: Dp = 4.dp, fontSize: TextUnit = TextUnit.Unspecified, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val under by source.collectIsHoveredAsState()
  val hovered = j3.ui.LocalShown.current?.hovered ?: under
  val shape = RoundedCornerShape(corner)
  // The one look of a button with words: a button of a Swing part is drawn from the same.
  val look = j3.ui.diff.buttonLook(main = primary, on = false, enabled = enabled, hover = hovered, dark = org.jetbrains.jewel.foundation.theme.JewelTheme.isDark)
  fun colour(rgb: Int) = Color(0xFF000000L or rgb.toLong())
  val button: @Composable () -> Unit = {
    Box(
      modifier.clip(shape).background(look.ground?.let { colour(it) } ?: Color.Transparent).border(1.dp, colour(look.line), shape)
        .hoverable(source).clickable(enabled = enabled, onClick = onClick).padding(horizontal = horizontal, vertical = vertical),
    ) {
      Text(label, color = colour(look.text), fontSize = fontSize, fontWeight = if (primary) androidx.compose.ui.text.font.FontWeight.Medium else null, maxLines = 1, softWrap = false,
           overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
  }
  if (tip == null) button() else Tooltip(tooltip = { Text(tip) }) { button() }
}

/**
 * A button with no outline and no ground until the pointer is on it: a row of [content], such as a word and an arrow.
 */
@Composable
internal fun QuietButton(
  tip: String?, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
  /** An outline of this colour, as the buttons of the form of a new thread have; none for null. */
  line: Color? = null,
  /** The ground while the pointer is not on it; none for null. */
  ground: Color? = null,
  content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val shape = RoundedCornerShape(6.dp)
  val button: @Composable () -> Unit = {
    androidx.compose.foundation.layout.Row(
      modifier.clip(shape).background(if (hovered && enabled) themeColor(ThemeKeys.LINE, J3Palette.line) else ground ?: Color.Transparent)
        .then(if (line != null) Modifier.border(1.dp, line, shape) else Modifier)
        .hoverable(source).clickable(enabled = enabled, onClick = onClick).padding(horizontal = if (line != null) 10.dp else 8.dp, vertical = 3.dp),
      horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, content = content,
    )
  }
  if (tip == null) button() else Tooltip(tooltip = { Text(tip) }) { button() }
}

/**
 * The one round button of a row, 32 by 32: filled with the text colour, with a glyph in the colour of the window.
 * It is dim when it cannot be pressed.
 */
@Composable
internal fun RoundButton(tip: String, enabled: Boolean, onClick: () -> Unit, glyph: DrawScope.(Color) -> Unit) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val ground = org.jetbrains.jewel.foundation.theme.JewelTheme.globalColors.text.normal
  val ink = themeColor(ThemeKeys.WINDOW, J3Palette.window)
  Tooltip(tooltip = { Text(tip) }) {
    Box(
      Modifier.size(32.dp).clip(androidx.compose.foundation.shape.CircleShape).background(ground.copy(alpha = if (!enabled) 0.35f else if (hovered) 0.88f else 1f))
        .hoverable(source).clickable(enabled = enabled, onClick = onClick).semantics { contentDescription = tip },
      contentAlignment = Alignment.Center,
    ) {
      Canvas(Modifier.size(16.dp)) { glyph(ink) }
    }
  }
}

/** An arrow up: send. */
internal fun DrawScope.sendGlyph(ink: Color) {
  stroke24(ink, 12f, 19f, 12f, 6f, 2.2f)
  stroke24(ink, 6f, 12f, 12f, 6f, 2.2f)
  stroke24(ink, 18f, 12f, 12f, 6f, 2.2f)
}

/** An arrow up to a line: send when the turn ends. */
internal fun DrawScope.queueGlyph(ink: Color) {
  stroke24(ink, 6f, 4f, 18f, 4f, 2.2f)
  stroke24(ink, 12f, 20f, 12f, 9f, 2.2f)
  stroke24(ink, 7f, 14f, 12f, 9f, 2.2f)
  stroke24(ink, 17f, 14f, 12f, 9f, 2.2f)
}

/** A filled square: stop. */
internal fun DrawScope.stopGlyph(ink: Color) {
  val unit = size.width / 24f
  drawRoundRect(ink, Offset(6 * unit, 6 * unit), androidx.compose.ui.geometry.Size(12 * unit, 12 * unit), androidx.compose.ui.geometry.CornerRadius(2 * unit))
}

/** A paperclip: attach. */
internal fun DrawScope.clipGlyph(ink: Color) {
  val unit = size.width / 24f
  val path = androidx.compose.ui.graphics.Path().apply {
    moveTo(20f * unit, 11f * unit)
    lineTo(12f * unit, 19f * unit)
    cubicTo(9.5f * unit, 21.5f * unit, 5f * unit, 17f * unit, 7.5f * unit, 14.5f * unit)
    lineTo(15.5f * unit, 6.5f * unit)
    cubicTo(17.5f * unit, 4.5f * unit, 20f * unit, 7f * unit, 18f * unit, 9f * unit)
    lineTo(10.5f * unit, 16.5f * unit)
    cubicTo(9.5f * unit, 17.5f * unit, 8.5f * unit, 16f * unit, 9.5f * unit, 15f * unit)
    lineTo(16f * unit, 8.5f * unit)
  }
  drawPath(path, ink, style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f * unit, cap = StrokeCap.Round))
}

/** A word on a rounded ground: `Approval`, `Plan mode · read-only`. */
@Composable
internal fun Pill(text: String, ground: Color, ink: Color, modifier: Modifier = Modifier) {
  Text(text, color = ink, fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp), maxLines = 1, softWrap = false,
       modifier = modifier.background(ground, RoundedCornerShape(9.dp)).padding(horizontal = 7.dp))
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

/** A picture: a frame, a sun and a hill. */
internal fun DrawScope.pictureGlyph(ink: Color) {
  val unit = size.width / 24f
  drawRoundRect(ink, Offset(3 * unit, 5 * unit), androidx.compose.ui.geometry.Size(18 * unit, 14 * unit), androidx.compose.ui.geometry.CornerRadius(2 * unit), style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f * unit))
  drawCircle(ink, 1.5f * unit, Offset(9 * unit, 10 * unit), style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f * unit))
  stroke24(ink, 21f, 16f, 16f, 11f)
  stroke24(ink, 16f, 11f, 8f, 19f)
}

/** Lines of text. */
internal fun DrawScope.linesGlyph(ink: Color) {
  stroke24(ink, 4f, 6f, 20f, 6f)
  stroke24(ink, 4f, 10f, 20f, 10f)
  stroke24(ink, 4f, 14f, 14f, 14f)
  stroke24(ink, 4f, 18f, 16f, 18f)
}

/** Lines of a file, as the chip of a selection has them: two long ones and a short one. */
internal fun DrawScope.selectionGlyph(ink: Color) {
  stroke24(ink, 4f, 6f, 20f, 6f, 2f)
  stroke24(ink, 4f, 12f, 20f, 12f, 2f)
  stroke24(ink, 4f, 18f, 14f, 18f, 2f)
}

/** A pin: the mark of a selection that stays. */
internal fun DrawScope.pinGlyph(ink: Color) {
  stroke24(ink, 12f, 17f, 12f, 22f, 2f)
  val head = listOf(8f to 3f, 16f to 3f, 15f to 9f, 18f to 13f, 6f to 13f, 9f to 9f, 8f to 3f)
  for ((from, to) in head.zipWithNext()) stroke24(ink, from.first, from.second, to.first, to.second, 2f)
}

/** A sheet. */
internal fun DrawScope.fileGlyph(ink: Color) {
  val unit = size.width / 24f
  drawRoundRect(ink, Offset(6 * unit, 3 * unit), androidx.compose.ui.geometry.Size(12 * unit, 18 * unit), androidx.compose.ui.geometry.CornerRadius(2 * unit), style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f * unit))
  stroke24(ink, 9f, 9f, 15f, 9f)
  stroke24(ink, 9f, 13f, 15f, 13f)
}

/** An eye: "look at it". */
internal fun DrawScope.eyeGlyph(ink: Color) {
  val unit = size.width / 24f
  drawOval(ink, Offset(2 * unit, 6 * unit), androidx.compose.ui.geometry.Size(20 * unit, 12 * unit), style = androidx.compose.ui.graphics.drawscope.Stroke(2f * unit))
  drawCircle(ink, 3 * unit, Offset(12 * unit, 12 * unit), style = androidx.compose.ui.graphics.drawscope.Stroke(2f * unit))
}

/** An arrow to the right: send to another place. */
internal fun DrawScope.forwardGlyph(ink: Color) {
  stroke24(ink, 4f, 12f, 17f, 12f, 1.7f)
  stroke24(ink, 12f, 6f, 18f, 12f, 1.7f)
  stroke24(ink, 18f, 12f, 12f, 18f, 1.7f)
}

/** Three dots in a row: more actions. */
internal fun DrawScope.moreGlyph(ink: Color) {
  val unit = size.width / 24f
  for (x in listOf(5f, 12f, 19f)) drawCircle(ink, 1.6f * unit, Offset(x * unit, 12 * unit))
}

/** `×`. */
internal fun DrawScope.crossGlyph(ink: Color) {
  stroke24(ink, 6f, 6f, 18f, 18f, 2f)
  stroke24(ink, 18f, 6f, 6f, 18f, 2f)
}

/** A terminal: a box with a prompt and a line, as the board `Background` draws it. */
internal fun DrawScope.terminalGlyph(ink: Color) {
  val unit = size.width / 24f
  drawRoundRect(ink, Offset(3 * unit, 4 * unit), androidx.compose.ui.geometry.Size(18 * unit, 16 * unit), androidx.compose.ui.geometry.CornerRadius(2 * unit), style = androidx.compose.ui.graphics.drawscope.Stroke(1.7f * unit))
  stroke24(ink, 7f, 9f, 10f, 12f, 1.7f)
  stroke24(ink, 10f, 12f, 7f, 15f, 1.7f)
  stroke24(ink, 13f, 15f, 17f, 15f, 1.7f)
}

/** A check: a subagent that finished, as the board `SubagentView` draws it in frame 2. */
internal fun DrawScope.checkGlyph(ink: Color) {
  val unit = size.width / 24f
  val path = androidx.compose.ui.graphics.Path().apply { moveTo(5 * unit, 12.5f * unit); lineTo(10 * unit, 17.5f * unit); lineTo(19 * unit, 7 * unit) }
  drawPath(path, ink, style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f * unit, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
}

/** A dashed circle: a subagent that runs in the background, as the board `Background` draws it in frame 2. */
internal fun DrawScope.dashedCircleGlyph(ink: Color) {
  val unit = size.width / 24f
  drawCircle(
    ink, radius = 9 * unit, center = Offset(12 * unit, 12 * unit),
    style = androidx.compose.ui.graphics.drawscope.Stroke(
      1.7f * unit, cap = StrokeCap.Round, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(3f * unit, 3.5f * unit)),
    ),
  )
}

/**
 * The icons of the rows of the work log and the two arrows of a row that opens, from board `WorkLog`. They are paths on a
 * grid of 16, for [LineIcon]. [DOT] is for a step that has no picture of its own.
 */
internal object WorkIcons {
  val TERMINAL = listOf("M3.33 2.67h9.33a1.33 1.33 0 0 1 1.33 1.33v8a1.33 1.33 0 0 1-1.33 1.33H3.33A1.33 1.33 0 0 1 2 12V4a1.33 1.33 0 0 1 1.33-1.33Z", "M4.67 6l2 2-2 2M8.67 10h2.67")
  val FILE = listOf("M9.33 2H4.67a1.33 1.33 0 0 0-1.33 1.33v9.33a1.33 1.33 0 0 0 1.33 1.33h6.67a1.33 1.33 0 0 0 1.33-1.33V5.33z", "M9.33 2v3.33h3.33")
  val EYE = listOf("M1.33 8s2.67-4.67 6.67-4.67S14.67 8 14.67 8s-2.67 4.67-6.67 4.67S1.33 8 1.33 8z", "M9.67 8a1.67 1.67 0 1 1-3.33 0a1.67 1.67 0 1 1 3.33 0Z")
  val AGENT = listOf("M10.33 5.33a2.33 2.33 0 1 1-4.67 0a2.33 2.33 0 1 1 4.67 0Z", "M3.33 13.33c.67-2.67 2.67-4 4.67-4s4 1.33 4.67 4")
  val DOT = listOf("M9.5 8a1.5 1.5 0 1 1-3 0a1.5 1.5 0 1 1 3 0Z")
  val RIGHT = listOf("M6 4l4 4-4 4")
  val DOWN = listOf("M4 6l4 4 4-4")
}

/** The pictures of this file by name, for a caller outside the package. */
internal object ControlGlyphs {
  fun DrawScope.plus(ink: Color) = plusGlyph(ink)
}
