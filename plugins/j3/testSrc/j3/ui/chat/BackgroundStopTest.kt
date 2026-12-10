package j3.ui.chat

import j3.threads.BackgroundState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BackgroundStopTest {
  private fun row(id: String, command: String) = BackgroundRow(id, command, 0, BackgroundState.RUNNING, null, null, "/tmp/p/s/tasks/$id.output", "s")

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

  private fun agent(id: String, description: String) = row(id, description).copy(kind = j3.threads.BackgroundKind.SUBAGENT, toolKey = "t1-tool-$id")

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
    assertEquals(StopLook("Stop", true, null), stopLook(turnRuns = false, queued = false, pressedAt = null, now = 100_000))
    assertEquals(StopLook("Stop", false, "Stop the turn first"), stopLook(turnRuns = true, queued = false, pressedAt = null, now = 100_000))
    assertEquals(StopLook("Stop", false, "Send or remove the queued messages first"), stopLook(turnRuns = false, queued = true, pressedAt = null, now = 100_000))
    // A turn that runs says more than the queue.
    assertEquals(StopLook("Stop", false, "Stop the turn first"), stopLook(turnRuns = true, queued = true, pressedAt = null, now = 100_000))
  }

  @Test
  fun `after a press Stop reads Stopping for 30 seconds, and can be pressed again after them`() {
    assertEquals(30_000L, STOP_WAIT_MS)
    assertEquals(StopLook("Stopping…", false, null), stopLook(turnRuns = false, queued = false, pressedAt = 100_000, now = 100_000))
    assertEquals(StopLook("Stopping…", false, null), stopLook(turnRuns = false, queued = false, pressedAt = 100_000, now = 129_999))
    // The stop message itself starts a turn: the button still says that the stop is under way.
    assertEquals(StopLook("Stopping…", false, null), stopLook(turnRuns = true, queued = false, pressedAt = 100_000, now = 101_000))
    assertEquals(StopLook("Stop", true, null), stopLook(turnRuns = false, queued = false, pressedAt = 100_000, now = 130_001))
    assertEquals(StopLook("Stop", true, null), stopLook(turnRuns = false, queued = false, pressedAt = 100_000, now = 130_000))
    assertEquals(StopLook("Stop", false, "Stop the turn first"), stopLook(turnRuns = true, queued = false, pressedAt = 100_000, now = 130_001))
  }
}
