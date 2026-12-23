package j3.threads

import j3.ui.lastSaidOf
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Files

class LastSaidTest {
  private fun turn(n: Int, vararg said: String): List<TranscriptItem> =
    listOf(TranscriptItem.UserMessage("t$n-u", "go")) + said.mapIndexed { i, text -> TranscriptItem.AgentMessage("t$n-a$i", text) }

  @Test
  fun `an answer with Markdown gives its first line without marks, cut at 80 at a word`() {
    val text = "\n## **Added** the `button` and six tests for the [paste](https://x.example/p) path, which keeps pictures and files apart\nThe rest."
    assertEquals("Added the button and six tests for the paste path, which keeps pictures and…", lastSaidOf(turn(1, "first", text), 1, TurnOutcome.DONE))
    assertEquals("Short and done.", lastSaidOf(turn(1, "Short and done."), 1, TurnOutcome.DONE))
  }

  @Test
  fun `a character that is not drawn is shown by its number`() {
    assertEquals("Bell \u27e8U+0007\u27e9 rang", lastSaidOf(turn(1, "Bell \u0007 rang"), 1, TurnOutcome.DONE))
  }

  @Test
  fun `an empty answer gives null`() {
    assertNull(lastSaidOf(turn(1, "  \n\n "), 1, TurnOutcome.DONE))
    assertNull(lastSaidOf(turn(1), 1, TurnOutcome.DONE))
  }

  @Test
  fun `a failed or stopped turn gives null`() {
    for (outcome in TurnOutcome.entries.filter { it != TurnOutcome.DONE }) assertNull(lastSaidOf(turn(1, "Did a thing."), 1, outcome), outcome.name)
  }

  @Test
  fun `a thread file from before the field reads as null`() = withTempHome { home ->
    val old = "00000000-0000-4000-8000-000000000047"
    val dir = home.resolve("threads").resolve(old)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$old","title":"Old","projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":"s","createdAt":1,"updatedAt":2,"outcome":"DONE","finishedAt":3}""")
    assertNull(ThreadStore().get(old)!!.lastSaid)
  }

  @Test
  fun `a turn's words are its own, not an earlier turn's`() {
    val items = turn(1, "Turn one said this.") + turn(2)
    assertNull(lastSaidOf(items, 2, TurnOutcome.DONE))
    assertEquals("Turn one said this.", lastSaidOf(items, 1, TurnOutcome.DONE))
    // Nor a later turn's words: they end where the next turn begins.
    assertEquals("Turn one said this.", lastSaidOf(turn(1, "Turn one said this.") + turn(2, "Turn two said this."), 1, TurnOutcome.DONE))
    // A turn whose message is not there says nothing rather than an earlier turn's words.
    assertNull(lastSaidOf(turn(1, "Turn one said this."), 2, TurnOutcome.DONE))
  }

  @Test
  fun `how a turn ended is what its message says, and in an older file what its time and its notices say`() {
    val message = TranscriptItem.UserMessage("t1-u", "Go", seconds = 3)
    fun of(vararg items: TranscriptItem) = outcomeOfTurn(items.toList(), 1)
    assertEquals(TurnOutcome.LIMITED, of(message.copy(outcome = TurnOutcome.LIMITED)))
    assertEquals(TurnOutcome.DONE, of(message))
    assertEquals(TurnOutcome.DONE, of(message, TranscriptItem.Notice("restore-1", "Not restored.", isError = true)))
    assertNull(of(message, TranscriptItem.Notice("t1-n1", "It broke.", isError = true)))
    assertNull(of(message, TranscriptItem.Notice("t1-n1", "Stopped.", isError = false)))
    // j3 was closed while the turn ran: it has no time.
    assertNull(of(message.copy(seconds = null)))
  }
}
