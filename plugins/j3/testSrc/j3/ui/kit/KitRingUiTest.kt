package j3.ui.kit

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import j3.ui.RowFact
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The turning ring of the kit and of the NOW step (#74 Task 5, board M1, M2 and M4). */
@OptIn(ExperimentalTestApi::class)
class KitRingUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun timers() = awaitSwingTimers()

  private val colors = kitColors(dark = true)

  /** The ring of a NOW step of 400 × 32: its corner at `s2`, in the middle of the height. */
  private fun ComposeUiTest.stepGap(ink: androidx.compose.ui.graphics.Color = colors.success): String = pixelsOf("step").gapAt(ink, 16, 8, 8)

  @Composable
  private fun Step(tone: RowFact) = NowStep("Build", "12s", live = tone == RowFact.LIVE, tone = tone, modifier = Modifier.width(400.dp).testTag("step"))

  @Test
  fun `a running step's ring turns and its row does not recompose`() = runComposeUiTest {
    val rig = MotionRig()
    motionSurface(rig) { Step(RowFact.LIVE) }
    passMs(rig, 200)
    assertEquals(0, rig.motion.subscribers, "still for 300 ms")
    passMs(rig, 200)
    assertEquals(1, rig.motion.subscribers)
    val before = compositionChanges()
    val seen = (0..3).map { phaseTo(rig, it * 250L); stepGap() }
    assertEquals(listOf("top", "right", "bottom", "left"), seen)
    assertEquals(before, compositionChanges(), "no part of the row recomposed")
    // The count does see a recomposition: the freeze is one.
    onNodeWithTag("step").performMouseInput { moveTo(center) }
    motionFrames()
    assertTrue(compositionChanges() > before)
  }

  @Test
  fun `a running step under the pointer or with the focus is still`() = runComposeUiTest {
    val rig = MotionRig()
    motionSurface(rig) { NowStep("Build", "12s", live = true, modifier = Modifier.width(400.dp).testTag("step"), onClick = {}) }
    passMs(rig, 400)
    phaseTo(rig, 250)
    assertEquals("right", stepGap())
    onNodeWithTag("step").performMouseInput { moveTo(center) }
    motionFrames()
    assertEquals(0, rig.motion.subscribers)
    assertEquals("top", stepGap())
    onNodeWithTag("step").performMouseInput { exit() }
    motionFrames()
    assertEquals(1, rig.motion.subscribers, "it goes on when the pointer leaves")
    onNodeWithTag("step").requestFocus()
    motionFrames()
    assertEquals(0, rig.motion.subscribers)
    assertEquals("top", stepGap())
  }

  @Test
  fun `an asking step has a 4 px warning dot in its ring and never subscribes`() = runComposeUiTest {
    val rig = MotionRig()
    motionSurface(rig) { Step(RowFact.ASK) }
    passMs(rig, 2000)
    assertEquals(0, rig.motion.subscribers)
    assertEquals(0L, rig.motion.ticks)
    assertEquals("top", stepGap(colors.warning))
    val map = pixelsOf("step")
    // The ring's middle is at (16, 16): the dot covers the 2 × 2 round it, and not the px 3 away.
    for (x in 15..16) for (y in 15..16) assertTrue(map[x, y].apart(colors.warning) < 0.1f, "$x $y ${map[x, y]}")
    assertTrue(map[19, 16].apart(colors.warning) > 0.5f)
    assertTrue(map[16, 12].apart(colors.warning) > 0.5f)
  }

  @Test
  fun `the gap closes and the ring goes to inkMuted in 150 ms when the step ends`() = runComposeUiTest {
    val rig = MotionRig()
    var tone by mutableStateOf(RowFact.LIVE)
    motionSurface(rig) { Step(tone) }
    passMs(rig, 400)
    phaseTo(rig, 0)
    assertEquals("top", stepGap())
    tone = RowFact.QUIET
    motionFrames(2)
    assertEquals(0, rig.motion.subscribers)
    mainClock.advanceTimeBy(KitMotion.SETTLE_MS + 32L)
    assertEquals("closed", stepGap(colors.inkMuted))
  }

  /** The ring alone at 16: how much ink it has, in px, and the ink of its bottom. */
  private fun ComposeUiTest.ink(): Pair<Float, androidx.compose.ui.graphics.Color> = pixelsOf("ring").let { map ->
    var sum = 0f
    for (y in 0 until map.height) for (x in 0 until map.width) sum += map[x, y].alpha
    sum to map[8, 15]
  }

  @Test
  fun `while it settles the gap narrows and the ink is between the two`() = runComposeUiTest {
    val rig = MotionRig()
    var live by mutableStateOf(true)
    motionSurface(rig) {
      Box(Modifier.testTag("ring")) { KitRing(if (live) RingKind.Live else RingKind.Closed, if (live) colors.success else colors.inkMuted, 16, turning = live) }
    }
    passMs(rig, 400)
    phaseTo(rig, 0)
    val (open, green) = ink()
    live = false
    motionFrames(4)
    val (mid, blend) = ink()
    mainClock.advanceTimeBy(KitMotion.SETTLE_MS + 32L)
    val (closed, muted) = ink()
    assertTrue(open + 1 < mid && mid + 1 < closed, "$open $mid $closed")
    assertTrue(green.apart(colors.success) < 0.02f && muted.apart(colors.inkMuted) < 0.02f)
    assertTrue(blend.apart(green) > 0.02f && blend.apart(muted) > 0.02f, "$green $blend $muted")
  }

  @Test
  fun `Codex on eee8fec946f8 - a settled ring asks for no frame when its window comes back, and the pointer or the focus ends a settle`() = runComposeUiTest {
    val rig = MotionRig()
    var live by mutableStateOf(true)
    var frozen by mutableStateOf(false)
    motionSurface(rig) {
      Box(Modifier.testTag("ring")) { KitRing(if (live) RingKind.Live else RingKind.Closed, colors.success, 16, turning = live, frozen = frozen) }
    }
    passMs(rig, 400)
    phaseTo(rig, 500)
    live = false
    motionFrames(2)
    assertTrue(pixelsOf("ring").gapAt(colors.success) != "closed", "it settles")
    frozen = true
    mainClock.advanceTimeByFrame()
    assertEquals("closed", pixelsOf("ring").gapAt(colors.success), "the pointer stands it at its end")
    frozen = false
    motionFrames()
    assertEquals("closed", pixelsOf("ring").gapAt(colors.success))
    rig.window.focusedState = false
    motionFrames()
    rig.window.focusedState = true
    motionFrames(2)
    assertFalse(framesAsked(), "nothing moves, nothing asks for a frame")
    // The question does see a settle.
    live = true
    motionFrames(2)
    live = false
    motionFrames(2)
    assertTrue(framesAsked())
  }

  @Test
  fun `under Off, in a window behind and in a hidden panel the step closes at once`() {
    for (close in listOf<(MotionRig) -> Unit>({ it.allowed.value = false }, { it.window.focusedState = false }, { it.panel.value = false })) runComposeUiTest {
      val rig = MotionRig()
      var tone by mutableStateOf(RowFact.LIVE)
      motionSurface(rig) { Step(tone) }
      passMs(rig, 400)
      close(rig)
      motionFrames()
      tone = RowFact.QUIET
      mainClock.advanceTimeByFrame()
      assertEquals("closed", stepGap(colors.inkMuted))
    }
  }

  @Test
  fun `a step that ends at 90, 180 or 270 degrees turns to upright by the shorter way while its gap closes`() {
    assertEquals(45f, settleAngle(90f, 0.5f))
    assertEquals(90f, settleAngle(180f, 0.5f), "half a turn goes back, as on the board")
    assertEquals(315f, settleAngle(270f, 0.5f))
    for (from in listOf(0f, 90f, 180f, 270f)) assertEquals(0f, settleAngle(from, 1f) % 360f)
    for ((ms, side) in listOf(250L to "right", 500L to "bottom", 750L to "left")) runComposeUiTest {
      val rig = MotionRig()
      var kind by mutableStateOf(RingKind.Live)
      motionSurface(rig) { Box(Modifier.testTag("ring")) { KitRing(kind, colors.success, 16, turning = kind == RingKind.Live) } }
      passMs(rig, 400)
      phaseTo(rig, ms)
      assertEquals(side, pixelsOf("ring").gapAt(colors.success))
      kind = RingKind.Closed
      mainClock.advanceTimeByFrame()
      // The first frame of the settle is where the ring stood: no jump.
      assertEquals(side, pixelsOf("ring").gapAt(colors.success))
      mainClock.advanceTimeBy(KitMotion.SETTLE_MS + 32L)
      assertEquals("closed", pixelsOf("ring").gapAt(colors.success))
    }
  }

  @Test
  fun `a 200 ms step never moved and closes in place`() = runComposeUiTest {
    val rig = MotionRig()
    var tone by mutableStateOf(RowFact.LIVE)
    motionSurface(rig) { Step(tone) }
    passMs(rig, 200)
    tone = RowFact.QUIET
    mainClock.advanceTimeByFrame()
    assertEquals("top", stepGap(colors.success), "the settle starts from the still ring")
    mainClock.advanceTimeBy(KitMotion.SETTLE_MS + 32L)
    assertEquals("closed", stepGap(colors.inkMuted))
    assertEquals(0L, rig.motion.ticks)
  }

  @Test
  fun `the policy changing during a settle snaps it, and a new live step in its place starts again`() = runComposeUiTest {
    val rig = MotionRig()
    var tone by mutableStateOf(RowFact.LIVE)
    motionSurface(rig) { Step(tone) }
    passMs(rig, 400)
    phaseTo(rig, 500)
    tone = RowFact.QUIET
    motionFrames(2)
    rig.allowed.value = false
    mainClock.advanceTimeByFrame()
    assertEquals("closed", stepGap(colors.inkMuted))
    rig.allowed.value = true
    motionFrames()
    assertEquals("closed", stepGap(colors.inkMuted), "a settle that was cut does not come back")
    tone = RowFact.LIVE
    mainClock.advanceTimeByFrame()
    assertEquals("top", stepGap())
    assertEquals(0, rig.motion.subscribers, "it waits 300 ms again")
    passMs(rig, 400)
    assertEquals(1, rig.motion.subscribers)
  }

  @Test
  fun `a running step that turns to asking or failed shows its still mark at once`() {
    for ((tone, ink, gap) in listOf(Triple(RowFact.ASK, colors.warning, "top"), Triple(RowFact.FAILED, colors.danger, "closed"))) runComposeUiTest {
      val rig = MotionRig()
      var now by mutableStateOf(RowFact.LIVE)
      motionSurface(rig) { Step(now) }
      passMs(rig, 400)
      phaseTo(rig, 500)
      now = tone
      mainClock.advanceTimeByFrame()
      assertEquals(gap, stepGap(ink))
      assertEquals(0, rig.motion.subscribers)
      assertFalse(rig.motion.running)
    }
  }

  @Test
  fun `a new item in a ring's place does not take the last one's settle`() = runComposeUiTest {
    val rig = MotionRig()
    var item by mutableStateOf("a" to RingKind.Live)
    motionSurface(rig) { Box(Modifier.testTag("ring")) { KitRing(item.second, colors.success, 16, turning = item.second == RingKind.Live, identity = item.first) } }
    passMs(rig, 400)
    phaseTo(rig, 500)
    item = "b" to RingKind.Closed
    mainClock.advanceTimeByFrame()
    assertEquals("closed", pixelsOf("ring").gapAt(colors.success))
  }

  @Test
  fun `the dashed circle turns, and a closed or failed ring never subscribes`() = runComposeUiTest {
    val rig = MotionRig()
    var kind by mutableStateOf(RingKind.Closed)
    motionSurface(rig) { Box(Modifier.testTag("ring")) { KitRing(kind, colors.inkMuted, 16, turning = true) } }
    passMs(rig, 1000)
    assertEquals(0, rig.motion.subscribers)
    kind = RingKind.Failed
    passMs(rig, 1000)
    assertEquals(0, rig.motion.subscribers)
    kind = RingKind.Dashed
    mainClock.advanceTimeByFrame()
    passMs(rig, 400)
    motionFrames()
    assertEquals(1, rig.motion.subscribers)
    fun drawn() = pixelsOf("ring").let { map -> (0 until map.height).flatMap { y -> (0 until map.width).map { x -> map[x, y] } } }
    val still = phaseTo(rig, 0).let { drawn() }
    phaseTo(rig, 40)
    assertTrue(drawn() != still, "its dashes move")
    phaseTo(rig, 0)
    assertEquals(still, drawn())
  }

  @Test
  fun `StatusDot with pulse dims with the phase, and without it never subscribes`() = runComposeUiTest {
    val rig = MotionRig()
    var pulse by mutableStateOf(true)
    motionSurface(rig) { Box(Modifier.testTag("dot")) { StatusDot(DotState.Working, pulse = pulse) } }
    passMs(rig, 400)
    motionFrames()
    fun alpha() = pixelsOf("dot")[4, 4].alpha
    phaseTo(rig, 400, KitMotion.PULSE_MS)
    assertEquals(1f, alpha(), 0.02f)
    phaseTo(rig, 1400, KitMotion.PULSE_MS)
    assertEquals(0.8f, alpha(), 0.02f)
    pulse = false
    motionFrames()
    mainClock.advanceTimeBy(200)
    assertEquals(0, rig.motion.subscribers)
    assertEquals(1f, alpha(), 0.02f)
  }

  @Test
  fun `only a Working dot pulses`() = runComposeUiTest {
    val rig = MotionRig()
    var state by mutableStateOf(DotState.Waiting)
    motionSurface(rig) { StatusDot(state, pulse = true) }
    for (still in listOf(DotState.Waiting, DotState.Failed, DotState.Idle)) {
      state = still
      passMs(rig, 1000)
      assertEquals(0, rig.motion.subscribers, "$still")
    }
    state = DotState.Working
    mainClock.advanceTimeByFrame()
    passMs(rig, 400)
    motionFrames()
    assertEquals(1, rig.motion.subscribers)
  }
}
