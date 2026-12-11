package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The quiet row of part 36 (board `Panels`): what a screen reader hears of it. */
class QuietRowTest {
  @Test
  fun `a screen reader hears the parts that are not empty, with a comma between them`() {
    assertEquals("Codex check, 2 findings", quietRowSaid("Codex check", "", "2 findings"))
    assertEquals("Pictures.png, message-pictures, turn 33", quietRowSaid("Pictures.png", "message-pictures", "turn 33"))
    assertEquals("j3 Mermaid Implementation Plan", quietRowSaid("j3 Mermaid Implementation Plan", "", ""))
  }

  @Test
  fun `after the fact a screen reader hears whether a row that opens is open`() {
    assertEquals("Ran 3 commands, 2m 42s, collapsed", quietRowSaid("Ran 3 commands", "", "2m 42s", expanded = false))
    assertEquals("Codex check, \u00B7 review \u00B7 running, 11s, expanded", quietRowSaid("Codex check", "\u00B7 review \u00B7 running", "11s", expanded = true))
    assertEquals("Ran, expanded", quietRowSaid("Ran", "", "", expanded = true))
    // A row that does not open says nothing of it.
    assertEquals("Ran, 0.3s", quietRowSaid("Ran", "", "0.3s", expanded = null))
  }

  @Test
  fun `the sizes of the row are those of the board`() {
    assertEquals(listOf(28, 6, 8, 8, 16, 13, 12), with(QuietRowLook) { listOf(HEIGHT, CORNER, PAD, GAP, ICON, NAME, SMALL) })
  }

  private fun widths(room: Int?, name: Int, tail: Int, end: Int) = quietRowWidths(room, icon = 16, gap = 8, name = name, tail = tail, end = end, tailMin = 16)

  @Test
  fun `the name keeps its width and the tail gives way first, as on the board`() {
    assertEquals(QuietWidths(284, 80, 90, 60), widths(284, 80, 90, 60))
    // What is left: 200 - 16 - 8 - 80 - 8 - 8 - 60.
    assertEquals(QuietWidths(200, 80, 20, 60), widths(200, 80, 90, 60))
    assertEquals(QuietWidths(200, 108, 0, 60), widths(200, 300, 90, 60))
    assertEquals(QuietWidths(200, 80, 88, 0), widths(200, 80, 90, 0))
  }

  @Test
  fun `a tail with less than 16 left is not drawn, and an empty name leaves the tail after the icon`() {
    assertEquals(QuietWidths(200, 100, 0, 60), widths(200, 100, 90, 60))
    assertEquals(QuietWidths(200, 0, 90, 60), widths(200, 0, 90, 60))
    assertEquals(QuietWidths(200, 0, 108, 60), widths(200, 0, 300, 60))
  }

  @Test
  fun `the end keeps its width but never lies over the icon, and no width is negative`() {
    assertEquals(QuietWidths(100, 0, 0, 76), widths(100, 80, 0, 180))
    assertEquals(QuietWidths(0, 0, 0, 0), widths(0, 80, 90, 60))
    assertEquals(QuietWidths(10, 0, 0, 0), widths(10, 80, 90, 60))
  }

  @Test
  fun `with no bound every part has its width, and gaps stand only between parts that are drawn`() {
    assertEquals(QuietWidths(16 + 8 + 80 + 8 + 90 + 8 + 60, 80, 90, 60), widths(null, 80, 90, 60))
    assertEquals(QuietWidths(16 + 8 + 80, 80, 0, 0), widths(null, 80, 0, 0))
    assertEquals(QuietWidths(16, 0, 0, 0), widths(null, 0, 0, 0))
    assertEquals(QuietWidths(80, 80, 0, 0), quietRowWidths(null, icon = 0, gap = 8, name = 80, tail = 0, end = 0, tailMin = 16))
  }
}
