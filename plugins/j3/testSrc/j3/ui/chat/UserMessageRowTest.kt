package j3.ui.chat

import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class UserMessageRowTest {
  private val message = TranscriptItem.UserMessage("t1-u", "Find out why")

  @Test
  fun `at rest the row offers nothing under the message`() {
    assertEquals(UserRowOffer(steer = false, copy = false, edit = false), userRowOffer(message, running = false, hovered = false, focused = false))
  }

  @Test
  fun `under the pointer and with the keyboard on it the row offers Copy and Edit from here`() {
    val both = UserRowOffer(steer = false, copy = true, edit = true)
    assertEquals(both, userRowOffer(message, running = false, hovered = true, focused = false))
    assertEquals(both, userRowOffer(message, running = false, hovered = false, focused = true))
  }

  @Test
  fun `while a turn runs there is no going back, and Copy stays`() {
    assertEquals(UserRowOffer(steer = false, copy = true, edit = false), userRowOffer(message, running = true, hovered = true, focused = false))
  }

  @Test
  fun `a steered message always says so, and is never edited from`() {
    val steered = message.copy(steer = true)
    assertEquals(UserRowOffer(steer = true, copy = false, edit = false), userRowOffer(steered, running = false, hovered = false, focused = false))
    assertEquals(UserRowOffer(steer = true, copy = true, edit = false), userRowOffer(steered, running = false, hovered = true, focused = false))
  }

  @Test
  fun `a message of attachments only has no text to copy`() {
    assertEquals(UserRowOffer(steer = false, copy = false, edit = true), userRowOffer(message.copy(text = ""), running = false, hovered = false, focused = true))
  }

  @Test
  fun `the keyboard has a place in the row, the bubble or the attachments of a message without text`() {
    val picture = j3.agents.Attachment("/tmp/a.png", "a.png", j3.agents.AttachmentKind.IMAGE)
    assertEquals(UserRowFocus.BUBBLE, userRowFocus(message))
    assertEquals(UserRowFocus.BUBBLE, userRowFocus(message.copy(attachments = listOf(picture))))
    assertEquals(UserRowFocus.ATTACHMENTS, userRowFocus(message.copy(text = "", attachments = listOf(picture))))
    assertEquals(UserRowFocus.NONE, userRowFocus(message.copy(text = "")))
  }
}
