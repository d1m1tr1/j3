package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import j3.withTempHome
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class ComposerSuggestionUiTest {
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

  @Test
  fun tabCyclesInTheActualPromptAndEscapeDismissesWithoutSending() = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val agent = AgentDefinitions.replay
      val id = store.create(home.toString(), "replay", null, "Keyboard test").id
      val session = ThreadSession(id, store, agent, background)
      val model = ChatViewModel(id, store, session, agent.name, agent.modes, background).loaded()
      val choices = listOf("Run the tests", "Review the changes", "Commit these changes")
      val ready = model.state.value.copy(newThread = null, running = false, canSend = true, suggestions = choices, suggestionsOf = 1L)
      val kit = kitValues(KitMode.Dark)
      runComposeUiTest {
        var state by mutableStateOf(ready)
        var width by mutableStateOf(640)
        setContent {
          JewelTheme(testTheme(kit), swingCompatMode = false) {
            CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
              Box(Modifier.size(width.dp, 320.dp).testTag("prompt").background(kit.colors.surfaceIsland)) { Composer(state, model) }
            }
          }
        }
        val field = onNode(hasSetTextAction())
        fun prompt(expected: String) {
          waitForIdle()
          field.assertIsFocused()
          assertEquals(expected, field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        }
        fun tab() = field.performKeyInput { pressKey(Key.Tab) }
        fun escape() = field.performKeyInput { pressKey(Key.Escape) }

        field.requestFocus()
        prompt("")
        onNodeWithContentDescription(suggestionSpoken(choices.first()), useUnmergedTree = true).assertExists()
        onNodeWithText("Tab · 1 of 3").assertExists()
        capturePanel("prompt", "dark-suggestion", width, 320)
        for (choice in choices + choices.first()) {
          tab()
          prompt(choice)
        }
        onNodeWithText("Tab · next, 2 of 3").assertExists()
        escape()
        prompt("")
        onNodeWithText("Tab · next, 2 of 3").assertDoesNotExist()
        onNodeWithContentDescription(suggestionSpoken(choices.first()), useUnmergedTree = true).assertDoesNotExist()

        // A new turn offers a new message. Escape also works before the first take.
        runOnIdle { state = ready.copy(suggestionsOf = 2L) }
        onNodeWithText("Tab · 1 of 3").assertExists()
        escape()
        prompt("")
        onNodeWithText("Tab · 1 of 3").assertDoesNotExist()
        val long = "Review the composer changes and run all the tests before sending the update"
        runOnIdle {
          width = 260
          state = ready.copy(suggestions = listOf(long, choices.first()), suggestionsOf = 3L)
        }
        waitForIdle()
        tab()
        prompt(long)
        capturePanel("prompt", "dark-suggestion-narrow", width, 320)
        escape()
        prompt("")
        field.performTextInput("My draft")
        prompt("My draft")
        fun action(label: String) {
          val actions = field.fetchSemanticsNode().config[SemanticsActions.CustomActions]
          val action = actions.single { it.label == label }
          runOnIdle { assertTrue(action.action()) }
        }
        action("Undo")
        prompt("")
        action("Redo")
        prompt("My draft")
      }
      // The box saved what was typed last on its own thread: that write ends before the home of the test is deleted.
      DraftWrites.await(id)
      assertEquals("My draft", Drafts().read(id))
      assertTrue(store.transcript(id).none { it is TranscriptItem.UserMessage })
      assertTrue(model.state.value.queued.isEmpty())
      assertFalse(session.busy)
    }
  }

  /** The frames M1 to M4 of `MessageSuggestions`, in both themes, wide and narrow, and with large type. */
  @Test
  fun aSuggestionIsDrawnAndReadWholeInEveryWidthThemeAndSize() = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val agent = AgentDefinitions.replay
      val id = store.create(home.toString(), "replay", null, "Frames").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, agent, background), agent.name, agent.modes, background).loaded()
      val short = "Run the tests for the totals"
      // Under 120 characters: only the width cuts it.
      val long = "Run the tests for the totals and for the invoices, then show me every place that still rounds a line"
      val ready = model.state.value.copy(newThread = null, running = false, canSend = true)
      for (mode in listOf(KitMode.Dark, KitMode.Light)) for ((base, wide) in listOf(13 to 620, 13 to 300, 18 to 380)) runComposeUiTest {
        val kit = kitValues(mode, base)
        val name = "${mode.name.lowercase()}-suggestion-$base-$wide"
        var state by mutableStateOf(ready.copy(suggestions = listOf(short), suggestionsOf = 1L))
        setContent {
          JewelTheme(testTheme(kit), swingCompatMode = false) {
            CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
              Box(Modifier.size(wide.dp, 420.dp).testTag("prompt").background(kit.colors.surfaceIsland)) { Composer(state, model) }
            }
          }
        }
        val field = onNode(hasSetTextAction())
        field.requestFocus()
        onNodeWithText("Tab").assertExists()
        capturePanel("prompt", "$name-one", wide, 420)
        runOnIdle { state = ready.copy(suggestions = listOf(long, "Commit these changes"), suggestionsOf = 2L) }
        waitForIdle()
        onNodeWithText("Tab · 1 of 2").assertExists()
        // The pointer shows all of it where the box cuts it, and nothing where it does not.
        val offered = onNodeWithContentDescription(suggestionSpoken(long), useUnmergedTree = true)
        fun whole() = onAllNodes(androidx.compose.ui.test.hasText(long), useUnmergedTree = true).fetchSemanticsNodes().size
        val before = whole()
        offered.performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        assertEquals(before + 1, whole(), "$name: the tooltip")
        capturePanel("prompt", "$name-long", wide, 420)
        // Until the draft is read a press does nothing.
        waitUntil("it is taken", 10_000) {
          if (field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.isEmpty()) field.performKeyInput { pressKey(Key.Tab) }
          field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.isNotEmpty()
        }
        assertEquals(long, field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        // All of it stands in the box: no line of it is cut or scrolled away.
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        field.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        val drawn = layouts.single()
        assertFalse(drawn.hasVisualOverflow, name)
        assertEquals(long.length, drawn.getLineEnd(drawn.lineCount - 1))
        assertTrue(drawn.size.height <= field.fetchSemanticsNode().size.height, "$name: ${drawn.size} in ${field.fetchSemanticsNode().size}")
        capturePanel("prompt", "$name-taken", wide, 420)
        // Emptied, or it is the draft of the next round.
        field.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
      }
      DraftWrites.await(id)
      assertEquals("", Drafts().read(id))
    }
  }
}
