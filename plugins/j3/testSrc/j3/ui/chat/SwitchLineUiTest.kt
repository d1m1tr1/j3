package j3.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.threads.HandoverState
import j3.threads.SentHandover
import j3.threads.TranscriptItem
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class SwitchLineUiTest {
  companion object {
    @BeforeAll
    @JvmStatic
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private val sent = SentHandover(1, "a", "codex", "Codex", "OpenAI", "[j3: the conversation so far]\n\n> User: **bold** and https://example.test/x", HandoverState.TAKEN)

  private fun ComposeUiTest.show(width: Int, content: @androidx.compose.runtime.Composable () -> Unit) {
    val kit = kitValues(KitMode.Light)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) { Column(Modifier.width(width.dp)) { content() } }
      }
    }
    waitForIdle()
  }

  private fun state(said: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, said)

  @Test
  fun `Show opens the very text, as it was sent, and Hide closes it`() {
    for (width in listOf(624, 296)) runComposeUiTest {
      show(width) {
        var open by remember { mutableStateOf(false) }
        SwitchLineView(sent, open) { open = !open }
      }
      onNodeWithText("Codex continues from here").assertExists()
      onNodeWithText(sent.text).assertDoesNotExist()
      onNodeWithText("Show what was sent").assert(state("Closed")).performClick()
      waitForIdle()
      // Every character of it, with its Markdown and its address as plain words.
      val text = onNodeWithText(sent.text).getBoundsInRoot()
      assertTrue(text.right <= width.dp, "$text")
      onNodeWithText("Sent to OpenAI with your message · ${sent.text.length} characters").assertExists()
      onNodeWithContentDescription("Copy", substring = true).assertExists()
      onNodeWithText("Hide what was sent").assert(state("Open")).performClick()
      waitForIdle()
      onNodeWithText(sent.text).assertDoesNotExist()
    }
  }

  @Test
  fun `a screen reader hears the agent before the head of its turn`() = runComposeUiTest {
    val step = TranscriptItem.ToolCall("t1-c", "ls", "execute", j3.agents.ToolStatus.DONE, null, null)
    show(624) {
      WorkLogView(ChatBlock.Activity("a", listOf(step), false, seconds = 72, agent = TurnAgent("claude", "Claude Code")), false, {}, null, null, HashMap(), {}) {}
      TurnHeadView(TurnAgent("codex", "Codex"))
    }
    onNodeWithContentDescription("Claude Code. Worked for 1m 12s · 1 step", substring = true).assertExists()
    onNodeWithContentDescription("Codex").assertExists()
    // Said once.
    onNodeWithText("Codex").assertDoesNotExist()
  }
}
