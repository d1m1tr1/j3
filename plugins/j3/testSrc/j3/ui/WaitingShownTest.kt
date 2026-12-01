package j3.ui

import j3.agents.AgentEvent
import j3.agents.ToolStatus
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.TranscriptReducer
import j3.ui.chat.WorkRow
import j3.ui.chat.workLog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WaitingShownTest {
  private val minute = 60_000L
  private val now = 1_000_000_000L
  private val user = TranscriptItem.UserMessage("t1-u", "go")

  private fun running(outputAt: Long? = null) =
    TranscriptItem.ToolCall("t1-a", "./installers.cmd -Dintellij.build.target.os=current", "execute", ToolStatus.RUNNING, startedAt = now - 12 * minute, outputAt = outputAt)

  private fun thread(state: ThreadState) = J3Thread("t", "Tidy routes", "/p/sintick-platform", "claude", null, state, null, 0, now, turnStartedAt = now - 12 * minute, branch = "j3/tidy-routes")

  @Test
  fun `a call remembers when its output last changed`() {
    var clock = 100L
    val reducer = TranscriptReducer(1) { clock }
    reducer.apply(AgentEvent.ToolCallStarted("a", "make", "execute"), stopped = false)
    clock = 200
    val first = reducer.apply(AgentEvent.ToolCallUpdated("a", ToolStatus.RUNNING, null, "line 1", null), stopped = false) as TranscriptItem.ToolCall
    assertEquals(100L to 200L, first.startedAt to first.outputAt)
    // The same text again is no new line; a status alone is none either.
    clock = 300
    assertEquals(200L, (reducer.apply(AgentEvent.ToolCallUpdated("a", ToolStatus.RUNNING, null, "line 1", null), stopped = false) as TranscriptItem.ToolCall).outputAt)
    assertEquals(200L, (reducer.apply(AgentEvent.ToolCallUpdated("a", ToolStatus.RUNNING, null, null, null), stopped = false) as TranscriptItem.ToolCall).outputAt)
    clock = 400
    assertEquals(400L, (reducer.apply(AgentEvent.ToolCallUpdated("a", null, null, "line 1\nline 2", null), stopped = false) as TranscriptItem.ToolCall).outputAt)
  }

  @Test
  fun `the row of a command that runs says how long it has said nothing, and no other row does`() {
    fun quiet(item: TranscriptItem.ToolCall, live: Boolean = true) = (workLog(listOf(item), "/w", "/h", now, running = live).second.single() as WorkRow.Step).line.quiet
    assertEquals("no output for 12m", quiet(running()))
    assertEquals("no output for 5m", quiet(running(outputAt = now - 5 * minute - 1)))
    assertNull(quiet(running(outputAt = now - minute)))
    // A command that ended, one whose turn is over, and a call that is no command.
    assertNull(quiet(running().copy(status = ToolStatus.DONE, endedAt = now)))
    assertNull(quiet(running(), live = false))
    assertNull(quiet(running().copy(kind = "read")))
  }

  @Test
  fun `the row of a thread that works says what it runs on a line of its own, and keeps its branch`() {
    // Task Z.10: the waiting line is the third line of the row, and the branch stays under it, with the mark of a worktree.
    val working = thread(ThreadState.WORKING).copy(worktreePath = "/w/tidy-routes")
    val doing = mapOf("t" to ThreadNow.Running("./bazel.cmd test //x", now - 7 * minute))
    val state = threadsPanelState(listOf(working), nowMs = now, doing = doing)
    val row = state.groups.single().rows.single()
    assertEquals(Triple("Running bazel.cmd test · 7m", "j3/tidy-routes", true), Triple(row.waiting, row.subtitle, row.worktree))
    assertEquals(mapOf("t" to "Running bazel.cmd test · 7m"), state.doing)
    // With nothing to say the row has its branch alone.
    val plain = threadsPanelState(listOf(working), nowMs = now).groups.single().rows.single()
    assertEquals(Triple("", "j3/tidy-routes", true), Triple(plain.waiting, plain.subtitle, plain.worktree))
    // A thread that does not work says nothing of what it ran.
    assertEquals("", threadsPanelState(listOf(thread(ThreadState.IDLE)), nowMs = now, doing = doing).groups.single().rows.single().waiting)
  }

  @Test
  fun `the block Now says what the thread does, and a wait for a resource in its place`() {
    val items = listOf(user, running())
    val block = j3.ui.details.now(thread(ThreadState.WORKING), items, now)!!
    assertEquals("Running ./installers.cmd -Dintellij.build.targe… · 12m", block.waiting?.text)
    val facts = j3.ui.details.DetailsFacts(title = "t", threadId = "t", now = block)
    val waits = j3.actions.ThreadResources(waits = listOf(j3.actions.WaitRow("dev-app", "other", "npm run dev", 3 * minute, "Test", holderTitle = "Fix paste")))
    assertEquals("Waiting for dev-app · held by “Fix paste” · 3m", j3.ui.details.withResources(facts, waits) { it }.now?.waiting?.text)
    // An idle thread does nothing.
    assertNull(j3.ui.details.now(thread(ThreadState.IDLE).copy(turnStartedAt = null), items, now))
    // Task Z.10: the time of a command that runs is on the line, apart from its words; and a thread that is idle and
    // waits for a resource says so in Details, where it had no block Now.
    assertEquals(" · 12m", block.waiting?.dim)
    val idle = j3.ui.details.withResources(j3.ui.details.DetailsFacts(title = "t", threadId = "t", now = null), waits) { it }
    assertEquals("Waiting for dev-app · held by “Fix paste” · 3m", idle.now?.waiting?.text)
    assertEquals("Waiting for dev-app · held by “Fix paste” · 3m", idle.now?.summary)
    // Nothing is made up for a thread that waits for nothing, and nothing for a project with no thread.
    assertNull(j3.ui.details.withResources(j3.ui.details.DetailsFacts(title = "t", threadId = "t", now = null), j3.actions.ThreadResources()) { it }.now)
    assertNull(j3.ui.details.withResources(j3.ui.details.DetailsFacts(title = "p", threadId = null, now = null), waits) { it }.now)
  }

  @Test
  fun `the bottom bar says what the thread in front does, and nothing for a file or another thread`() {
    val doing = mapOf("t" to "Running bazel.cmd test · 7m")
    assertEquals("Running bazel.cmd test · 7m", doingShown("t", doing))
    assertEquals("", doingShown("other", doing))
    assertEquals("", doingShown(null, doing))
  }
}
