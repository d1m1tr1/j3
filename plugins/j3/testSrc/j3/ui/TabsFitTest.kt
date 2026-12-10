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
}
