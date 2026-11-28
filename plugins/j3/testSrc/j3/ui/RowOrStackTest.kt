package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RowOrStackTest {
  @Test
  fun `buttons that fit side by side with their gap stay in a row, and the others go one under the other`() {
    // "Add project" and "Start without a project", 8 apart.
    assertEquals(false, stacked(available = 520, widths = listOf(100, 166), gap = 8))
    assertEquals(false, stacked(available = 274, widths = listOf(100, 166), gap = 8))
    assertEquals(true, stacked(available = 273, widths = listOf(100, 166), gap = 8))
    assertEquals(true, stacked(available = 248, widths = listOf(100, 166), gap = 8))
  }

  @Test
  fun `one button, or none, is never stacked`() {
    assertEquals(false, stacked(available = 50, widths = listOf(166), gap = 8))
    assertEquals(false, stacked(available = 50, widths = emptyList(), gap = 8))
  }

  @Test
  fun `where the buttons go - a row from the left, or a stack with each in the middle or at the left`() {
    assertEquals(listOf(0 to 0, 108 to 0), places(listOf(100 to 28, 166 to 28), gap = 8, stack = false, centred = true))
    assertEquals(listOf(33 to 0, 0 to 36), places(listOf(100 to 28, 166 to 28), gap = 8, stack = true, centred = true))
    assertEquals(listOf(0 to 0, 0 to 36), places(listOf(100 to 28, 166 to 28), gap = 8, stack = true, centred = false))
    // A lower button in a row is in the middle of the row's height.
    assertEquals(listOf(0 to 4, 108 to 0), places(listOf(100 to 20, 166 to 28), gap = 8, stack = false, centred = true))
    assertEquals(274 to 28, extent(listOf(100 to 28, 166 to 28), gap = 8, stack = false))
    assertEquals(166 to 64, extent(listOf(100 to 28, 166 to 28), gap = 8, stack = true))
    assertEquals(0 to 0, extent(emptyList(), gap = 8, stack = true))
  }
}
