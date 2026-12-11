package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatLookTest {
  @Test
  fun `the bubble is 80 percent of the column and at most 520`() {
    assertEquals(520, bubbleMaxWidth(720))
    assertEquals(320, bubbleMaxWidth(400))
  }

  @Test
  fun `code is 13 sp in a message of the agent's own and 12 in a card, a plan and a page`() {
    assertEquals(13, codeSp(agentMessage = true))
    assertEquals(12, codeSp(agentMessage = false))
  }

  @Test
  fun `a note between two steps is smaller than an answer, with lines less far apart, and has the headings of a card`() {
    assertEquals(13, ChatLook.NOTE_SP)
    assertTrue(ChatLook.NOTE_SP < ChatLook.BODY_SP)
    assertEquals(1.55f, ChatLook.NOTE_LINE)
    assertTrue(ChatLook.NOTE_LINE < ChatLook.BODY_LINE)
    assertEquals(HeadingLook(14f, true, false, 8, 2), headingLook(1, inCard = true, ChatLook.NOTE_SP.toFloat()))
  }
}
