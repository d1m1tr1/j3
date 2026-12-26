package j3.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.threads.TranscriptItem
import j3.threads.VisitMessage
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

/** What the chat draws of a stay in the terminal (#30). */
@OptIn(ExperimentalTestApi::class)
class VisitViewUiTest {
  companion object {
    @BeforeAll
    @JvmStatic
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private fun ComposeUiTest.show(width: Int, content: @androidx.compose.runtime.Composable () -> Unit) {
    val kit = kitValues(KitMode.Light)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) { Column(Modifier.width(width.dp)) { content() } }
      }
    }
    waitForIdle()
  }

  // The words alone: the real drawing takes its colours from the running app.
  private val said: @androidx.compose.runtime.Composable (String) -> Unit = { androidx.compose.foundation.text.BasicText(it) }

  private fun state(said: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, said)

  private val visit = TranscriptItem.Visit("visit-v1", "claude", 60_000, 13 * 60_000, 3, 1, 2, listOf(
    VisitMessage(true, "Fix the tax line too."), VisitMessage(false, "The tax line now uses `Order.total`."),
  ))

  @Test
  fun `the line opens what was said there, and shows what changed`() {
    for (width in listOf(624, 296)) runJ3ComposeUiTest {
      val shown = ArrayList<TranscriptItem.Visit>()
      show(width) { VisitLineRow(visit, { shown += it }, said) }
      onNodeWithText("You went on in the terminal · 12 min · 3 files changed").assertExists()
      onNodeWithText("Fix the tax line too.").assertDoesNotExist()
      onNodeWithText("Show changes").performClick()
      assertEquals(listOf(visit), shown)
      onNodeWithText("Show 2 messages").assert(state("Closed")).performClick()
      waitForIdle()
      val asked = onNodeWithText("Fix the tax line too.").getBoundsInRoot()
      assertTrue(asked.right <= width.dp && asked.left > 18.dp, "$asked")
      onNodeWithText("The tax line now uses", substring = true).assertExists()
      onNodeWithText("Hide 2 messages").assert(state("Open")).performClick()
      waitForIdle()
      onNodeWithText("Fix the tax line too.").assertDoesNotExist()
    }
  }

  @Test
  fun `a search opens the line`() = runJ3ComposeUiTest {
    val folds = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    show(624) { CompositionLocalProvider(LocalFolds provides folds) { VisitLineRow(visit, null, said) } }
    onNodeWithText("Fix the tax line too.").assertDoesNotExist()
    folds[visit.key] = true
    waitForIdle()
    onNodeWithText("Fix the tax line too.").assertExists()
  }

  @Test
  fun `a line with nothing to show has no links`() = runJ3ComposeUiTest {
    show(624) { VisitLineRow(visit.copy(files = null, messages = emptyList()), {}, said) }
    onNodeWithText("You went on in the terminal · 12 min").assertExists()
    onNodeWithText("Show changes").assertDoesNotExist()
    onNodeWithText("message", substring = true).assertDoesNotExist()
  }

  @Test
  fun `the strip says how long, and its links act`() = runJ3ComposeUiTest {
    val pressed = ArrayList<VisitLinkWord>()
    show(624) {
      VisitStrip(VisitStripState("This thread goes on in the terminal", listOf(VisitLinkWord.SHOW, VisitLinkWord.END), locked = true, since = 60_000), now = { 13 * 60_000L + 1 }) { pressed += it }
      ShutBox()
    }
    onNodeWithText("This thread goes on in the terminal, for 12 min").assertExists()
    onNodeWithText("You can write here again after you return").assertExists()
    onNodeWithText("Show terminal").performClick()
    onNodeWithText("End and return").performClick()
    assertEquals(listOf(VisitLinkWord.SHOW, VisitLinkWord.END), pressed)
  }

  @Test
  fun `the question has the words of the board`() {
    for (width in listOf(440, 320)) runJ3ComposeUiTest {
      val answers = ArrayList<String>()
      show(width) { VisitQuestionView("claude", "Claude Code", narrow = width == 320, onCancel = { answers += "cancel" }) { answers += "open" } }
      onNodeWithText("Continue in Claude Code’s terminal program?").assertExists()
      onNodeWithText("This thread waits until you return. The conversation is the same in both places.").assertExists()
      onNodeWithText("Claude Code asks you in the terminal. The mode and the rules you set in j3 do not count there, and it does not have j3’s tools.").assertExists()
      onNodeWithText("Cancel").performClick()
      onNodeWithText("Open Terminal").performClick()
      assertEquals(listOf("cancel", "open"), answers)
    }
  }
}
