package j3.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.threads.ThreadDecision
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

@OptIn(ExperimentalTestApi::class)
class DecisionPanelUiTest {
  companion object {
    @JvmStatic @BeforeAll
    fun loadSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  @Test
  fun light() = checkChoices(KitMode.Light)

  @Test
  fun dark() = checkChoices(KitMode.Dark)

  private fun checkChoices(mode: KitMode) = runComposeUiTest {
    val kit = kitValues(mode)
    val first = ThreadDecision("q1", "Which colour?", listOf("Cyan", "Blue"), "For links", 1L, 1)
    val second = first.copy(id = "q2", question = "How many columns?", options = emptyList())
    val blocked = mutableStateOf(false)
    val calls = mutableListOf<Pair<String, String?>>()
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.size(320.dp, 280.dp)) {
            DecisionPanel(listOf(first, second), true, blocked.value) { question, answer ->
              calls += question.id to answer
              false
            }
          }
        }
      }
    }
    onNodeWithText("Cyan").performClick()
    onNodeWithContentDescription("Collapse").performClick()
    onNodeWithContentDescription("Answer").assertDoesNotExist()
    onNodeWithContentDescription("Expand").performClick()
    onNodeWithContentDescription("Next").performClick()
    onNodeWithContentDescription("Your own answer").performTextInput("Three")
    runOnIdle { blocked.value = true }
    onNodeWithContentDescription("Answer").assertDoesNotExist()
    runOnIdle { blocked.value = false }
    onNodeWithContentDescription("Answer").performScrollTo().performClick()
    onNodeWithText("Could not save this choice.", substring = true).assertExists()
    onNodeWithContentDescription("Next").performClick()
    onNodeWithContentDescription("Answer").performScrollTo().performClick()
    onNodeWithContentDescription("Your own answer").performTextInput("Indigo")
    onNodeWithContentDescription("Answer").performScrollTo().performClick()
    onNodeWithContentDescription("Dismiss").performScrollTo().performClick()
    runOnIdle {
      assertEquals(listOf("q2" to "Three", "q1" to "Cyan", "q1" to "Indigo", "q1" to null), calls)
    }
  }
}
