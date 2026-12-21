package j3.ui.chat

import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The words and keys of Codex background rows outside Details (the dialog of the background work is gone, #79 Ruling 7). */
class CodexDetailsTest {
  @Test
  fun `Stop sends the original id instead of the internal Codex task key`() {
    val row = BackgroundRow("child:abc", "Check", 0, BackgroundState.RUNNING, null, null, "", "s",
                            BackgroundKind.SUBAGENT, codex = true)
    assertEquals("Stop the background agent abc: Check", stopMessage(listOf(row)))
    assertEquals("Stop the background agent child:abc: Check", stopMessage(listOf(row.copy(codex = false))))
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
