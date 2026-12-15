package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toPixelMap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class KitRowUiTest {
  companion object {
    /**
     * Skia starts a cleaner thread of its own the first time it draws, which lives as long as the process. Started
     * before the tests, it is not taken for a thread that one test leaked.
     */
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

  private class Counts {
    var clicks = 0
    var menus = 0
    var actions = 0
  }

  private val counts = Counts()
  private val state = RowShownState()

  private fun androidx.compose.ui.test.ComposeUiTest.row(base: Int = KIT_BASE, name: String = "plan.md") {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark, base)) {
        Box(Modifier.width(300.dp).background(Kit.colors.surfaceIsland)) {
          KitRow(
            AnnotatedString(name), Modifier.testTag("row"), tail = AnnotatedString("docs"), fact = "2 min",
            actions = { Box(Modifier.size(16.dp).testTag("action").clickable { counts.actions++ }) { BasicText("x") } },
            onMenu = { counts.menus++ }, onClick = { counts.clicks++ }, state = state,
          )
        }
      }
    }
  }

  @Test
  fun `Enter and Space act on key up, not on key down`() = runComposeUiTest {
    row()
    onNodeWithTag("row").requestFocus()
    waitForIdle()
    onNodeWithTag("row").performKeyInput { keyDown(Key.Enter) }
    waitForIdle()
    assertEquals(0, counts.clicks, "key down")
    onNodeWithTag("row").performKeyInput { keyUp(Key.Enter) }
    waitForIdle()
    assertEquals(1, counts.clicks, "key up")
    onNodeWithTag("row").performKeyInput { keyDown(Key.Spacebar) }
    waitForIdle()
    assertEquals(1, counts.clicks, "Space down")
    onNodeWithTag("row").performKeyInput { keyUp(Key.Spacebar) }
    waitForIdle()
    assertEquals(2, counts.clicks)
  }

  @Test
  fun `a press of the pointer draws no ring until a key is used`() = runComposeUiTest {
    row()
    onNodeWithTag("row").performMouseInput { moveTo(center); press(); release() }
    waitForIdle()
    assertTrue(state.byPointer, "the press is known")
    assertTrue(state.focused, "the press gave the row the focus")
    val ring = kitColors(dark = true).focusRing
    fun edge(): androidx.compose.ui.graphics.Color {
      val image = onNodeWithTag("row").captureToImage()
      return image.toPixelMap()[0, image.height / 2]
    }
    assertTrue(edge() != ring, "no ring drawn after a press")
    onNodeWithTag("row").performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
    waitForIdle()
    assertTrue(state.focused && !state.byPointer, "the ring after a key")
    assertEquals(ring, edge(), "the ring drawn after a key")
  }

  @Test
  fun `the secondary button opens the menu`() = runComposeUiTest {
    row()
    onNodeWithTag("row").performMouseInput { moveTo(center); press(MouseButton.Secondary); release(MouseButton.Secondary) }
    waitForIdle()
    assertEquals(1, counts.menus)
  }

  @Test
  fun `the actions stand in the fact's place while the pointer is over the row or focus is inside it`() = runComposeUiTest {
    row()
    onNodeWithText("2 min").assertExists()
    onNodeWithTag("action").assertDoesNotExist()
    onNodeWithTag("row").performMouseInput { moveTo(center) }
    waitForIdle()
    onNodeWithTag("action").assertExists()
    onNodeWithTag("row").performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(-50f, -50f)) }
    waitForIdle()
    onNodeWithTag("action").assertDoesNotExist()
    onNodeWithTag("row").requestFocus()
    waitForIdle()
    onNodeWithTag("action").assertExists()
  }

  @Test
  fun `a focused button inside the row keeps its Enter`() = runComposeUiTest {
    row()
    onNodeWithTag("row").requestFocus()
    waitForIdle()
    onNodeWithTag("action").requestFocus()
    waitForIdle()
    assertTrue(state.inside && !state.focused, "the focus is inside, not on the row")
    onNodeWithTag("action").performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
    waitForIdle()
    assertEquals(0, counts.clicks, "the row did not act")
    assertEquals(1, counts.actions, "the button inside did")
  }

  @Test
  fun `the row is 24 at 13 and grows with the font without clipping its words`() = runComposeUiTest {
    row()
    onNodeWithTag("row").assertHeightIsEqualTo(24.dp)
  }

  @Test
  fun `at 15 the row is 27 and its name fits in it`() = runComposeUiTest {
    row(base = 15, name = "Tall name")
    onNodeWithTag("row").assertHeightIsEqualTo(27.dp)
    val text = onNodeWithText("Tall name", useUnmergedTree = true).getBoundsInRoot()
    val row = onNodeWithTag("row").getBoundsInRoot()
    assertTrue(text.top >= row.top && text.bottom <= row.bottom, "text $text in row $row")
  }

  @Test
  fun `at 18 the row is 31 and its name fits in it`() = runComposeUiTest {
    row(base = 18, name = "Tall name")
    onNodeWithTag("row").assertHeightIsEqualTo(31.dp)
    val text = onNodeWithText("Tall name", useUnmergedTree = true).getBoundsInRoot()
    val row = onNodeWithTag("row").getBoundsInRoot()
    assertTrue(text.top >= row.top && text.bottom <= row.bottom, "text $text in row $row")
  }

  @Test
  fun `the ring is 2 px of focusRing inside the row`() = runComposeUiTest {
    row()
    onNodeWithTag("row").requestFocus()
    onNodeWithTag("row").performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
    waitForIdle()
    val image = onNodeWithTag("row").captureToImage()
    val pixels = image.toPixelMap()
    val middle = image.height / 2
    val ring = kitColors(dark = true).focusRing
    assertEquals(ring, pixels[0, middle], "x 0")
    assertEquals(ring, pixels[1, middle], "x 1")
    assertTrue(pixels[2, middle] != ring, "x 2 is inside the ring")
  }
}
