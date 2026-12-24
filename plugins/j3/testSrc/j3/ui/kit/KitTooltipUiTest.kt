package j3.ui.kit

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** Where the kit's tooltip stands (#106): never under the pointer, or the content loses the pointer and the tooltip blinks. */
@OptIn(ExperimentalTestApi::class)
class KitTooltipUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun timers() = awaitSwingTimers()

  private val window = IntSize(300, 200)

  /** The box of a tooltip of [width] by [height] for a pointer at [x], [y] of the window. */
  private fun box(x: Int, y: Int, width: Int, height: Int): IntRect {
    val anchor = IntRect(IntOffset(20, 10), IntSize(270, 185))
    return IntRect(TipPlace(IntOffset(x - 20, y - 10), 16, 4).calculatePosition(anchor, window, LayoutDirection.Ltr, IntSize(width, height)), IntSize(width, height))
  }

  @Test
  fun `under the pointer where there is room, else over it with the same distance`() {
    assertEquals(IntRect(50, 66, 150, 86), box(50, 50, 100, 20))
    assertEquals(IntRect(50, 176, 150, 196), box(50, 160, 100, 20), "it just fits")
    assertEquals(IntRect(50, 125, 150, 145), box(50, 161, 100, 20))
    assertEquals(IntRect(150, 144, 250, 164), box(250, 180, 100, 20), "in the corner")
  }

  @Test
  fun `the pointer is on no tooltip, at every place of the window and for every size`() {
    for (width in listOf(30, 150, 292, 300)) for (height in listOf(20, 60, 90, 190, 400)) for (x in 0 until 300 step 7) for (y in 0 until 200 step 3) {
      val box = box(x, y, width, height)
      assertFalse(y in box.top - 15 until box.bottom + 15, "$width x $height at $x, $y: $box")
      if (width <= 292) assertFalse(box.left < 4 || box.right > 296, "$width x $height at $x, $y: $box")
    }
  }

  @Test
  fun `a long path at the lower edge stays, and never under a pointer that rests`() {
    val path = "docs/superpowers/plans/" + "a-very-long-name-of-a-file-".repeat(4) + ".md"
    for (tip in listOf("a.kt", path)) for (across in listOf(5f, 150f, 295f)) runComposeUiTest(effectContext = StandardTestDispatcher()) {
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
          Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) { KitTooltip(tip) { Box(Modifier.size(300.dp, 24.dp).testTag("row")) } }
        }
      }
      val row = onNodeWithTag("row")
      val at = Offset(across, 12f)
      val pointer = row.fetchSemanticsNode().boundsInWindow.topLeft + at
      row.performMouseInput { moveTo(at) }
      mainClock.advanceTimeBy(TOOLTIP_DELAY_MS + 100L)
      waitForIdle()
      repeat(20) {
        val box = onNodeWithText(tip).fetchSemanticsNode().boundsInWindow
        assertFalse(box.contains(pointer), "$tip: $box is under $pointer")
        mainClock.advanceTimeBy(100)
        assertEquals(1, onAllNodesWithText(tip).fetchSemanticsNodes().size)
      }
    }
  }
}
