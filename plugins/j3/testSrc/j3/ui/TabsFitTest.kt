package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TabsFitTest {
  private val widths = listOf(36, 76, 60, 64, 46)

  @Test fun `P3 - all tabs are drawn when they fit, with no room kept for the button`() {
    assertEquals(listOf(0, 1, 2, 3, 4), tabsThatFit(widths, gap = 10, room = 322, more = 24, picked = 0))
  }

  @Test fun `P3 - the last ones leave when they do not fit with the button`() {
    assertEquals(listOf(0, 1, 2, 3), tabsThatFit(widths, gap = 10, room = 300, more = 24, picked = 0))
  }

  @Test fun `P3 - the picked tab takes the place of the last one that fits`() {
    assertEquals(listOf(0, 1, 2, 4), tabsThatFit(widths, gap = 10, room = 300, more = 24, picked = 4))
  }

  @Test fun `final review 6 - in a very narrow row the picked tab stays alone, and All goes under the button`() {
    assertEquals(listOf(3), tabsThatFit(widths, gap = 10, room = 120, more = 24, picked = 3))
    assertEquals(listOf(0, 3), tabsThatFit(widths, gap = 10, room = 150, more = 24, picked = 3))
  }

  @Test fun `P3 - no tab and one tab`() {
    assertEquals(emptyList<Int>(), tabsThatFit(emptyList(), gap = 10, room = 100, more = 24, picked = 0))
    assertEquals(listOf(0), tabsThatFit(listOf(36), gap = 10, room = 10, more = 24, picked = 0))
  }

  @Test fun `P3 - a picked of -1 or of 99 is no pick`() {
    for (picked in listOf(-1, 99)) assertEquals(listOf(0, 1, 2, 3), tabsThatFit(widths, gap = 10, room = 300, more = 24, picked = picked))
  }

  @Test fun `final review 6 - room 0 keeps the picked tab alone, and tab 0 when there is no pick`() {
    assertEquals(listOf(3), tabsThatFit(widths, gap = 10, room = 0, more = 24, picked = 3))
    assertEquals(listOf(0), tabsThatFit(widths, gap = 10, room = 0, more = 24, picked = -1))
  }

  @Test fun `P3 - a host coordinate is the pixels over the screen scale, rounded`() {
    assertEquals(100, hostCoordinate(200f, 2f))
    assertEquals(200, hostCoordinate(250f, 1.25f))
    assertEquals(100, hostCoordinate(100f, 0f))
  }

  @Test fun `part 39 - a menu opens at the bottom left corner of its button at each zoom`() {
    // A button at 40, 100 with a height of 28, on a screen of scale 2. Swing lays its panel out at the zoom of the app.
    for (zoom in listOf(0.8f, 1f, 1.25f, 2f)) {
      val density = 2f * zoom
      val button = androidx.compose.ui.geometry.Rect(40 * density, 100 * density, 68 * density, 128 * density)
      assertEquals(java.awt.Point(Math.round(40 * zoom), Math.round(128 * zoom)), pointUnder(button, 2f), "zoom $zoom")
    }
    assertEquals(java.awt.Point(0, 0), pointUnder(null, 2f))
  }

  @Test fun `#12 - a settings page is as high in its panel as its pixels over the screen scale, at each zoom`() {
    // Content of 300 points on a screen of scale 2. Swing lays its panel out at the zoom of the app.
    for (zoom in listOf(0.8f, 1f, 1.25f, 2f)) {
      val density = 2f * zoom
      assertEquals(Math.round(300 * zoom), hostHeight(Math.round(300 * density), 2f), "zoom $zoom")
    }
    // A part of a point is a whole point more: the last line is not cut.
    assertEquals(202, hostHeight(302, 1.5f))
    assertEquals(100, hostHeight(100, 0f))
  }
}
