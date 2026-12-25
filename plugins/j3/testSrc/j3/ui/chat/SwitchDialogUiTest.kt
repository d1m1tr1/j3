package j3.ui.chat

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.permissions.PermissionMode
import j3.sessions.SwitchSeen
import j3.sessions.SwitchSent
import j3.threads.AgentIdentity
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.runJ3ComposeUiTest
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class SwitchDialogUiTest {
  companion object {
    @BeforeAll
    @JvmStatic
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private val seen = SwitchSeen(0, AgentIdentity("codex"), PermissionMode.SUPERVISED, null, emptyMap(), SwitchSent(true, false, false, false, false))
  private val question = SwitchQuestion("codex", "Codex", SwitchStops(true, 2, listOf("npm run dev"), null), "1 background command: x. j3 cannot stop it.", "The conversation goes.", "The commands.", "Auto becomes Supervised.", seen)

  private fun ComposeUiTest.show(answers: MutableList<String>, narrow: Boolean = false, held: () -> Boolean = { false }) {
    val kit = kitValues(KitMode.Light)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.width((if (narrow) 320 else 440).dp).testTag("question")) {
            SwitchQuestionView(question, pressed = false, narrow = narrow, held = held, onCancel = { answers += "cancel" }, onSwitch = { answers += "switch" })
          }
        }
      }
    }
    waitForIdle()
  }

  @Test
  fun `Cancel has the focus, and Enter and Esc cancel`() = runJ3ComposeUiTest {
    val answers = ArrayList<String>()
    show(answers)
    onNodeWithContentDescription("Cancel").assertIsFocused()
    onNodeWithTag("question").performKeyInput { pressKey(Key.Enter) }
    onNodeWithTag("question").performKeyInput { pressKey(Key.Escape) }
    runOnIdle { assertEquals(listOf("cancel", "cancel"), answers) }
  }

  @Test
  fun `Tab, then Enter or Space, switches`() = runJ3ComposeUiTest {
    val answers = ArrayList<String>()
    show(answers)
    val root = onNodeWithTag("question")
    root.performKeyInput { pressKey(Key.Tab) }
    onNodeWithContentDescription("Switch").assertIsFocused()
    root.performKeyInput { pressKey(Key.Enter) }
    root.performKeyInput { pressKey(Key.Spacebar) }
    root.performKeyInput { pressKey(Key.Tab); pressKey(Key.Enter) }
    runOnIdle { assertEquals(listOf("switch", "switch", "cancel"), answers) }
  }

  @Test
  fun `the Enter that made the pick does nothing, held down or let go, and the next one counts`() = runJ3ComposeUiTest {
    val answers = ArrayList<String>()
    var held = true
    show(answers, held = { held })
    val root = onNodeWithTag("question")
    // Its repeats come here, and then its release, also when the user moved the focus with it down.
    root.performKeyInput { keyDown(Key.Enter); advanceEventTime(2_000) }
    root.performKeyInput { pressKey(Key.Tab) }
    // Another key that is let go does not free it.
    root.performKeyInput { pressKey(Key.Spacebar) }
    root.performKeyInput { keyUp(Key.Enter) }
    root.performKeyInput { keyDown(Key.Enter) }
    held = false
    root.performKeyInput { keyUp(Key.Enter) }
    runOnIdle { assertEquals(emptyList<String>(), answers) }
    root.performKeyInput { pressKey(Key.Enter) }
    runOnIdle { assertEquals(listOf("switch"), answers) }
  }

  @Test
  fun `a pick key that was let go before the window came does not swallow the first Enter`() = runJ3ComposeUiTest {
    val answers = ArrayList<String>()
    var held = true
    show(answers, held = { held })
    held = false
    onNodeWithTag("question").performKeyInput { pressKey(Key.Enter) }
    runOnIdle { assertEquals(listOf("cancel"), answers) }
  }

  @Test
  fun `a held Enter presses once, on its way up`() = runJ3ComposeUiTest {
    val answers = ArrayList<String>()
    show(answers)
    val root = onNodeWithTag("question")
    root.performKeyInput { keyDown(Key.Enter); advanceEventTime(2_000) }
    runOnIdle { assertEquals(emptyList<String>(), answers) }
    root.performKeyInput { keyUp(Key.Enter) }
    runOnIdle { assertEquals(listOf("cancel"), answers) }
  }

  @Test
  fun `a question that is higher than the screen scrolls, and its buttons stay`() = runJ3ComposeUiTest {
    val kit = kitValues(KitMode.Light)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.width(320.dp).testTag("question")) {
            SwitchQuestionView(question, pressed = false, narrow = true, maxHeight = 200, onCancel = {}, onSwitch = {})
          }
        }
      }
    }
    val cancel = onNodeWithContentDescription("Cancel").getBoundsInRoot()
    assertTrue(cancel.bottom <= 200.dp && cancel.bottom - cancel.top == kit.size.controlH.dp, cancel.toString())
  }

  @Test
  fun `at 320 the names stand above the text, what stops is one sentence, and a click works`() = runJ3ComposeUiTest {
    val answers = ArrayList<String>()
    show(answers, narrow = true)
    val name = onNodeWithText("Sent").getBoundsInRoot()
    val words = onNodeWithText("The conversation goes.").getBoundsInRoot()
    assertTrue(words.top >= name.bottom && words.left == name.left, "$name $words")
    onNodeWithText("The reply, 2 subagents and 1 background command").assertExists()
    onNodeWithContentDescription("Switch").performClick()
    runOnIdle { assertEquals(listOf("switch"), answers) }
  }
}
