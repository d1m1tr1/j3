package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkdownHeadingsTest {
  @Test
  fun `a heading in a card is one step above the text, bold, with no rule, whatever its level`() {
    for (level in 1..6) {
      assertEquals(HeadingLook(size = 14f, bold = true, rule = false, above = 8, below = 2), headingLook(level, inCard = true, body = 13f), "h$level")
    }
    assertEquals(13f, headingLook(1, inCard = true, body = 12f).size)
  }

  @Test
  fun `a message of the agent's has headings the size of a page, the first two with a rule`() {
    assertEquals(26f, headingLook(1, inCard = false, body = 13f).size)
    assertEquals(19.5f, headingLook(2, inCard = false, body = 13f).size)
    assertEquals(16.25f, headingLook(3, inCard = false, body = 13f).size)
    assertEquals(13f, headingLook(4, inCard = false, body = 13f).size)
    assertTrue(headingLook(1, inCard = false, body = 13f).rule)
    assertTrue(headingLook(2, inCard = false, body = 13f).rule)
    for (level in 3..6) assertFalse(headingLook(level, inCard = false, body = 13f).rule, "h$level")
    for (level in 1..6) assertTrue(headingLook(level, inCard = false, body = 13f).bold)
  }

  @Test
  fun `a level that is no level is drawn as the nearest one`() {
    assertEquals(headingLook(1, inCard = false, body = 13f), headingLook(0, inCard = false, body = 13f))
    assertEquals(headingLook(6, inCard = false, body = 13f), headingLook(9, inCard = false, body = 13f))
  }
}
