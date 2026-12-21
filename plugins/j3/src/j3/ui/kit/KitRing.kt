package j3.ui.kit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/**
 * The kinds of the kit ring (#79 Task 9, the still part of #74 Task 5): [Live], an arc with a gap of [RING_GAP] at the
 * top (work that runs); [Closed], the whole circle (work that ended); [Failed], the whole circle, drawn by the caller
 * in `danger`; [Dashed], the dashed circle of a subagent that runs. Drawn still: the turning is #74's.
 */
enum class RingKind { Live, Closed, Failed, Dashed }

/** The gap left open in a live ring, in degrees, centred on the top. */
const val RING_GAP = 70f

/** The ring of a step in a subagent's fold (board #79 `steps_fold`), and the height of its row. */
const val RING_STEP = 12
const val STEP_ROW_H = 20

/** The stroke of the ring, at every size. */
const val RING_STROKE = 1.5f

/** Whether a ring of [kind] is the whole circle. */
fun ringClosed(kind: RingKind): Boolean = kind == RingKind.Closed || kind == RingKind.Failed

/** Draws the ring of [kind] in [color], filling the draw scope (16 or 12 square). */
fun DrawScope.drawKitRing(kind: RingKind, color: Color) {
  if (kind == RingKind.Dashed) return drawDashedRing(color)
  val stroke = RING_STROKE.dp.toPx()
  val inset = stroke / 2
  val ring = Size(size.width - stroke, size.height - stroke)
  val gap = if (kind == RingKind.Live) RING_GAP else 0f
  drawArc(color, -90f + gap / 2, 360f - gap, false, Offset(inset, inset), ring, style = Stroke(stroke))
}

/** The dashed circle of a subagent that runs: radius 9, stroke 1.7, dash 3 / 3.5, round ends, on a grid of 24. */
fun DrawScope.drawDashedRing(ink: Color) {
  val unit = size.width / 24f
  drawCircle(
    ink, radius = 9 * unit, center = Offset(12 * unit, 12 * unit),
    style = Stroke(1.7f * unit, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f * unit, 3.5f * unit))),
  )
}

/** The kit ring of [kind] in [color], [size] square (16 for an item, 12 for a step of a subagent's fold). */
@Composable
fun KitRing(kind: RingKind, color: Color, size: Int, modifier: Modifier = Modifier) {
  Canvas(modifier.size(size.dp)) { drawKitRing(kind, color) }
}

/** The Stop of a row (board M6 `STOP`): a filled 10 × 10 square with corner 2, in a 16 icon. */
val rowStopGlyph: DrawScope.(Color) -> Unit = { ink ->
  val unit = size.width / 16f
  drawRoundRect(ink, Offset(3 * unit, 3 * unit), Size(10 * unit, 10 * unit), CornerRadius(2 * unit))
}

/** Show in chat (board M6 `JUMP`): an arrow down onto a line, as paths of a 16 line icon. */
val JUMP_ICON = listOf("M8 2.5v7.5M5 7l3 3 3-3M3.5 13h9")

/** The kind icon of a command (board `TERM`): a box with a prompt and a line, as paths of a 16 line icon. */
val TERMINAL_ICON = listOf(
  "M3.5 3h9a1.5 1.5 0 0 1 1.5 1.5v7a1.5 1.5 0 0 1-1.5 1.5h-9a1.5 1.5 0 0 1-1.5-1.5v-7a1.5 1.5 0 0 1 1.5-1.5z",
  "M5 6.5l2 1.5-2 1.5M8.5 10h2.5",
)

/** The kind icon of a subagent (board `BOT`): a head with an antenna and two eyes, as paths of a 16 line icon. */
val SUBAGENT_ICON = listOf(
  "M5 5.5h6a2 2 0 0 1 2 2v3.5a2 2 0 0 1-2 2h-6a2 2 0 0 1-2-2v-3.5a2 2 0 0 1 2-2z",
  "M8 5.5V3",
  "M5.5 9.2a.5 .5 0 1 0 1 0a.5 .5 0 1 0-1 0",
  "M9.5 9.2a.5 .5 0 1 0 1 0a.5 .5 0 1 0-1 0",
)
