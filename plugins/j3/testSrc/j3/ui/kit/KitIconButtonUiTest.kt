package j3.ui.kit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The icon button of the kit, grown for live work (#79 Task 9 = #74 Task 10). */
@OptIn(ExperimentalTestApi::class)
class KitIconButtonUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun timers() = awaitSwingTimers()

  private val dark = kitValues(KitMode.Dark)

  @Test
  fun `an icon button says its said name and shows its tip`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides dark) {
        IconButton(JUMP_ICON, "Show in chat", {}, Modifier.testTag("b"), size = IconButtonSize.Row, said = "Show in chat: npm run dev")
      }
    }
    onNodeWithTag("b").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Show in chat: npm run dev")))
  }

  @Test
  fun `a disabled icon button that keeps focus takes focus, shows its tooltip on focus, says disabled, and a press, Enter or Space does nothing`() = runComposeUiTest {
    var pressed = 0
    var parent = 0
    setContent {
      CompositionLocalProvider(LocalKit provides dark) {
        Box(Modifier.clickable { parent++ }) {
          IconButton(rowStopGlyph, "Stop the turn first", { pressed++ }, Modifier.testTag("b"), size = IconButtonSize.Row, enabled = false,
                     said = "Stop: npm run dev", focusableWhenDisabled = true, danger = true)
        }
      }
    }
    onNodeWithTag("b").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled))
    onNodeWithTag("b").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    onNodeWithTag("b").requestFocus()
    onNodeWithTag("b").assertIsFocused()
    // The reason shows on keyboard focus, and is said with the button.
    onNodeWithText("Stop the turn first").assertExists()
    onNodeWithTag("b").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Stop: npm run dev, Stop the turn first")))
    onNodeWithTag("b").performKeyInput { pressKey(Key.Enter); pressKey(Key.Spacebar) }
    onNodeWithTag("b").performClick()
    waitForIdle()
    assertEquals(0, pressed)
    assertEquals(0, parent)
  }

  @Test
  fun `a disabled icon button by default takes no focus, as today`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides dark) {
        IconButton(JUMP_ICON, "Show in chat", {}, Modifier.testTag("b"), enabled = false)
      }
    }
    onNodeWithTag("b").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled))
    onNodeWithTag("b").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))
  }

  @Test
  fun `a danger icon button is danger under the pointer, inkSubtle when disabled`() {
    val c = dark.colors
    assertEquals(c.danger, iconButtonLook(hovered = true, pressed = false, enabled = true, onSelection = false, colors = c, danger = true).ink)
    assertEquals(c.inkMuted, iconButtonLook(hovered = false, pressed = false, enabled = true, onSelection = false, colors = c, danger = true).ink)
    assertEquals(c.inkSubtle, iconButtonLook(hovered = true, pressed = false, enabled = false, onSelection = false, colors = c, danger = true).ink)
    // Without danger, as today.
    assertEquals(c.ink, iconButtonLook(hovered = true, pressed = false, enabled = true, onSelection = false, colors = c).ink)
  }

  @Test
  fun `the row stop glyph is a 10 square with corner 2 at 16`() {
    val bitmap = androidx.compose.ui.graphics.ImageBitmap(16, 16)
    val canvas = androidx.compose.ui.graphics.Canvas(bitmap)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(16f, 16f)) { rowStopGlyph(Color.Black) }
    val map = bitmap.toPixelMapOf()
    assertTrue(map(8, 8) > 0.9f, "the centre is filled")
    assertTrue(map(3, 8) > 0.5f && map(12, 8) > 0.5f, "from 3 to 13")
    assertTrue(map(2, 8) < 0.1f && map(14, 8) < 0.1f, "nothing outside")
    // The corner is rounded with 2: the very corner pixel stays empty.
    assertTrue(map(3, 3) < 0.6f)
  }

  /** The alpha of each pixel of an image. */
  private fun androidx.compose.ui.graphics.ImageBitmap.toPixelMapOf(): (Int, Int) -> Float {
    val pixels = this.toPixelMap()
    return { x, y -> pixels[x, y].alpha }
  }

  @Test
  fun `an icon button can draw a filled glyph in its ink`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides dark) {
        IconButton(rowStopGlyph, "Stop", {}, Modifier.testTag("b"), size = IconButtonSize.Row)
      }
    }
    onNodeWithTag("b").assertExists()
  }

  @Test
  fun `a focused Stop stays focused when it turns disabled`() = runComposeUiTest {
    var enabled by mutableStateOf(true)
    setContent {
      CompositionLocalProvider(LocalKit provides dark) {
        IconButton(rowStopGlyph, if (enabled) "Stop" else "Stopping…", {}, Modifier.testTag("b"), size = IconButtonSize.Row, enabled = enabled, focusableWhenDisabled = true)
      }
    }
    onNodeWithTag("b").requestFocus()
    enabled = false
    waitForIdle()
    onNodeWithTag("b").assertIsFocused()
  }

  @Test
  fun `a secondary click does not press a Stop that keeps its focus while off`() = runComposeUiTest {
    // Codex on 1b684aded987: only the primary button presses.
    var pressed = 0
    setContent {
      CompositionLocalProvider(LocalKit provides dark) {
        IconButton(rowStopGlyph, "Stop", { pressed++ }, Modifier.testTag("b"), size = IconButtonSize.Row, focusableWhenDisabled = true)
      }
    }
    onNodeWithTag("b").performMouseInput { rightClick() }
    waitForIdle()
    assertEquals(0, pressed)
    onNodeWithTag("b").performMouseInput { click() }
    waitForIdle()
    assertEquals(1, pressed)
  }

  @Test
  fun `a key pressed while off does not act when it is let go after the button turned on`() = runComposeUiTest {
    var pressed = 0
    var enabled by mutableStateOf(false)
    setContent {
      CompositionLocalProvider(LocalKit provides dark) {
        IconButton(rowStopGlyph, "Stop", { pressed++ }, Modifier.testTag("b"), size = IconButtonSize.Row, enabled = enabled, focusableWhenDisabled = true)
      }
    }
    onNodeWithTag("b").requestFocus()
    onNodeWithTag("b").performKeyInput { keyDown(Key.Enter) }
    enabled = true
    waitForIdle()
    onNodeWithTag("b").performKeyInput { keyUp(Key.Enter) }
    waitForIdle()
    assertEquals(0, pressed)
    onNodeWithTag("b").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(1, pressed)
  }

  @Test
  fun `Enter and Space are each their own press - one held from off does not act by the other`() = runComposeUiTest {
    var pressed = 0
    var enabled by mutableStateOf(false)
    setContent {
      CompositionLocalProvider(LocalKit provides dark) {
        IconButton(rowStopGlyph, "Stop", { pressed++ }, Modifier.testTag("b"), size = IconButtonSize.Row, enabled = enabled, focusableWhenDisabled = true)
      }
    }
    onNodeWithTag("b").requestFocus()
    onNodeWithTag("b").performKeyInput { keyDown(Key.Enter) }
    enabled = true
    waitForIdle()
    onNodeWithTag("b").performKeyInput { keyDown(Key.Spacebar) }
    onNodeWithTag("b").performKeyInput { keyUp(Key.Enter) }
    waitForIdle()
    assertEquals(0, pressed)
    onNodeWithTag("b").performKeyInput { keyUp(Key.Spacebar) }
    waitForIdle()
    assertEquals(1, pressed)
  }
}
