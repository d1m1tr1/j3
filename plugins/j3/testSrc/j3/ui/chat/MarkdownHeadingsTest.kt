package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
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
  fun `chat headings emphasize without changing the reading size or adding rules`() {
    for (size in listOf(14f, 16f, 19f)) {
      for (level in 1..6) {
        val above = if (level <= 3) 8 else 2
        assertEquals(HeadingLook(size, bold = true, rule = false, above = above, below = 0), headingLook(level, inCard = false, body = size))
      }
    }
  }
}
