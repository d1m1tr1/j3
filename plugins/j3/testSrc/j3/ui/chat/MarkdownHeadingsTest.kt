package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MarkdownHeadingsTest {
  @Test
  fun `a heading in a card is one step above the text, bold, with no rule, whatever its level`() {
    for (level in 1..6) {
      assertEquals(HeadingLook(size = 14f, bold = true, rule = false, above = 8, below = 2), headingLook(level, inCard = true, body = 13f), "h$level")
    }
    assertEquals(13f, headingLook(1, inCard = true, body = 12f)?.size)
  }

  @Test
  fun `a message of the agent's keeps the headings of the renderer, the size of a page`() {
    for (level in 1..6) assertNull(headingLook(level, inCard = false, body = 13f), "h$level")
  }
}
