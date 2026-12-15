package j3.ui.kit

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class KitQuietPartsUiTest {
  companion object {
    /** Skia's cleaner thread lives as long as the process: started before the tests, it is no test's leak. */
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  /** Lets a frame that the closed scene left on a Swing timer end before the test does ([awaitSwingTimers]). */
  @org.junit.jupiter.api.AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  @Test
  fun `a badge says its agent, a meter its value, and a folding section label folds on Enter key up and says so`() = runComposeUiTest {
    var open by mutableStateOf(true)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column(Modifier.width(300.dp)) {
          AgentBadge("codex", "Codex", Modifier.testTag("badge"))
          Meter(0.25f, "Context, 25 percent", Modifier.testTag("meter"))
          SectionLabel("Documents", Modifier.testTag("label"), count = 43, expanded = open, onToggle = { open = !open })
        }
      }
    }
    onNodeWithTag("badge").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Codex")))
    onNodeWithTag("meter").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
    onNodeWithTag("label").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Documents, 43, expanded")))
    onNodeWithTag("label").requestFocus()
    onNodeWithTag("label").performKeyInput { keyDown(Key.Enter) }
    waitForIdle()
    assertEquals(true, open, "key down folds nothing")
    onNodeWithTag("label").performKeyInput { keyUp(Key.Enter) }
    waitForIdle()
    assertEquals(false, open)
    onNodeWithTag("label").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Documents, 43, collapsed")))
  }
}
