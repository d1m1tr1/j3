package j3.ui.kit

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MotionPolicyTest {
  private val calm = SystemSignals(reduceMotion = false, simplifiedUi = false)

  @Test
  fun `System moves when nothing asks it to stop`() {
    assertTrue(motionAllowed(MotionSetting.SYSTEM, calm))
  }

  @Test
  fun `System stops with Reduce motion`() {
    assertFalse(motionAllowed(MotionSetting.SYSTEM, calm.copy(reduceMotion = true)))
  }

  @Test
  fun `System stops in power save or a remote session`() {
    assertFalse(motionAllowed(MotionSetting.SYSTEM, calm.copy(simplifiedUi = true)))
  }

  @Test
  fun `On moves under Reduce motion, power save and a remote session`() {
    for (signals in listOf(calm, calm.copy(reduceMotion = true), calm.copy(simplifiedUi = true), SystemSignals(true, true))) {
      assertTrue(motionAllowed(MotionSetting.ON, signals), "$signals")
    }
  }

  @Test
  fun `Off never moves`() {
    for (signals in listOf(calm, calm.copy(reduceMotion = true), calm.copy(simplifiedUi = true), SystemSignals(true, true))) {
      assertFalse(motionAllowed(MotionSetting.OFF, signals), "$signals")
    }
  }
}
