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
  fun `the sizes of the row are those of the board`() {
    assertEquals(listOf(28, 6, 8, 8, 16, 13, 12), with(QuietRowLook) { listOf(HEIGHT, CORNER, PAD, GAP, ICON, NAME, SMALL) })
  }
}
