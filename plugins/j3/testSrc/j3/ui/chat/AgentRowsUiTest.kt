package j3.ui.chat

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.agents.AgentState
import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.settings.AgentCheck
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

/** The agent rows of the picker in a thread with messages (board `SwitchAgent`, S1). */
@OptIn(ExperimentalTestApi::class)
class AgentRowsUiTest {
  companion object {
    @BeforeAll
    @JvmStatic
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private val why = "Codex has no Plan mode. Leave Plan to switch."
  private val checks = mapOf("claude" to true, "codex" to true, "opencode" to false).mapValues { (_, signed) -> AgentCheck.Known(AgentState(true, "1", signed, "")) as AgentCheck }

  private fun ComposeUiTest.show(picks: MutableList<String>, refused: Map<String, String> = emptyMap(), hidden: Set<String> = emptySet(), chosen: String = "claude") {
    val kit = kitValues(KitMode.Light)
    val state = ChatState(
      "Thread", emptyList(), emptyList(), running = false, canSend = true, models = listOf(ModelChoice("opus", "Opus 5.5"), ModelChoice("sonnet", "Sonnet 4.6")), modelId = "opus",
      agentName = if (chosen == "claude") "Claude Code" else chosen, permissionMode = PermissionMode.PLAN, permissionModes = listOf(PermissionMode.PLAN), efforts = listOf(ModelChoice("low", "Low"), ModelChoice("high", "High")), effortId = "low",
      newThread = NewThreadChoices(emptyList(), null, false, false, emptyList(), null, listOf("claude" to "Claude Code", "codex" to "Codex", "opencode" to "OpenCode"), chosen, locked = true),
      refusedAgents = refused,
    )
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.height(700.dp).testTag("picker")) {
            PickerSections(state, checks, hidden = hidden, onAgent = { picks += "agent $it" }, onModel = { picks += "model $it" }, onEffort = { picks += "effort $it" }, onSetUp = { picks += "settings" })
          }
        }
      }
    }
    waitForIdle()
  }

  @Test
  fun `a thread with messages lists the agents that are ready, and More agents with its hint`() = runComposeUiTest {
    val picks = ArrayList<String>()
    show(picks)
    onNodeWithText("The agent cannot be changed after the first message.").assertDoesNotExist()
    onNodeWithText("OpenCode").assertDoesNotExist()
    onNodeWithText("1 needs sign-in").assertExists()
    onNodeWithContentDescription("Claude Code, chosen").assertIsSelected()
    onNodeWithText("Codex", useUnmergedTree = true).performClick()
    onNodeWithText("More agents…").performClick()
    runOnIdle { assertEquals(listOf("agent codex", "settings"), picks) }
  }

  @Test
  fun `an agent hidden in Settings is not listed, the current one always is`() = runComposeUiTest {
    show(ArrayList(), hidden = setOf("claude", "codex"))
    onNodeWithText("Codex").assertDoesNotExist()
    onNodeWithText("Claude Code").assertExists()
  }

  @Test
  fun `the agent of the thread is listed also when it is gone from Settings`() = runComposeUiTest {
    show(ArrayList(), chosen = "custom:old")
    onNodeWithContentDescription("custom:old, chosen").assertIsSelected()
    onNodeWithText("Claude Code").assertExists()
  }

  @Test
  fun `a refused row says why, takes the keyboard, and Enter, Space and a click do nothing`() = runComposeUiTest {
    val picks = ArrayList<String>()
    show(picks, refused = mapOf("codex" to why))
    val row = onNodeWithContentDescription("Codex. $why")
    row.assertIsNotEnabled()
    onNodeWithText(why, useUnmergedTree = true).assertExists()
    row.performClick()
    val picker = onNodeWithTag("picker")
    picker.performKeyInput { pressKey(Key.DirectionUp); pressKey(Key.DirectionUp) }
    row.assertIsFocused()
    picker.performKeyInput { pressKey(Key.Enter); pressKey(Key.Spacebar) }
    runOnIdle { assertEquals(emptyList<String>(), picks) }
  }

  @Test
  fun `the arrow keys go through agents, models and efforts, also from the search field`() = runComposeUiTest {
    val picks = ArrayList<String>()
    show(picks)
    val picker = onNodeWithTag("picker")
    onNode(hasSetTextAction()).assertIsFocused()
    // Up: More agents…, Codex, Claude Code.
    picker.performKeyInput { repeat(2) { pressKey(Key.DirectionUp) }; pressKey(Key.Enter) }
    runOnIdle { assertEquals(listOf("agent codex"), picks) }
    // The chosen row takes the focus and does nothing.
    picker.performKeyInput { pressKey(Key.DirectionUp); pressKey(Key.Enter) }
    runOnIdle { assertEquals(1, picks.size) }
    // Down again: Codex, More agents…, the field, Opus, Sonnet.
    picker.performKeyInput { repeat(5) { pressKey(Key.DirectionDown) }; pressKey(Key.Enter) }
    runOnIdle { assertEquals("model sonnet", picks.last()) }
    picker.performKeyInput { repeat(2) { pressKey(Key.DirectionDown) }; pressKey(Key.Enter) }
    runOnIdle { assertEquals("effort high", picks.last()) }
  }

  @Test
  fun `the typed ID works beside the agent rows`() = runComposeUiTest {
    val picks = ArrayList<String>()
    show(picks)
    onNode(hasSetTextAction()).performTextInput("claude-opus-5-6")
    onNodeWithTag("picker").performKeyInput { pressKey(Key.Enter) }
    runOnIdle { assertEquals(listOf("model claude-opus-5-6"), picks) }
    onNodeWithText("Codex", useUnmergedTree = true).assertExists()
  }

  @Test
  fun `a row is at least 24 high, and one with a reason grows`() = runComposeUiTest {
    show(ArrayList(), refused = mapOf("codex" to why))
    fun height(said: String) = onNodeWithContentDescription(said).getBoundsInRoot().let { it.bottom - it.top }
    assertEquals(true, height("Claude Code, chosen") >= 24.dp)
    assertEquals(true, height("Codex. $why") > 36.dp)
  }
}
