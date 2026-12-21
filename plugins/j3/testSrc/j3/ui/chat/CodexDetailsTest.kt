package j3.ui.chat

import j3.threads.BackgroundKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The words and keys of Codex background rows outside Details (the dialog of the background work is gone, #79 Ruling 7). */
class CodexDetailsTest {
  @Test
  fun `Stop sends the original id instead of the internal Codex task key`() {
    val entry = j3.sessions.LiveEntry("bg-codex-child:abc", "child:abc", j3.sessions.LiveKind.SUBAGENT, j3.sessions.LiveProvider.CODEX,
                                      j3.sessions.Owner(1, "s"), "Check", "Check", 0)
    assertEquals("Stop the background agent abc: Check", j3.sessions.stopMessageOf(listOf(entry)))
    assertEquals("Stop the background agent child:abc: Check", j3.sessions.stopMessageOf(listOf(entry.copy(provider = j3.sessions.LiveProvider.CLAUDE))))
  }

  @Test
  fun `each Codex row keeps the correct answer and output key even when the tool is shared`() {
    val first = j3.threads.TranscriptItem.Background("row1", "child:abc", "tool", "Check", "", 0,
      kind = BackgroundKind.SUBAGENT.word, codex = true, answer = "First")
    val second = first.copy(key = "row2", taskId = "child:def", answer = "Second")
    val rows = backgroundRows(listOf(first, second))
    assertEquals(listOf("First", "Second"), rows.map { it.answer })
    assertEquals(listOf("row1", "row2"), rows.map { it.itemKey })
    assertEquals(listOf("tool", "tool"), rows.map { it.toolKey })
  }
}
