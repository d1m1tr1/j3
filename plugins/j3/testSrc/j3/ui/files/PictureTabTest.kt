package j3.ui.files

import j3.ui.chat.PictureType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** M.3, board `Viewers` (1): a picture in its own tab. */
class PictureTabTest {
  @Test
  fun `the bar says the size, the kind and the bytes`() {
    assertEquals("1440 × 620 · PNG · 84 KB", pictureSizeLine(1440, 620, PictureType.PNG, 84 * 1024))
    assertEquals("16 × 16 · SVG · 900 B", pictureSizeLine(16, 16, PictureType.SVG, 900))
    assertEquals("4000 × 3000 · JPEG · 2.4 MB", pictureSizeLine(4000, 3000, PictureType.JPEG, (2.4 * 1024 * 1024).toLong()))
  }

  @Test
  fun `Fit fits the picture in the tab and never makes it larger than it is`() {
    assertEquals(50, fitPercent(2000, 1000, 1000, 800))
    assertEquals(100, fitPercent(200, 100, 1000, 800))
    assertEquals(25, fitPercent(1000, 4000, 1000, 1000))
  }

  @Test
  fun `minus and plus go from step to step, from wherever the zoom stands`() {
    assertEquals(125, zoomStep(100, up = true))
    assertEquals(75, zoomStep(100, up = false))
    // From a Fit of 42 %: the next step above, the next below.
    assertEquals(50, zoomStep(42, up = true))
    assertEquals(33, zoomStep(42, up = false))
    // At the ends it stays.
    assertEquals(800, zoomStep(800, up = true))
    assertEquals(10, zoomStep(10, up = false))
  }

  @Test
  fun `the pictures j3 opens in its own tab`() {
    for (name in listOf("a.png", "b.JPG", "c.jpeg", "d.gif", "e.webp", "f.svg")) assertTrue(isPictureName(name), name)
    for (name in listOf("a.txt", "png", "a.pdf", "a.png.md")) assertFalse(isPictureName(name), name)
  }
}
