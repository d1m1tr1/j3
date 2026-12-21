package j3.settings

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import j3.ui.MotionSignalsSource
import j3.ui.MotionSystem
import j3.ui.kit.KitMode
import j3.ui.kit.KitRing
import j3.ui.kit.LocalMotion
import j3.ui.kit.MotionEnv
import j3.ui.kit.MotionRig
import j3.ui.kit.MotionSetting
import j3.ui.kit.RingKind
import j3.ui.kit.SystemSignals
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitColors
import j3.ui.kit.motionFrames
import j3.ui.kit.motionSurface
import j3.ui.kit.passMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** Settings › Appearance › Motion (#74 Task 9, board M5). */
@OptIn(ExperimentalTestApi::class)
class AppearanceMotionUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun timers() = awaitSwingTimers()

  private val asked = androidx.compose.runtime.mutableIntStateOf(0)

  private class Signals(private val now: SystemSignals) : MotionSignalsSource {
    override fun read(): SystemSignals = now
    override fun watch(onChange: () -> Unit): AutoCloseable = AutoCloseable {}
  }

  /** The card beside a ring that runs, under a system that says [signals]; the card writes the setting the policy reads. */
  private fun ComposeUiTest.card(signals: SystemSignals, test: ComposeUiTest.(rig: MotionRig, setting: MutableStateFlow<MotionSetting>) -> Unit) {
    val rig = MotionRig()
    val setting = MutableStateFlow(SettingsValues().motion)
    val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    val system = MotionSystem(Signals(signals), setting, scope)
    try {
      motionSurface(rig, KitMode.Light) {
        val allowed = system.allowed.collectAsState()
        val chosen by setting.collectAsState()
        CompositionLocalProvider(LocalMotion provides androidx.compose.runtime.remember { MotionEnv(rig.motion, allowed, { rig.now }) }) {
          Column(Modifier.width(620.dp)) {
            Box(Modifier.size(10.dp).testTag("before").focusable())
            MotionContent(chosen, asked.intValue) { setting.value = it }
            Box(Modifier.size(10.dp).testTag("after").focusable())
            KitRing(RingKind.Live, kitColors(dark = false).success, 16, turning = true)
          }
        }
      }
      passMs(rig, 400)
      motionFrames()
      test(rig, setting)
    }
    finally {
      system.close()
      scope.cancel()
    }
  }

  @Test
  fun `Appearance shows Motion with System chosen at first, in the board's words`() = runComposeUiTest {
    card(SystemSignals(reduceMotion = false, simplifiedUi = false)) { rig, _ ->
      onNodeWithText("Motion").assertExists()
      onNodeWithText("System follows macOS Reduce motion. Off keeps every ring and dot still.").assertExists()
      onNodeWithText("System").assertIsSelected()
      onNodeWithText("On").assertIsNotSelected()
      onNodeWithText("Off").assertIsNotSelected()
      assertEquals(1, rig.motion.subscribers)
    }
  }

  @Test
  fun `choosing Off stops every mark at once`() = runComposeUiTest {
    card(SystemSignals(reduceMotion = false, simplifiedUi = false)) { rig, setting ->
      onNodeWithText("Off").performClick()
      mainClock.advanceTimeByFrame()
      assertEquals(MotionSetting.OFF, setting.value)
      assertEquals(0, rig.motion.subscribers, "in the next frame")
      assertEquals(false, rig.motion.running)
      val ticks = rig.motion.ticks
      passMs(rig, 1_000)
      assertEquals(ticks, rig.motion.ticks)
    }
  }

  @Test
  fun `choosing On moves marks under Reduce motion`() = runComposeUiTest {
    card(SystemSignals(reduceMotion = true, simplifiedUi = true)) { rig, setting ->
      assertEquals(0, rig.motion.subscribers, "System follows macOS")
      onNodeWithText("On").performClick()
      motionFrames()
      assertEquals(MotionSetting.ON, setting.value)
      assertEquals(1, rig.motion.subscribers)
    }
  }

  @Test
  fun `the control is one Tab stop, says Motion, and Left and Right choose`() = runComposeUiTest {
    card(SystemSignals(reduceMotion = false, simplifiedUi = false)) { _, setting ->
      val control = onNodeWithContentDescription("Motion")
      val before = onNodeWithTag("before")
      val after = onNodeWithTag("after")
      before.requestFocus()
      before.performKeyInput { pressKey(Key.Tab) }
      motionFrames(2)
      control.assertIsFocused()
      control.performKeyInput { pressKey(Key.Tab) }
      motionFrames(2)
      after.assertIsFocused()
      after.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
      motionFrames(2)
      control.assertIsFocused()
      control.performKeyInput { pressKey(Key.DirectionRight) }
      motionFrames(2)
      assertEquals(MotionSetting.ON, setting.value)
      control.performKeyInput { pressKey(Key.DirectionRight) }
      motionFrames(2)
      assertEquals(MotionSetting.OFF, setting.value)
      control.performKeyInput { pressKey(Key.DirectionLeft) }
      motionFrames(2)
      assertEquals(MotionSetting.ON, setting.value)
      control.assertIsFocused()
    }
  }

  @Test
  fun `Codex on 21f65944bd03 - the palette's way to the setting puts the keyboard on the control, each time`() = runComposeUiTest {
    card(SystemSignals(reduceMotion = false, simplifiedUi = false)) { _, _ ->
      repeat(2) {
        onNodeWithTag("before").requestFocus()
        asked.intValue++
        motionFrames(2)
        onNodeWithContentDescription("Motion").assertIsFocused()
      }
    }
  }

  @Test
  fun `Codex on 21f65944bd03 - the hosts give way so that the platform's form keeps three rows`() {
    // A page of 330 (the window at its least height of 460) at 13, and at 18 with a card whose words wrap.
    assertEquals(200, hostsHeight(page = 0, motion = 84, row = 40), "not laid out yet")
    assertEquals(200, hostsHeight(page = 800, motion = 84, row = 40))
    assertEquals(126, hostsHeight(page = 330, motion = 84, row = 40))
    assertEquals(56, hostsHeight(page = 330, motion = 130, row = 48))
    assertEquals(48, hostsHeight(page = 250, motion = 130, row = 48), "one row at least")
  }
}
