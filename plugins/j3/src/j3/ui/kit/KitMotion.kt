package j3.ui.kit

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing

/**
 * The kit's own motion tokens (lead's Ruling 1, board #74), not in the user's `tokens.json`. Only live work moves:
 * a ring turns once per [SPIN_MS], a Working dot pulses once per [PULSE_MS] down to [PULSE_LOW], a mark waits
 * [START_DELAY_MS] before it moves, and a mark that stops settles in [SETTLE_MS]. A turn has [SPIN_STEPS] steps and the
 * pulse [PULSE_STEPS] in each ease: the shared ticker writes its phase only at those ([LiveMotion]).
 */
object KitMotion {
  const val SPIN_MS = 1000
  const val PULSE_MS = 2000
  const val START_DELAY_MS = 300
  const val SETTLE_MS = 150
  const val SPIN_STEPS = 16
  const val PULSE_STEPS = 3

  /** The lowest opacity of a Working dot: the least at which `success` keeps 3:1 on every ground it sits on (board M3). */
  const val PULSE_LOW = 0.8f

  /** The pulse's knots: (fraction of the cycle, opacity). Hold, ease in and out, hold, ease back. */
  val PULSE: List<Pair<Float, Float>> = listOf(0f to 1f, 0.4f to 1f, 0.6f to PULSE_LOW, 0.8f to PULSE_LOW, 1f to 1f)
}

/** The angle of a turning ring at [phaseMs] of the shared phase: 0 to 360, clockwise, in [steps] equal steps. */
fun spinAngle(phaseMs: Long, steps: Int = KitMotion.SPIN_STEPS): Float =
  Math.floorMod(phaseMs, KitMotion.SPIN_MS.toLong()) * steps / KitMotion.SPIN_MS * 360f / steps

/** How long after [phaseMs] a turning ring takes its next step, in ms. */
internal fun untilSpinStep(phaseMs: Long, steps: Int = KitMotion.SPIN_STEPS): Long {
  val at = Math.floorMod(phaseMs, KitMotion.SPIN_MS.toLong())
  val next = at * steps / KitMotion.SPIN_MS + 1
  return Math.ceilDiv(next * KitMotion.SPIN_MS, steps.toLong()) - at
}

/** The opacity of a pulsing dot at [phaseMs] of the shared phase: a quadratic ease in and out between the knots of [KitMotion.PULSE]. */
fun pulseAlpha(phaseMs: Long): Float {
  val u = Math.floorMod(phaseMs, KitMotion.PULSE_MS.toLong()).toFloat() / KitMotion.PULSE_MS
  val knots = KitMotion.PULSE
  for (i in 0 until knots.size - 1) {
    val (u0, a0) = knots[i]
    val (u1, a1) = knots[i + 1]
    if (u in u0..u1) {
      val x = if (u1 == u0) 0f else (u - u0) / (u1 - u0)
      val e = if (x < 0.5f) 2 * x * x else 1 - (-2 * x + 2) * (-2 * x + 2) / 2
      return a0 + (a1 - a0) * e
    }
  }
  return 1f
}

/**
 * What a pulsing dot is drawn at: from each time in the cycle, in ms, the opacity that stands until the next one. Each ease
 * has [KitMotion.PULSE_STEPS] equal steps of opacity, at the times when the curve of [pulseAlpha] is at them, so the
 * low and the full opacity come when the board has them. Between two of these the dot looks the same.
 */
internal val PULSE_LOOKS: List<Pair<Long, Float>> = buildList {
  val steps = KitMotion.PULSE_STEPS
  val (_, down, low, back, end) = KitMotion.PULSE.map { it.first * KitMotion.PULSE_MS.toDouble() }
  // How far into an ease, from 0 to 1, its curve has done [part] of its way: 2x² up to the half, then the same from the end.
  fun reached(part: Double) = if (part <= 0.5) kotlin.math.sqrt(part / 2) else 1 - kotlin.math.sqrt((1 - part) / 2)
  fun look(step: Int) = 1 - (1 - KitMotion.PULSE_LOW) * step / steps
  add(0L to 1f)
  for (step in 1..steps) add(kotlin.math.ceil(down + (low - down) * reached(step.toDouble() / steps) - ROUNDING).toLong() to look(step))
  for (step in 1..steps) add(kotlin.math.ceil(back + (end - back) * reached(step.toDouble() / steps) - ROUNDING).toLong() to look(steps - step))
}

/** What the sums of the times leave, in ms. */
private const val ROUNDING = 0.001

/** The opacity a pulsing dot is drawn at, at [phaseMs] of the shared phase ([PULSE_LOOKS]). */
fun pulseShown(phaseMs: Long): Float {
  val at = Math.floorMod(phaseMs, KitMotion.PULSE_MS.toLong())
  return PULSE_LOOKS.last { it.first <= at }.second
}

/** How long after [phaseMs] a pulsing dot changes next, in ms. */
internal fun untilPulseStep(phaseMs: Long): Long {
  val at = Math.floorMod(phaseMs, KitMotion.PULSE_MS.toLong())
  return PULSE_LOOKS.first { it.first > at }.first - at
}

/** The ease of a settle ([KitMotion.SETTLE_MS]): ease-out. */
val settleEasing: Easing = CubicBezierEasing(0f, 0f, 0.58f, 1f)
