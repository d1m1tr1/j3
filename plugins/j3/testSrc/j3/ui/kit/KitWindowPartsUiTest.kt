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
}
