package j3.ui.chat

import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveProvider
import j3.sessions.LiveState
import j3.sessions.Owner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The lines of Running now as data (#74 Task 11, board M6), from the thread's live work (#79). */
class RunningNowTest {
  private val owner = Owner(1, "s")
  private val build = ForegroundProcess("tool-1", "npm run build -- --watch", 1_000)
  private fun entry(key: String, what: String, kind: LiveKind = LiveKind.COMMAND, state: LiveState = LiveState.RUNNING, toolKey: String = "tool-$key") =
    LiveEntry(key, "task-$key", kind, LiveProvider.CLAUDE, owner, what, what, 5_000, state, toolKey = toolKey)
  private fun agent(key: String, what: String = "Check $key", state: LiveState = LiveState.RUNNING) = entry(key, what, LiveKind.SUBAGENT, state)
  private val three = listOf(agent("a"), agent("b"), agent("c"))

  private fun lines(foreground: List<ForegroundProcess> = emptyList(), live: List<LiveEntry> = emptyList(), turnRuns: Boolean = false, queued: Boolean = false) =
    runningLines(foreground, live, turnRuns, queued)

  @Test
  fun `a command line says Current turn, the command, its time and running, and its live words have no time`() {
    val line = lines(listOf(build), turnRuns = true).single()
    assertEquals("Current turn, npm run build -- --watch, 1m 04s, running", lineSaid(line, "1m 04s"))
    assertEquals("Current turn, npm run build -- --watch, running", lineSaid(line, null))
    assertEquals(LineMark.Ring to 1_000L, line.mark to line.since)
    assertTrue(line.code)
    // Its command is not known yet: Claude Code calls it Terminal at first.
    val unknown = lines(listOf(ForegroundProcess("t", null, 1_000))).single()
    assertEquals("Current turn, running", lineSaid(unknown, null))
    assertEquals("Show in chat: current turn", buttonName(firstButton(unknown), unknown))
  }

  @Test
  fun `grouped background work says its counts and has no time`() {
    val line = lines(live = three).single()
    assertEquals("Background" to "3 subagents", line.words to line.what)
    assertNull(line.since)
    assertFalse(line.code)
    assertEquals("Background, 3 subagents, running", lineSaid(line, null))
    assertEquals("2 commands", lines(live = listOf(entry("x", "npm run dev"), entry("y", "make"))).single().what)
    assertEquals("1 command and 1 subagent", lines(live = listOf(entry("x", "npm run dev"), agent("a"))).single().what)
    // One line is named by its work, so it is the same line when the work changes.
    assertEquals(line.key, lines(live = three.take(2)).single().key)
  }

  @Test
  fun `a single background task has its words and its time, a command a ring and a subagent the dashed circle`() {
    val command = lines(live = listOf(entry("x", "npm run dev"))).single()
    assertEquals(listOf("npm run dev", 5_000L, LineMark.Ring, true), listOf(command.what, command.since, command.mark, command.code))
    val subagent = lines(live = listOf(agent("a", "Check the tags"))).single()
    assertEquals(listOf("Check the tags", 5_000L, LineMark.Dashed, false), listOf(subagent.what, subagent.since, subagent.mark, subagent.code))
    assertEquals(LineMark.Dashed, lines(live = listOf(entry("x", "npm run dev"), agent("a"))).single().mark)
  }

  @Test
  fun `the commands come first, then the background line, and the count is the commands and the tasks`() {
    val all = lines(listOf(build, build.copy(key = "tool-2")), three, turnRuns = true)
    assertEquals(listOf("tool-1", "tool-2", BACKGROUND_KEY), all.map { it.key })
    assertEquals(5, all.sumOf { it.tasks.size })
    // An entry that ended is no running work, whoever still holds it.
    assertEquals(emptyList<RunningLine>(), lines(live = listOf(entry("x", "make", state = LiveState.ENDED))))
  }

  @Test
  fun `button names say the button and the line`() {
    val (command, background) = lines(listOf(build), three, turnRuns = true)
    assertEquals("Show in chat" to "Details", firstButton(command) to firstButton(background))
    assertEquals("Show in chat: current turn, npm run build -- --watch", buttonName(firstButton(command), command))
    assertEquals("Stop: background, 3 subagents", buttonName("Stop", background))
    assertEquals("Details: background, 3 subagents", buttonName("Details", background))
  }

  @Test
  fun `the background Stop is #79's - it waits for the turn and the queue, and stops while its entries are stopping`() {
    assertEquals(StopLook("Stop", false, "Stop the turn first"), lines(listOf(build), three, turnRuns = true).last().stop)
    assertEquals(StopLook("Stop", false, "Send or remove the queued messages first"), lines(live = three, queued = true).single().stop)
    assertEquals(StopLook("Stop", true, null), lines(live = three).single().stop)
    val stopping = lines(live = three.map { it.copy(state = LiveState.STOPPING) }).single()
    assertEquals(StopLook("Stopping…", false, null) to true, stopping.stop to stopping.stopping)
    assertEquals("Background, 3 subagents, stopping", lineSaid(stopping, null))
    // One of three was stopped from Details: the line still runs, and Stop takes the others.
    val one = lines(live = listOf(three[0].copy(state = LiveState.STOPPING)) + three.drop(1)).single()
    assertEquals(false to true, one.stopping to one.stop.enabled)
    // The turn's own Stop is the composer's: on while the turn runs, also with messages that wait.
    assertEquals(StopLook("Stop", true, null), lines(listOf(build), turnRuns = true, queued = true).single().stop)
  }

  @Test
  fun `a start, an end and stopping are each said once, by the work and not by the line`() {
    val none = emptyList<RunningLine>()
    val first = lines(listOf(build), three.take(1), turnRuns = true)
    assertEquals(listOf("Current turn, npm run build -- --watch, running", "Background, Check a, running"), runningNews(none, first))
    assertEquals(emptyList<String>(), runningNews(first, first))
    // One more subagent: only the new one is said, though the line now counts two.
    val more = lines(listOf(build), three.take(2), turnRuns = true)
    assertEquals(listOf("Background, Check b, running"), runningNews(first, more))
    val stopping = lines(live = listOf(three[0].copy(state = LiveState.STOPPING), three[1]))
    assertEquals(listOf("Current turn, npm run build -- --watch, ended", "Background, Check a, stopping"), runningNews(more, stopping))
    assertEquals(listOf("Background, Check a, ended", "Background, Check b, ended"), runningNews(stopping, none))
    // The Stop did not end it: it runs again, said once.
    val again = lines(live = three.take(2))
    assertEquals(listOf("Background, Check a, running"), runningNews(stopping, again))
    assertEquals(emptyList<String>(), runningNews(again, lines(live = three.take(2))))
    // A command that its agent sent to the background goes on: no end is said.
    val moved = lines(live = listOf(entry("bg", "npm run build -- --watch", toolKey = "tool-1")))
    assertEquals(listOf("Background, npm run build -- --watch, running"), runningNews(lines(listOf(build), turnRuns = true), moved))
  }
}
