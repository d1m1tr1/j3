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
  fun `a message of the agent's has the headings 20, 17 and 15, each with 10 above and no rule`() {
    assertEquals(HeadingLook(20f, bold = true, rule = false, above = 10, below = 0), headingLook(1, inCard = false, body = 13f))
    assertEquals(HeadingLook(17f, bold = true, rule = false, above = 10, below = 0), headingLook(2, inCard = false, body = 13f))
    assertEquals(HeadingLook(15f, bold = true, rule = false, above = 10, below = 0), headingLook(3, inCard = false, body = 13f))
    assertEquals(2, headingLook(4, inCard = false, body = 13f)!!.above)
    for (level in 3..6) assertEquals(false, headingLook(level, inCard = false, body = 13f)!!.rule, "h$level")
    assertEquals(13f, headingLook(6, inCard = false, body = 13f)!!.size)
  }
}
