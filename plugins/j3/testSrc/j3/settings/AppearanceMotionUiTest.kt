package j3.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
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
            MotionContent(chosen) { setting.value = it }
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
      motionFrames(2)
      assertEquals(MotionSetting.OFF, setting.value)
      assertEquals(0, rig.motion.subscribers)
      assertEquals(false, rig.motion.running)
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
      onNodeWithText("System").performClick()
      motionFrames(2)
      val control = onNodeWithContentDescription("Motion")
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
}
