package j3.ui.chat

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** #81: a model ID that the agent does not list, typed in the picker's search field (board `SwitchAgent`, S1). */
@OptIn(ExperimentalTestApi::class)
class ModelIdRowUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  private val row = "Use \"claude-opus-5-6\". Not in the agent's list. The agent checks it when you choose it."
  private val models = listOf(ModelChoice("opus", "Opus 5.5"), ModelChoice("sonnet", "Sonnet 4.6"), ModelChoice("haiku", "Haiku 4.5"))

  private fun picker(test: ComposeUiTest.(picks: List<String>) -> Unit) = runComposeUiTest {
    val kit = kitValues(KitMode.Light, 13)
    val picks = mutableListOf<String>()
    setContent {
      // As the thread does: a pick that the agent took is the thread's model.
      var picked by remember { mutableStateOf("opus") }
      val state = ChatState(
        "Thread", emptyList(), emptyList(), running = false, canSend = true, models = withOwnModel(models, picked, gone = false), modelId = picked, agentName = "Claude Code",
        permissionMode = PermissionMode.SUPERVISED, permissionModes = listOf(PermissionMode.SUPERVISED), efforts = emptyList(), effortId = null,
      )
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit) {
          PickerSections(state, emptyMap(), onAgent = {}, onModel = { picks += it; picked = it }, onEffort = {}, onSetUp = {})
        }
      }
    }
    test(picks)
  }

  private fun ComposeUiTest.field() = onNode(hasSetTextAction())

  @Test
  fun `the row shows only when nothing in the list matches and the words can be an ID`() = picker {
    onNodeWithContentDescription("Search or type a model ID").assertIsFocused()
    field().performTextInput("opus")
    onAllNodesWithContentDescription("Use \"opus\"", substring = true).assertCountEquals(0)
    field().performTextReplacement("the new one")
    onNodeWithText("No model matches.").assertExists()
    onAllNodesWithContentDescription("Use ", substring = true).assertCountEquals(0)
    field().performTextReplacement(" claude-opus-5-6 ")
    onNodeWithContentDescription(row).assertHasClickAction()
    onNodeWithText("No model matches.").assertDoesNotExist()
  }

  @Test
  fun `Enter in the field uses the ID, and the list with its row comes back`() = picker { picks ->
    field().performTextInput("claude-opus-5-6")
    field().performKeyInput { pressKey(Key.Enter) }
    runOnIdle { assertEquals(listOf("claude-opus-5-6"), picks) }
    onNodeWithContentDescription(row).assertDoesNotExist()
    onNodeWithText("claude-opus-5-6").assertExists()
    onNodeWithText("Haiku 4.5").assertExists()
    // Nothing is typed: Enter picks nothing.
    field().performKeyInput { pressKey(Key.Enter) }
    runOnIdle { assertEquals(1, picks.size) }
  }

  @Test
  fun `a click uses the ID, and so does the keyboard on the row`() {
    picker { picks ->
      field().performTextInput("claude-opus-5-6")
      onNodeWithContentDescription(row).performClick()
      runOnIdle { assertEquals(listOf("claude-opus-5-6"), picks) }
    }
    picker { picks ->
      field().performTextInput("claude-opus-5-6")
      field().performKeyInput { pressKey(Key.Tab) }
      onNodeWithContentDescription(row).assertIsFocused().performKeyInput { pressKey(Key.Enter) }
      runOnIdle { assertEquals(listOf("claude-opus-5-6"), picks) }
    }
  }
}
