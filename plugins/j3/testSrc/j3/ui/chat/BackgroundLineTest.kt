package j3.ui.chat

import j3.threads.BackgroundState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackgroundLineTest {
  private fun row(id: String, command: String, startedAt: Long = 5_000) =
    BackgroundRow(id, command, startedAt, BackgroundState.RUNNING, null, null, "/tmp/p/s/tasks/$id.output", "s")

  private val suite = row("bii5195wh", "./gradlew test --tests 'app.*'")
  private val server = row("c7k2m9xqa", "npm run dev", startedAt = 9_000)

  @Test
  fun `no running command gives no line`() {
    assertNull(backgroundLine(emptyList()))
  }

  @Test
  fun `one running command gives the word, the command and the start`() {
    assertEquals(LineWords("Running", "./gradlew test --tests 'app.*'", 5_000), backgroundLine(listOf(suite)))
  }

  @Test
  fun `more than one running command gives the count, with no command and no time`() {
    assertEquals(LineWords("Running 2 commands", null, null), backgroundLine(listOf(suite, server)))
    assertEquals(LineWords("Running 3 commands", null, null), backgroundLine(listOf(suite, server, row("x", "sleep 9"))))
  }

  @Test
  fun `a screen reader says the word and the command, and never the time`() {
    assertEquals("Running, ./gradlew test --tests 'app.*'", backgroundSpoken(backgroundLine(listOf(suite))!!))
    assertEquals("Running 2 commands", backgroundSpoken(backgroundLine(listOf(suite, server))!!))
  }

  @Test
  fun `the two buttons have names, and Stop names one command or more`() {
    assertEquals("Details of the background work", DETAILS_NAME)
    assertEquals("Stop the background command", stopName(1))
    assertEquals("Stop the background commands", stopName(2))
  }

  @Test
  fun `the command leaves the line in a row that is narrower than 360`() {
    assertEquals(360, COMMAND_MIN_DP)
    assertFalse(commandShown(359))
    assertTrue(commandShown(360))
    assertFalse(commandShown(0))
    assertTrue(commandShown(720))
  }
}
