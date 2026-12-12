package j3.ui.chat

import j3.agents.ToolStatus
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SubagentViewTest {
  private val receipt = "Async agent launched successfully. (This tool result is internal metadata.)\nagentId: a1 (internal ID)\noutput_file: /tmp/a1.output\n"

  private fun launch(key: String, description: String) =
    TranscriptItem.ToolCall(key, description, "think", ToolStatus.DONE, output = receipt, startedAt = 0, endedAt = 1_000, toolName = "Agent", answered = false)

  private fun step(key: String, parent: String, title: String, kind: String, status: ToolStatus = ToolStatus.DONE, startedAt: Long = 2_000, endedAt: Long? = 2_200,
                   toolName: String? = null, report: String? = null, paths: List<String> = emptyList()) =
    TranscriptItem.ToolCall(key, title, kind, status, startedAt = startedAt, endedAt = endedAt, parent = parent, toolName = toolName, report = report, paths = paths)

  private fun row(toolKey: String, description: String, state: BackgroundState = BackgroundState.RUNNING, endedAt: Long? = null, model: String? = null) =
    BackgroundRow("task-$toolKey", description, startedAt = 1_000, state = state, exit = null, endedAt = endedAt, outputPath = "", sessionId = "s",
                  kind = BackgroundKind.SUBAGENT, toolKey = toolKey, model = model)

  /** A turn that started one subagent, and the steps of that subagent after the turn's own words. */
  private val items = listOf(
    TranscriptItem.AgentMessage("t1-m1", "I start a builder."),
    launch("t1-tool-a", "Fix model pick at thread start (#24)"),
    TranscriptItem.ToolCall("t1-tool-own", "ls", "execute", ToolStatus.DONE, startedAt = 1_100, endedAt = 1_200),
    step("t1-tool-s1", "t1-tool-a", "Read /w/AcpAgentConnection.kt", "read", paths = listOf("/w/AcpAgentConnection.kt")),
    step("t1-tool-s2", "t1-tool-a", "Edit /w/ChatViewModel.kt", "edit", paths = listOf("/w/ChatViewModel.kt")),
    step("t1-tool-s3", "t1-tool-a", "./tools/dev-app.sh new-thread codex picker-open", "execute", status = ToolStatus.PENDING, endedAt = null),
  )

  @Test
  fun `the steps of one subagent are its rows of the work log, and nothing of the turn that started it`() {
    val behind = mapOf("t1-tool-a" to row("t1-tool-a", "Fix model pick at thread start (#24)"))
    val agent = subagentOf(items, "t1-tool-a", "/w", "/home", now = 60_000, behind = behind)!!
    assertEquals(3, agent.steps)
    val keys = agent.children.map { workRowKey(it) }
    assertEquals(listOf("t1-tool-s1", "t1-tool-s2", "t1-tool-s3"), keys)
    // The step of a subagent that still runs in the background runs, also when no turn runs.
    assertEquals(StepEnd.RUNNING, (agent.children.last() as WorkRow.Step).line.end)
    // A call that is not there: nothing to show.
    assertNull(subagentOf(items, "t1-tool-gone", "/w", "/home", now = 60_000, behind = behind))
  }

  @Test
  fun `a step of a step of the subagent stays under the step that holds it`() {
    val nested = items + launch("t1-tool-inner", "Look around").copy(parent = "t1-tool-a") + step("t1-tool-n1", "t1-tool-inner", "Read /w/x.kt", "read")
    val agent = subagentOf(nested, "t1-tool-a", "/w", "/home", now = 60_000)!!
    val inner = agent.children.filterIsInstance<WorkRow.Agent>().single()
    assertEquals("t1-tool-inner", inner.line.key)
    assertEquals(listOf("t1-tool-n1"), inner.children.map { workRowKey(it) })
  }

  @Test
  fun `the line under the description says only what the agent sent - the model when it named one, the steps, never tokens`() {
    val names = mapOf("claude-opus-5-5" to "Opus")
    assertEquals("Subagent · Opus · 68 steps", subagentLine("claude-opus-5-5", 68) { names[it] })
    assertEquals("Subagent · claude-fable-5-2 · 1 step", subagentLine("claude-fable-5-2", 1) { names[it] })
    assertEquals("Subagent · 68 steps", subagentLine(null, 68) { names[it] })
    assertEquals("Subagent", subagentLine(null, 0) { names[it] })
    assertFalse(subagentLine("claude-opus-5-5", 68) { names[it] }.contains("token"))
  }

  @Test
  fun `its answer is what it handed back last, and a launch receipt never is one`() {
    assertNull(subagentAnswer(items, "t1-tool-a"))
    val ended = items + step("t1-tool-back", "t1-tool-a", "SubagentHandback", "other", toolName = "SubagentHandback", report = "Reproduced with Claude, Codex and Antigravity.")
    assertEquals("Reproduced with Claude, Codex and Antigravity.", subagentAnswer(ended, "t1-tool-a"))
    // A hand-back of a subagent inside it is not its answer.
    val inner = items + step("t1-tool-x", "t1-tool-other", "SubagentHandback", "other", toolName = "SubagentHandback", report = "not mine")
    assertNull(subagentAnswer(inner, "t1-tool-a"))
    // The receipt as a report: never an answer.
    assertNull(subagentAnswer(items + step("t1-tool-r", "t1-tool-a", "SubagentHandback", "other", toolName = "SubagentHandback", report = receipt), "t1-tool-a"))
  }

  @Test
  fun `a row of the list says how it stands, how long, and its newest step`() {
    val agent = subagentOf(items, "t1-tool-a", "/w", "/home", now = 60_000, behind = mapOf("t1-tool-a" to row("t1-tool-a", "x")))!!
    // A command is named by its program: the row has room for its description.
    assertEquals("Running ./tools/dev-app.sh", newestStep(agent.children))
    assertEquals("Running · 19m · Running ./tools/dev-app.sh", subagentListState(row("t1-tool-a", "x"), 1_000 + 19 * 60_000 + 5_000, "Running ./tools/dev-app.sh"))
    assertEquals("Finished · 5m", subagentListState(row("t1-tool-a", "x", BackgroundState.FINISHED, endedAt = 1_000 + 5 * 60_000), 99_999_999, "Read probe.ts"))
    assertEquals("Running · 4m", subagentListState(row("t1-tool-a", "x"), 1_000 + 4 * 60_000, null))
    assertNull(newestStep(emptyList()))
  }

  @Test
  fun `the box follows the newest step until the user scrolls up, and again when the user is back at the end`() {
    assertTrue(followAfterScroll(following = true, atEnd = true, byUser = false))
    // A new step moved the end away: still following.
    assertTrue(followAfterScroll(following = true, atEnd = false, byUser = false))
    assertFalse(followAfterScroll(following = true, atEnd = false, byUser = true))
    assertFalse(followAfterScroll(following = false, atEnd = false, byUser = false))
    assertTrue(followAfterScroll(following = false, atEnd = true, byUser = true))
  }

  @Test
  fun `the window lists the subagents first when it has two or more, and opens the one that is alone`() {
    assertEquals(SubagentPage.Opened("a"), subagentPage(listOf("a"), opened = null))
    assertEquals(SubagentPage.List, subagentPage(listOf("a", "b"), opened = null))
    assertEquals(SubagentPage.Opened("b"), subagentPage(listOf("a", "b"), opened = "b"))
    // One that left the window: the list again.
    assertEquals(SubagentPage.List, subagentPage(listOf("a", "b"), opened = "c"))
    assertEquals(SubagentPage.None, subagentPage(emptyList(), opened = null))
  }

  @Test
  fun `Codex on the #28 commit - the clock moves the work of a subagent only while it runs`() {
    assertEquals(61L, subagentClock(running = true, now = 61_500))
    assertEquals(0L, subagentClock(running = false, now = 61_500))
    assertEquals(0L, subagentClock(running = false, now = 99_000))
  }

  @Test
  fun `Codex on the #28 commit - the box goes to its answer when the subagent ends, and to the newest step while it follows`() {
    assertEquals(BoxMove.END, boxMove(following = true, running = true, ended = false))
    assertEquals(BoxMove.STAY, boxMove(following = false, running = true, ended = false))
    assertEquals(BoxMove.TOP, boxMove(following = true, running = false, ended = true))
    assertEquals(BoxMove.TOP, boxMove(following = false, running = false, ended = true))
    assertEquals(BoxMove.STAY, boxMove(following = true, running = false, ended = false))
  }

  @Test
  fun `Codex on the #28 commit - an answer longer than is drawn says so when it is shown all`() {
    val long = "x".repeat(RESULT_DRAWN + 10)
    val all = shownAnswer(long, all = true)
    assertEquals(RESULT_DRAWN, all.answer!!.length)
    assertTrue(all.cut)
    assertEquals(long, all.whole)
    val folded = shownAnswer("a\nb\nc\nd\ne\nf\ng\nh", all = false)
    assertTrue(folded.more)
    assertFalse(folded.cut)
  }
}
