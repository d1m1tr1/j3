package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChatLookTest {
  @Test
  fun `the bubble is 80 percent of the column and at most 520`() {
    assertEquals(520, bubbleMaxWidth(720))
    assertEquals(320, bubbleMaxWidth(400))
  }
}
