package j3.threads

import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SubagentsTest {
  private fun tool(id: String, title: String, status: ToolStatus, parent: String? = null, toolName: String? = null, interrupted: Boolean = false, turn: Int = 1) =
    TranscriptItem.ToolCall("t$turn-tool-$id", title, "other", status, startedAt = 1_000, endedAt = if (status == ToolStatus.DONE || status == ToolStatus.FAILED) 5_000 else null,
                            parent = parent?.let { "t$turn-tool-$it" }, toolName = toolName, interrupted = interrupted)

  private fun ask(id: String, resolved: Boolean = false) =
    TranscriptItem.Permission("perm-$id", "t1-tool-$id", "Run?", listOf(PermissionChoice("allow", "Allow", true)), resolved = resolved)

  private fun states(vararg items: TranscriptItem) = subagentsOf(items.toList(), "t1-").map { it.key.removePrefix("t1-tool-") to it.state }

  @Test
  fun `a subagent is a call the agent names so, or one another call names as its parent`() {
    val found = subagentsOf(listOf(
      tool("a", "Review the clone code", ToolStatus.RUNNING, toolName = "Task"),
      tool("a1", "Read", ToolStatus.DONE, parent = "a"),
      // The child came first, and the agent gives the launching call no name.
      tool("b1", "Read", ToolStatus.DONE, parent = "b"),
      tool("b", "Implement the plan", ToolStatus.DONE),
      tool("c", "ls", ToolStatus.DONE),
      // A step whose parent never arrived is nobody's subagent, and makes none.
      tool("d1", "Read", ToolStatus.DONE, parent = "gone"),
    ), "t1-")
    assertEquals(listOf(
      SubagentInfo("t1-tool-a", "Review the clone code", null, SubagentState.RUNNING, 1_000, null),
      SubagentInfo("t1-tool-b", "Implement the plan", null, SubagentState.DONE, 1_000, 5_000),
    ), found)
  }

  @Test
  fun `the state says running, waiting, done or failed`() {
    assertEquals(listOf("a" to SubagentState.RUNNING), states(tool("a", "x", ToolStatus.PENDING, toolName = "Task")))
    assertEquals(listOf("a" to SubagentState.FAILED), states(tool("a", "x", ToolStatus.FAILED, toolName = "Agent")))
    // Cut off by the end of the turn: it did not fail by itself.
    assertEquals(listOf("a" to SubagentState.DONE), states(tool("a", "x", ToolStatus.FAILED, toolName = "Task", interrupted = true)))
    // A step of it asks, or the launch itself does.
    assertEquals(listOf("a" to SubagentState.WAITING), states(tool("a", "x", ToolStatus.RUNNING, toolName = "Task"), tool("a1", "ls", ToolStatus.PENDING, parent = "a"), ask("a1")))
    assertEquals(listOf("a" to SubagentState.WAITING), states(tool("a", "x", ToolStatus.PENDING, toolName = "Task"), ask("a")))
    assertEquals(listOf("a" to SubagentState.RUNNING), states(tool("a", "x", ToolStatus.RUNNING, toolName = "Task"), tool("a1", "ls", ToolStatus.PENDING, parent = "a"), ask("a1", resolved = true)))
    // A request of a step two levels down reaches every subagent above it.
    assertEquals(
      listOf("a" to SubagentState.WAITING, "b" to SubagentState.WAITING),
      states(tool("a", "x", ToolStatus.RUNNING, toolName = "Task"), tool("b", "y", ToolStatus.RUNNING, parent = "a", toolName = "Task"), tool("b1", "ls", ToolStatus.PENDING, parent = "b"), ask("b1")),
    )
  }

  @Test
  fun `only the calls of the turn count, and a long task is cut`() {
    val found = subagentsOf(listOf(
      tool("a", "old", ToolStatus.DONE, toolName = "Task", turn = 1),
      tool("a", "x".repeat(5_000), ToolStatus.RUNNING, toolName = "Task", turn = 2),
    ), "t2-")
    assertEquals(listOf("t2-tool-a"), found.map { it.key })
    assertEquals(200, found.single().task.length)
  }

  @Test
  fun `calls that name each other as parent end the search`() {
    assertEquals(2, subagentsOf(listOf(tool("a", "x", ToolStatus.RUNNING, parent = "b"), tool("b", "y", ToolStatus.RUNNING, parent = "a"), ask("a")), "t1-").size)
  }

  @Test
  fun `after the turn the subagents stay only when one failed or waits, otherwise their number does`() {
    val done = SubagentInfo("a", "x", state = SubagentState.DONE)
    assertEquals(emptyList<SubagentInfo>() to 2, subagentsAfterTurn(listOf(done, done.copy(key = "b"))))
    val failed = listOf(done, done.copy(key = "b", state = SubagentState.FAILED))
    assertEquals(failed to 0, subagentsAfterTurn(failed))
    val waiting = listOf(done.copy(state = SubagentState.WAITING))
    assertEquals(waiting to 0, subagentsAfterTurn(waiting))
    assertEquals(emptyList<SubagentInfo>() to 0, subagentsAfterTurn(emptyList()))
  }

  @Test
  fun `a subagent that is said to be done while a step of it still asks waits`() {
    assertEquals(listOf("a" to SubagentState.WAITING), states(tool("a", "x", ToolStatus.DONE, toolName = "Task"), tool("a1", "ls", ToolStatus.PENDING, parent = "a"), ask("a1")))
    assertEquals(listOf("a" to SubagentState.WAITING), states(tool("a", "x", ToolStatus.FAILED, toolName = "Task"), tool("a1", "ls", ToolStatus.PENDING, parent = "a"), ask("a1")))
  }

  @Test
  fun `a request reaches every subagent above it, however many there are`() {
    val chain = (0 until 40).map { n -> tool("s$n", "level $n", ToolStatus.RUNNING, parent = if (n == 0) null else "s${n - 1}", toolName = "Task") }
    val found = subagentsOf(chain + tool("leaf", "ls", ToolStatus.PENDING, parent = "s39") + ask("leaf"), "t1-")
    assertEquals(40, found.size)
    assertEquals(setOf(SubagentState.WAITING), found.map { it.state }.toSet())
  }
}
