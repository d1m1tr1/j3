package j3.ui.kit

import j3.ui.QUIET_CONTRAST
import j3.ui.contrast
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KitMotionTest {
  @Test
  fun `the ring turns once per 1000 ms, linear`() {
    assertEquals(listOf(0f, 90f, 180f, 270f, 0f), listOf(0L, 250L, 500L, 750L, 1000L).map { spinAngle(it) })
    assertEquals(36f, spinAngle(2100), 0.001f)
  }

  @Test
  fun `the pulse holds at 1 for 800 ms, eases to 0_8 by 1200, holds to 1600 and is back at 2000`() {
    for (ms in listOf(0L, 400L, 800L)) assertEquals(1f, pulseAlpha(ms), 0.0001f, "at $ms ms")
    for (ms in listOf(1200L, 1400L, 1600L)) assertEquals(0.8f, pulseAlpha(ms), 0.0001f, "at $ms ms")
    assertEquals(1f, pulseAlpha(2000), 0.0001f)
    assertTrue(pulseAlpha(900) < 1f && pulseAlpha(900) > 0.9f, "it eases in: ${pulseAlpha(900)}")
  }

  @Test
  fun `the pulse is 0_9 halfway down and halfway back`() {
    assertEquals(0.9f, pulseAlpha(1000), 0.0001f)
    assertEquals(0.9f, pulseAlpha(1800), 0.0001f)
  }

  @Test
  fun `the pulse eases quadratically in and out between its knots, as the board's pulse_at`() {
    // A quarter and three quarters of the way down and back: 2x² and 1 - (2 - 2x)² / 2 at x = 0.25 and 0.75.
    assertEquals(0.975f, pulseAlpha(900), 0.0001f)
    assertEquals(0.825f, pulseAlpha(1100), 0.0001f)
    assertEquals(0.825f, pulseAlpha(1700), 0.0001f)
    assertEquals(0.975f, pulseAlpha(1900), 0.0001f)
  }

  @Test
  fun `the pulse never goes under 0_8 nor over 1`() {
    for (ms in 0L..4000L) {
      val a = pulseAlpha(ms)
      assertTrue(a in KitMotion.PULSE_LOW..1f, "at $ms ms: $a")
    }
  }

  @Test
  fun `the pulse knots are the board's`() {
    assertEquals(listOf(0f to 1f, 0.4f to 1f, 0.6f to 0.8f, 0.8f to 0.8f, 1f to 1f), KitMotion.PULSE)
    assertEquals(listOf(1000, 2000, 300, 150), listOf(KitMotion.SPIN_MS, KitMotion.PULSE_MS, KitMotion.START_DELAY_MS, KitMotion.SETTLE_MS))
  }

  @Test
  fun `the success dot at 0_8 keeps 3 to 1 on the island, the control, the selection and the sunken ground in j3 Light and j3 Dark`() {
    val grounds = listOf(KitColor.SurfaceIsland, KitColor.SurfaceControl, KitColor.Selection, KitColor.SurfaceSunken)
    for (dark in listOf(false, true)) for (ground in grounds) {
      val under = ground.of(dark)
      val blend = blend(KitColor.Success.of(dark), under, KitMotion.PULSE_LOW)
      val ratio = contrast(blend, under)
      assertTrue(ratio >= QUIET_CONTRAST, "${if (dark) "dark" else "light"} $ground: $ratio")
    }
  }

  @Test
  fun `a tick is 33 ms`() {
    assertEquals(33, KitMotion.TICK_MS)
  }

  @Test
  fun `the settle eases out`() {
    assertEquals(0f, settleEasing.transform(0f), 0.001f)
    assertEquals(1f, settleEasing.transform(1f), 0.001f)
    assertTrue(settleEasing.transform(0.5f) > 0.5f, "ease-out is past half at half time")
    // The points of the cubic Bézier (0, 0, 0.58, 1) at a quarter and three quarters of its time.
    assertEquals(0.3781f, settleEasing.transform(0.25f), 0.001f)
    assertEquals(0.9065f, settleEasing.transform(0.75f), 0.001f)
    assertTrue(settleEasing.transform(0.25f) > androidx.compose.animation.core.FastOutSlowInEasing.transform(0.25f), "it starts fast: no ease in")
  }

  private fun blend(fg: Int, bg: Int, alpha: Float): Int {
    fun ch(shift: Int) = Math.round(alpha * (fg shr shift and 0xFF) + (1 - alpha) * (bg shr shift and 0xFF))
    return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
  }
}
