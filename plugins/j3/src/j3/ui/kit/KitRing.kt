package j3.ui.kit

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/**
 * The kinds of the kit ring: [Live], an arc with a gap of [RING_GAP] at the top (work that runs); [Ask], the same arc
 * with a dot of [ASK_DOT] in its middle (work that waits for the user), so the two differ by shape when still;
 * [Closed], the whole circle (work that ended); [Failed], the whole circle, drawn by the caller in `danger`;
 * [Dashed], the dashed circle of a subagent that runs. Only [Live] and [Dashed] can turn ([KitRing]).
 */
enum class RingKind { Live, Ask, Closed, Failed, Dashed }

/** The gap left open in a live ring, in degrees, centred on the top. */
const val RING_GAP = 70f

/** The centre dot of a ring that waits, in a ring of 16; it scales with the ring. */
const val ASK_DOT = 4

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
  drawRingArc(if (ringClosed(kind)) 0f else RING_GAP, color)
  if (kind == RingKind.Ask) drawCircle(color, radius = size.width * ASK_DOT / 2 / 16)
}

/** The ring's arc with a gap of [gap] degrees centred on the top. */
private fun DrawScope.drawRingArc(gap: Float, color: Color) {
  val stroke = RING_STROKE.dp.toPx()
  val inset = stroke / 2
  val ring = Size(size.width - stroke, size.height - stroke)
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

/** The angle of a ring that ended at [from] (0 to 360), at [progress] of its settle: back to 0, or on to 360 past half a turn. */
internal fun settleAngle(from: Float, progress: Float): Float = from + ((if (from > 180f) 360f else 0f) - from) * progress

/** What a ring drew last: where its settle starts. Kept outside the snapshot. */
private class RingDrawn {
  var angle = 0f
  var color = Color.Unspecified
  var turned = false
}

/** The one-shot settle of a ring that ended: from the angle and the colour it had, to the closed upright ring. */
private class RingSettle(val angle: Float, val color: Color) {
  val progress = Animatable(0f)
}

/**
 * The kit ring of [kind] in [color], [size] square (16 for an item, 12 for a step of a subagent's fold and a tool call).
 *
 * A [turning] ring ([RingKind.Live] or [RingKind.Dashed] only) turns with the shared phase while every gate of
 * [motionGate] is open; [frozen] (the pointer, the focus or a selection in its row) stands it upright at once. The arc
 * is drawn once: a tick turns its layer, so nothing recomposes or draws again.
 *
 * When a turning [RingKind.Live] ring becomes [RingKind.Closed], one progress of [KitMotion.SETTLE_MS] closes the gap,
 * goes to the new [color] and turns to upright by the shorter way. It is read only in the layer and the draw. Where
 * motion may not run, and for every other change, the new mark stands at once. [identity] is the live item: a new
 * one takes nothing of the last.
 */
@Composable
fun KitRing(
  kind: RingKind, color: Color, size: Int, modifier: Modifier = Modifier,
  turning: Boolean = false, frozen: Boolean = false, liveSinceMs: Long? = null, identity: Any? = null,
) {
  val env = LocalMotion.current
  val live = turning && (kind == RingKind.Live || kind == RingKind.Dashed)
  val gate = motionGate(live, frozen, liveSinceMs, identity)
  Subscribe(env.motion, gate.open, MarkMotion.Spin)
  val drawn = remember(identity) { RingDrawn() }
  // Made once for each change of the kind: the ring turned (or was about to) and has ended.
  val settle = remember(identity, kind) {
    if (kind == RingKind.Closed && drawn.turned && gate.settles) RingSettle(drawn.angle, drawn.color) else null
  }
  SideEffect {
    drawn.turned = live && kind == RingKind.Live
    drawn.color = color
  }
  // The window, the panel, the policy, the screen and a freeze end a settle at once, for good.
  val settles = gate.settles && !frozen
  if (settle != null) LaunchedEffect(settle, settles) {
    when {
      !settles -> settle.progress.snapTo(1f)
      // A settle that is over asks for no frame when the window comes back.
      settle.progress.value < 1f -> settle.progress.animateTo(1f, tween(KitMotion.SETTLE_MS, easing = settleEasing))
    }
  }
  val phase = env.motion.phaseMs
  val open = gate.open
  Canvas(
    modifier.then(gate.track).graphicsLayer {
      rotationZ = when {
        open -> spinAngle(phase.value, env.motion.spinSteps)
        settle != null && settles -> settleAngle(settle.angle, settle.progress.value)
        else -> 0f
      }
      drawn.angle = rotationZ
    }.size(size.dp)
  ) {
    val done = if (settle != null && settles) settle.progress.value else 1f
    if (settle == null || done >= 1f) drawKitRing(kind, color) else drawRingArc(RING_GAP * (1 - done), lerp(settle.color, color, done))
  }
}

/** The Stop of a row (board M6 `STOP`): a filled 10 × 10 square with corner 2, in a 16 icon. */
val rowStopGlyph: DrawScope.(Color) -> Unit = { ink ->
  val unit = size.width / 16f
  drawRoundRect(ink, Offset(3 * unit, 3 * unit), Size(10 * unit, 10 * unit), CornerRadius(2 * unit))
}

/** Show in chat (board M6 `JUMP`): an arrow down onto a line, as paths of a 16 line icon. */
val JUMP_ICON = listOf("M8 2.5v7.5M5 7l3 3 3-3M3.5 13h9")

/** Details (board M6 `panel`): a window with a pane at its right, as paths of a 16 line icon. */
val PANEL_ICON = listOf("M4 3h8a1.5 1.5 0 0 1 1.5 1.5v7a1.5 1.5 0 0 1-1.5 1.5h-8a1.5 1.5 0 0 1-1.5-1.5v-7a1.5 1.5 0 0 1 1.5-1.5z", "M9.5 3v10")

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
