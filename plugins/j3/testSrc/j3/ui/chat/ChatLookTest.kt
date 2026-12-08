package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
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
}
