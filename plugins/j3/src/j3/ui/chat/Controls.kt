package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import j3.ui.kit.ButtonKind
import j3.ui.kit.FOCUS_OFFSET_BUTTON
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.ui.kit.RoundButton
import j3.ui.kit.RoundKind
import j3.ui.kit.iconButtonLook
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitPress
import j3.ui.kit.partFrame
import j3.ui.kit.partShown
import j3.ui.kit.rememberRowShown
import org.jetbrains.jewel.ui.component.Text

/** A kit icon button that draws a custom glyph. */
@Composable
internal fun IconBox(
  tip: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = S.s6, enabled: Boolean = true,
  ink: Color = Color.Unspecified, glyph: DrawScope.(Color) -> Unit,
) {
  val state = rememberRowShown()
  val shown = state.partShown()
  val look = iconButtonLook(shown.hovered, shown.pressed, enabled, false, Kit.colors)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  KitTooltip(tip) {
    Box(
      modifier.size(size).kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON).partFrame(look, shape)
        .kitPress(state, tip, Role.Button, enabled, onClick),
      contentAlignment = Alignment.Center,
    ) {
      val tint = if (enabled && ink != Color.Unspecified) ink else look.ink
      Canvas(Modifier.size(if (size < S.s6) S.s3 else S.s4)) { glyph(tint) }
    }
  }
}

/** A kit button with an optional tooltip from the agent. */
@Composable
internal fun PillButton(
  label: String, primary: Boolean, tip: String?, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit,
) {
  val kind = if (primary) ButtonKind.Primary else ButtonKind.Default
  KitTooltip(tip.orEmpty(), enabled = tip != null) { KitButton(label, onClick, modifier, kind, enabled = enabled) }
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
  val state = rememberRowShown()
  val shown = state.partShown()
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val active = enabled && (shown.hovered || shown.pressed)
  KitTooltip(tip.orEmpty(), enabled = tip != null) {
    androidx.compose.foundation.layout.Row(
      modifier.kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON)
        .clip(shape).background(if (active) Kit.colors.surfaceControl else ground ?: Color.Transparent)
        .then(if (line != null) Modifier.border(KitSpace.stroke, line, shape) else Modifier)
        .kitPress(state, null, Role.Button, enabled, onClick)
        .padding(horizontal = if (line != null) S.s3 else S.s2, vertical = S.s1),
      horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(S.s1_5),
      verticalAlignment = Alignment.CenterVertically, content = content,
    )
  }
}

/** Keep the shortcut in the tooltip and the accessible name. */
@Composable
internal fun ComposerAction(kind: RoundKind, tip: String, enabled: Boolean, onClick: () -> Unit) {
  KitTooltip(tip) { RoundButton(kind, tip, onClick, enabled = enabled) }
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
  Text(text, color = ink, style = Kit.type.secondary, maxLines = 1, softWrap = false,
       modifier = modifier.background(ground, RoundedCornerShape(KitRadius.dp.card)).padding(horizontal = S.s2))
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
