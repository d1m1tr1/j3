package j3.sessions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QueueExitTest {
  @Test
  fun quitRequiresAnExplicitDiscardWhileMessagesWait() {
    var queued = 0
    val questions = mutableListOf<QueueQuestion>()
    var answer = 0
    val exit = QueueExit({ queued }) { questions.add(it); answer }
    assertTrue(exit.canExitApplication())
    assertTrue(exit.canRestartApplication())
    assertTrue(questions.isEmpty())
    queued = 1
    assertFalse(exit.canExitApplication())
    val question = questions.single()
    assertEquals("Keep j3 Open", question.keep)
    assertEquals("Discard and Quit", question.discard)
    assertTrue(question.message.startsWith("One message"))
    answer = -1
    assertFalse(exit.canExitApplication())
    answer = 1
    assertTrue(exit.canExitApplication())
    queued = 0
    assertTrue(exit.canExitApplication())
    assertEquals(3, questions.size)
  }

  @Test
  fun restartNamesTheActionAndTheNumberOfMessages() {
    val exit = QueueExit({ 3 }) {
      assertEquals("Restart j3 with queued messages?", it.title)
      assertEquals("Discard and Restart", it.discard)
      assertTrue(it.message.startsWith("3 messages"))
      0
    }
    assertFalse(exit.canRestartApplication())
  }
}
