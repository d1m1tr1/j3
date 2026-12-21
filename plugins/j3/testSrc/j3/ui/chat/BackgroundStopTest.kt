package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BackgroundStopTest {
  private fun row(id: String, command: String, kind: j3.sessions.LiveKind = j3.sessions.LiveKind.COMMAND) =
    j3.sessions.LiveEntry("bg-$id", id, kind, j3.sessions.LiveProvider.CLAUDE, j3.sessions.Owner(1, "s"), command, command, 0)

  private fun stopMessage(entries: List<j3.sessions.LiveEntry>) = j3.sessions.stopMessageOf(entries)

  @Test
  fun `the message for one task is one line with its id and its command`() {
    assertEquals("Stop the background command bii5195wh: ./gradlew test --tests 'app.*'", stopMessage(listOf(row("bii5195wh", "./gradlew test --tests 'app.*'"))))
  }

  @Test
  fun `the message for two tasks has one line for each`() {
    assertEquals(
      "Stop the background command a: npm run dev\nStop the background command b: sleep 9",
      stopMessage(listOf(row("a", "npm run dev"), row("b", "sleep 9"))),
    )
    assertEquals("", stopMessage(emptyList()))
  }

  @Test
  fun `a command of two lines gives its first line, and a long command is cut at 200 characters`() {
    assertEquals("Stop the background command a: npm run build", stopMessage(listOf(row("a", "npm run build\n&& rm -rf dist"))))
    assertEquals("Stop the background command a: npm run build", stopMessage(listOf(row("a", "\n  npm run build  \nmore"))))
    val long = "x".repeat(300)
    val message = stopMessage(listOf(row("a", long)))
    assertEquals("Stop the background command a: " + "x".repeat(199) + "…", message)
    assertEquals("Stop the background command a: " + "y".repeat(200), stopMessage(listOf(row("a", "y".repeat(200)))))
  }

  private fun agent(id: String, description: String) = row(id, description, j3.sessions.LiveKind.SUBAGENT)

  @Test
  fun `the message for a subagent names the background agent, with its id and its description`() {
    assertEquals("Stop the background agent a2c56e17aeb4150b0: Wait and say ok", stopMessage(listOf(agent("a2c56e17aeb4150b0", "Wait and say ok"))))
    // A command and a subagent: one line for each, in the order of the tasks, each with its word.
    assertEquals(
      "Stop the background command a: npm run dev\nStop the background agent w: Wait and say ok",
      stopMessage(listOf(row("a", "npm run dev"), agent("w", "Wait and say ok"))),
    )
    assertEquals(
      "Stop the background agent w: Wait and say ok\nStop the background command a: npm run dev",
      stopMessage(listOf(agent("w", "Wait and say ok"), row("a", "npm run dev"))),
    )
    assertEquals("Stop the background agent w: Build the parser", stopMessage(listOf(agent("w", "Build the parser\nand test it"))))
    assertEquals("Stop the background agent w: " + "d".repeat(199) + "…", stopMessage(listOf(agent("w", "d".repeat(300)))))
  }

  @Test
  fun `Stop can be pressed only in an idle thread with no message in the queue`() {
    assertEquals(StopLook("Stop", true, null), stopLook(turnRuns = false, queued = false, stopping = false))
    assertEquals(StopLook("Stop", false, "Stop the turn first"), stopLook(turnRuns = true, queued = false, stopping = false))
    assertEquals(StopLook("Stop", false, "Send or remove the queued messages first"), stopLook(turnRuns = false, queued = true, stopping = false))
    // A turn that runs says more than the queue.
    assertEquals(StopLook("Stop", false, "Stop the turn first"), stopLook(turnRuns = true, queued = true, stopping = false))
  }

  @Test
  fun `while its entries are stopping Stop reads Stopping and takes no press`() {
    // #79: Stopping… follows the entries' state (at most 5 + 3 s), not a time of 30 s.
    assertEquals(StopLook("Stopping…", false, null), stopLook(turnRuns = false, queued = false, stopping = true))
    assertEquals(StopLook("Stopping…", false, null), stopLook(turnRuns = true, queued = true, stopping = true))
  }
}
