package j3.ui.chat

import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CodexDetailsTest {
  @Test
  fun `a reused Codex id keeps both blocks while only the new one offers Stop`() {
    for (kind in BackgroundKind.entries) {
      val id = if (kind == BackgroundKind.COMMAND) "command:one" else "child:one"
      val first = BackgroundRow(id, "First", 0, BackgroundState.RUNNING, null, null, "", "s",
                                kind, codex = true, itemKey = "first-key")
      val second = first.copy(command = "Second", startedAt = 2000, itemKey = "second-key")
      val open = detailsBlocks(emptyList(), listOf(first), setOf(id), 1000).first
      val ended = first.copy(state = BackgroundState.FINISHED, endedAt = 1500)
      val (shown, blocks) = detailsBlocks(open, listOf(ended, second), setOf(id), 3000)
      assertEquals(listOf("first-key", "second-key"), shown)
      assertEquals(shown, blocks.map { it.displayKey })
      assertEquals(listOf("First", "Second"), blocks.map { it.command })
      assertEquals(listOf(false, true), blocks.map { it.running })
      assertEquals(id, blocks.single { it.running }.taskId)
      // A stale running row from the previous connection cannot take the new connection's Stop action.
      val stale = detailsBlocks(open, listOf(first, second), setOf(id), 3000).second
      assertEquals(listOf(false, true), stale.map { it.running })
    }
  }

  @Test
  fun `Codex distinguishes missing data from work still in progress`() {
    val child = codexDetailsWords(BackgroundKind.SUBAGENT, true, false, false)
    assertEquals("Codex does not send the steps of its subagents to j3.", child.body)
    assertEquals("If Codex sends an answer, it appears here.", child.foot)
    assertNull(codexDetailsWords(BackgroundKind.SUBAGENT, false, false, false).foot)
    val command = codexDetailsWords(BackgroundKind.COMMAND, true, false, false)
    assertEquals("No output yet.", command.body)
    assertEquals("The output shows here when Codex sends it.", command.foot)
    assertEquals("No output received.", codexDetailsWords(BackgroundKind.COMMAND, false, false, false).body)
    assertNull(codexDetailsWords(BackgroundKind.COMMAND, false, false, true).body)
  }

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
