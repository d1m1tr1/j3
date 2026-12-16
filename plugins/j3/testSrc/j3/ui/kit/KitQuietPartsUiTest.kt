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
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import org.junit.jupiter.api.Assertions.assertTrue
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

  @Test
  fun `a chip draws its icon in the colour given`() = runComposeUiTest {
    val colors = kitColors(dark = true)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column {
          Chip("#41", Modifier.testTag("plain"), icon = WARNING_ICON)
          Chip("#41", Modifier.testTag("tinted"), icon = WARNING_ICON, iconColor = colors.prMerged)
        }
      }
    }
    val plain = onNodeWithTag("plain").captureToImage().toPixelMap()
    val tinted = onNodeWithTag("tinted").captureToImage().toPixelMap()
    fun far(a: androidx.compose.ui.graphics.Color, b: androidx.compose.ui.graphics.Color) =
      Math.abs(a.red - b.red) + Math.abs(a.green - b.green) + Math.abs(a.blue - b.blue)
    // Where the two differ is the icon. prMerged is violet (blue well over green), the chip's ink is grey: there the
    // tinted icon leans to blue, the plain one does not.
    var tintedLean = 0.0
    var plainLean = 0.0
    var differ = 0
    for (x in 0 until minOf(plain.width, tinted.width)) for (y in 0 until minOf(plain.height, tinted.height)) {
      if (far(plain[x, y], tinted[x, y]) < 0.05f) continue
      differ++
      tintedLean += tinted[x, y].blue - tinted[x, y].green
      plainLean += plain[x, y].blue - plain[x, y].green
    }
    assertTrue(differ > 0, "the icons differ")
    assertTrue(tintedLean / differ > plainLean / differ + 0.1, "the tinted icon is prMerged: ${tintedLean / differ} against ${plainLean / differ}")
  }

  @Test
  fun `a popover takes the padding given and keeps s4 by default`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column {
          Popover(Modifier.testTag("default")) { androidx.compose.foundation.layout.Box(Modifier.size(10.dp).testTag("in-default")) }
          Popover(Modifier.testTag("card"), padding = androidx.compose.foundation.layout.PaddingValues(horizontal = KitSpace.dp.s3, vertical = KitSpace.dp.s2)) {
            androidx.compose.foundation.layout.Box(Modifier.size(10.dp).testTag("in-card"))
          }
        }
      }
    }
    fun inset(frame: String, content: String): Pair<androidx.compose.ui.unit.Dp, androidx.compose.ui.unit.Dp> {
      val outer = onNodeWithTag(frame).getUnclippedBoundsInRoot()
      val inner = onNodeWithTag(content).getUnclippedBoundsInRoot()
      return (inner.left - outer.left) to (inner.top - outer.top)
    }
    assertEquals(16.dp to 16.dp, inset("default", "in-default"))
    assertEquals(12.dp to 8.dp, inset("card", "in-card"))
  }
}
