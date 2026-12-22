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
}
