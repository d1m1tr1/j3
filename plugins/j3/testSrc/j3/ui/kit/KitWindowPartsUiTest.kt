package j3.ui.kit

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class KitWindowPartsUiTest {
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
  fun `a NOW step says one sentence`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        NowStep("Codex check", "4m", live = false, modifier = Modifier.width(400.dp).testTag("now"), timeSaid = "4 minutes")
      }
    }
    onNodeWithTag("now").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Codex check, 4 minutes, done")))
  }

  @Test
  fun `a change row says one sentence`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        ChangeRow(ChangeKind.Added, "KitRow.kt", "plugins/j3/src/j3/ui/kit", added = 120, removed = 0, modifier = Modifier.width(400.dp).testTag("change"))
      }
    }
    onNodeWithTag("change").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("KitRow.kt, plugins/j3/src/j3/ui/kit, added, +120")))
  }

  @Test
  fun `a show-more row says how many more`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        ShowMore(12, {}, Modifier.width(400.dp).testTag("more"))
      }
    }
    waitForIdle()
    onNodeWithTag("more").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Show 12 more")))
  }

  @Test
  fun `in a narrow change row the counts stand and the folder is cut from the left`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        ChangeRow(ChangeKind.Modified, "AVeryLongFileNameThatGoesOnAndOn.kt", "plugins/j3/src/j3/ui/kit", added = 3, removed = 1, modifier = Modifier.width(260.dp).testTag("change"))
      }
    }
    waitForIdle()
    val row = onNodeWithTag("change").getBoundsInRoot()
    val minus = onNode(androidx.compose.ui.test.hasText("−1"), useUnmergedTree = true).getBoundsInRoot()
    org.junit.jupiter.api.Assertions.assertTrue(minus.right.value <= row.right.value && minus.left.value > row.left.value, "$minus in $row")
    onNode(androidx.compose.ui.test.hasText("…/", substring = true), useUnmergedTree = true).assertExists()
  }

  @Test
  fun `the live pill opens its thread on Enter and its stop says what it stops`() = runComposeUiTest {
    var opened by androidx.compose.runtime.mutableIntStateOf(0)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        LivePill("plan.md", "working · 14h 3m", { opened++ }, {}, Modifier.testTag("pill"))
      }
    }
    onNode(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Stop plan.md"))).assertExists()
    val pill = onNode(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("plan.md, working · 14h 3m, open the thread")))
    pill.requestFocus()
    pill.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
    waitForIdle()
    assertEquals(1, opened)
  }
}
