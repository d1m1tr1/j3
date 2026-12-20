package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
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
import j3.actions.ThreadResources
import j3.actions.WaitRow
import j3.agents.QuestionField
import j3.agents.QuestionOption
import j3.threads.TranscriptItem
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class QuestionPanelUiTest {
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
  fun lightQuestion() = checkQuestion(KitMode.Light)

  @Test
  fun darkQuestion() = checkQuestion(KitMode.Dark)

  @Test
  fun multipleAnswersToggleIndependently() = runComposeUiTest {
    val field = QuestionField(
      "media", "Which files should I include?", multiple = true,
      options = listOf(QuestionOption("video", "Video"), QuestionOption("audio", "Audio")),
    )
    val question = TranscriptItem.Question("q", "", listOf(field))
    val kit = kitValues(KitMode.Dark)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.size(420.dp, 240.dp).testTag("choices").background(kit.colors.surfaceIsland).padding(16.dp)) {
            QuestionPanel(question, "Codex", answerable = true) {}
          }
        }
      }
    }
    val video = onNodeWithText("Video")
    val audio = onNodeWithText("Audio")
    video.assertIsOff().performClick()
    audio.assertIsOff().performClick()
    video.assertIsOn().performClick()
    video.assertIsOff()
    audio.assertIsOn()
    capturePanel("choices", "dark-checkboxes", 420, 240)
  }

  @Test
  fun narrowActions() = runComposeUiTest {
    val kit = kitValues(KitMode.Dark, base = 18)
    val wait = WaitRow("server", "other", "Build", 15_000, "Test")
    val calls = mutableListOf<String>()
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Column(Modifier.size(260.dp, 600.dp).testTag("actions").background(kit.colors.surfaceIsland).padding(8.dp)) {
            RunYourselfCard(
              TranscriptItem.RunYourself("run", "git status", "/project", ""), 0, "/project",
              RunYourselfActions(dismiss = { calls += "dismiss" }),
            )
            ResourceCards(ThreadResources(waits = listOf(wait)), { "Build" }, ResourceActions(cancel = { calls += "cancel" }))
          }
        }
      }
    }
    capturePanel("actions", "dark-narrow-actions", 260, 600)
    for (label in listOf("Dismiss", "Cancel")) {
      val button = onNodeWithContentDescription(label)
      val bounds = button.getBoundsInRoot()
      assertTrue(bounds.left >= 0.dp && bounds.right <= 260.dp && bounds.right - bounds.left > 40.dp)
      button.performClick()
    }
    runOnIdle { assertEquals(listOf("dismiss", "cancel"), calls) }
  }

  private fun checkQuestion(mode: KitMode) = runComposeUiTest {
    val choices = QuestionField(
      "keys", "Which shortcuts should the hint show?",
      options = listOf(QuestionOption("now", "Only the shortcuts available now"), QuestionOption("all", "All shortcuts")),
      freeText = true, freeTextId = "note", required = true,
    )
    val more = QuestionField("extra", "What else should change?", freeText = true)
    val question = TranscriptItem.Question("q", "", listOf(choices, more))
    val answers = mutableListOf<Map<String, List<String>>?>()
    val kit = kitValues(mode)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.size(520.dp, 300.dp).testTag("question").background(kit.colors.surfaceIsland).padding(16.dp)) {
            QuestionPanel(question, "Codex", answerable = true) { answers.add(it) }
          }
        }
      }
    }
    capturePanel("question", "${mode.name.lowercase()}-unanswered", 520, 300)
    val all = onNodeWithText("All shortcuts")
    all.performClick().assertIsSelected()
    onNodeWithTag("question").performKeyInput { pressKey(Key.One) }
    all.assertIsNotSelected()
    onNodeWithText("Only the shortcuts available now").assertIsSelected()
    // The key leaves the focus on the question, not on the row clicked before, so the next key works too.
    onNode(androidx.compose.ui.test.isFocused()).assert(androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText("Only the shortcuts available now")))
    capturePanel("question", "${mode.name.lowercase()}-question", 520, 300)
    onNodeWithContentDescription("Or answer in your own words").performTextInput("Keep 2 shortcuts")
    onNodeWithContentDescription("Next question").performClick()
    onNodeWithContentDescription("Previous").performClick()
    onNodeWithContentDescription("Next question").performClick()
    onNodeWithContentDescription(ANSWER).performClick()
    runOnIdle {
      assertEquals(listOf(mapOf("keys" to listOf("now"), "note" to listOf("Keep 2 shortcuts"))), answers)
    }
  }
}
