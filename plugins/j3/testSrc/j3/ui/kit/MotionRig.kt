package j3.ui.kit

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import kotlin.math.abs

/** What a test of live marks holds: the ticker, the policy, the window's focus, the panel, and a clock the test moves. */
internal class MotionRig {
  var now = 0L
  val allowed = mutableStateOf(true)
  val panel = mutableStateOf(true)
  lateinit var motion: LiveMotion

  val window = Window()

  class Window : WindowInfo {
    var focusedState by mutableStateOf(true)
    override val isWindowFocused: Boolean get() = focusedState
  }
}

/** Shows [content] with a ticker on the composition's clock and the gates of [rig]. The test moves the clock. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.motionSurface(rig: MotionRig, mode: KitMode = KitMode.Dark, content: @Composable () -> Unit) {
  mainClock.autoAdvance = false
  setContent {
    val scope = rememberCoroutineScope()
    val motion = remember { LiveMotion(CoroutineTickTimer(scope), { rig.now }).also { rig.motion = it } }
    CompositionLocalProvider(
      LocalKit provides kitValues(mode),
      LocalMotion provides remember { MotionEnv(motion, rig.allowed, { rig.now }) },
      LocalWindowInfo provides rig.window,
      LocalPanelShowing provides rig.panel,
    ) { content() }
  }
  // Placed: the start delay counts from here on the test's clock.
  mainClock.advanceTimeByFrame()
}

/**
 * How many times Compose has changed a composition, of all that run now: the same number after some ticks says that
 * no part of the surface recomposed, not the row, not the ring, not a part between them.
 */
internal fun compositionChanges(): Long = androidx.compose.runtime.Recomposer.runningRecomposers.value.sumOf { it.changeCount }

/** Whether a composition that runs now waits for a frame: an animation, or a change still to be composed. */
internal fun framesAsked(): Boolean = androidx.compose.runtime.Recomposer.runningRecomposers.value.any { it.hasPendingWork }

/** Moves the test's clock and the composition's by [ms]. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.passMs(rig: MotionRig, ms: Long) {
  rig.now += ms
  mainClock.advanceTimeBy(ms)
}

/** Moves the test's clock so that the next tick writes a phase of [ms] past a whole [cycle], and lets that tick come. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.phaseTo(rig: MotionRig, ms: Long, cycle: Int = KitMotion.SPIN_MS) {
  rig.now += Math.floorMod(ms - rig.motion.phaseNow(), cycle.toLong())
  nextTick(rig.motion)
}

/** Lets the tick that [motion] waits for come, however long that is, and the frame after it. The clock of the marks stands still. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.nextTick(motion: LiveMotion) {
  val before = motion.ticks
  var frames = 0
  while (motion.running && motion.ticks == before && frames++ < 80) mainClock.advanceTimeByFrame()
  mainClock.advanceTimeByFrame()
}

/** Lets the gates settle: a start, then a subscription, each take a frame. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.motionFrames(n: Int = 4) {
  repeat(n) { mainClock.advanceTimeByFrame() }
}

/** The pixels of the node [tag]. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.pixelsOf(tag: String): PixelMap = onNodeWithTag(tag).captureToImage().toPixelMap()

/** How far two colours are apart, over the three channels. */
internal fun Color.apart(other: Color): Float = abs(red - other.red) + abs(green - other.green) + abs(blue - other.blue)

/**
 * Where the gap of a ring of [size] is, whose top left corner is at ([left], [top]) of these pixels and whose ink is
 * [ink]: `top`, `right`, `bottom` or `left`; `closed` when the ink is at all four places.
 */
internal fun PixelMap.gapAt(ink: Color, size: Int = 16, left: Int = 0, top: Int = 0): String {
  fun inked(x: Int, y: Int) = this[left + x, top + y].let { it.alpha > 0.6f && it.apart(ink) < 0.35f }
  val open = listOf(
    "top" to inked(size / 2, 0), "right" to inked(size - 1, size / 2), "bottom" to inked(size / 2, size - 1), "left" to inked(0, size / 2),
  ).filter { !it.second }.map { it.first }
  return if (open.isEmpty()) "closed" else open.joinToString("+")
}
