package j3.ui.chat

import j3.actions.CommandKind
import j3.actions.Counted
import j3.actions.ProjectCommand
import j3.actions.RunEnd
import j3.actions.evidenceOf
import j3.sessions.SendTarget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SendToThreadTest {
  @Test
  fun `the list is headed by what it does and the project, and a row says what its thread does`() {
    assertEquals("Send to thread · sintick-platform", sendListTitle(ask = false, project = "sintick-platform"))
    assertEquals("Ask another thread · sintick-platform", sendListTitle(ask = true, project = "sintick-platform"))
    assertEquals("Send to thread", sendListTitle(ask = false, project = null))
    assertEquals("Tidy routes   working", sendRowText(SendTarget("w", "Tidy routes", "working")))
    assertEquals("New thread…", sendRowText(SendTarget(null, "New thread…", "")))
  }

  @Test
  fun `what goes to another thread of a card of a result is what j3 saw, in words`() {
    val test = ProjectCommand("Test", "make test", CommandKind.TEST)
    assertEquals("Test run of “make test”: 12 passing · 1 failing (exit 3), as j3 saw it.", evidenceWords(evidenceOf(test, 3, 1_000, RunEnd.ENDED, Counted(12, 1))))
    assertEquals("Test run of “make test”: exit 0, as j3 saw it.", evidenceWords(evidenceOf(test, 0, 1_000, RunEnd.ENDED, null)))
    assertEquals("Test run of “make test”: stopped, as j3 saw it.", evidenceWords(evidenceOf(test, null, 1_000, RunEnd.STOPPED, null)))
  }

  @Test
  fun `the More menu of a message lists Ask another thread`() {
    assertEquals(listOf("Ask another thread…"), moreEntries())
  }
}
