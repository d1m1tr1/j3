package j3.sessions

import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The rule that says whether subagents alone hold a turn open (spec of part 39, section 5). */
class HeldBySubagentsTest {
  private fun call(key: String, status: ToolStatus = ToolStatus.RUNNING, tool: String = "Bash", parent: String? = null) =
    TranscriptItem.ToolCall(key, "work", "execute", status, toolName = tool, parent = parent)

  private fun behind(task: String = "a1", state: String = "running", kind: String = "subagent") =
    TranscriptItem.Background("bg-$task", task, "t1-tool-9", "Check the docs", "", 0, state = state, kind = kind)

  private val open = call("t2-tool-1", tool = "Agent")

  private fun held(vararg items: TranscriptItem, followed: Set<String> = setOf("a1"), working: Boolean = true, quiet: Long? = HELD_QUIET_MS) =
    heldBySubagents(items.toList(), "t2-", followed, working, quiet, HELD_QUIET_MS)

  @Test
  fun `a turn is held when a subagent runs and the agent itself does nothing`() {
    assertEquals(true, held(open))
    assertEquals(true, held(behind()))
    // The steps of a subagent are its own work, also the steps of one of an earlier turn.
    assertEquals(true, held(open, call("t2-tool-2", parent = "t2-tool-1"), call("t1-tool-3", parent = "t1-tool-9")))
    assertEquals(true, held(open, call("t2-tool-4", ToolStatus.DONE), call("t2-tool-5", ToolStatus.FAILED)))
    // A command in the background is no open call of the agent.
    assertEquals(true, held(behind(), behind("c1", kind = "command"), call("t2-tool-6", ToolStatus.DONE)))
  }

  @Test
  fun `a turn is not held with no subagent that runs`() {
    assertEquals(false, held())
    assertEquals(false, held(open.copy(status = ToolStatus.DONE)))
    assertEquals(false, held(behind(state = "finished")))
    assertEquals(false, held(behind(), followed = emptySet()))
    assertEquals(false, held(behind(kind = "command")))
    // An open call of an earlier turn was cut off with its turn.
    assertEquals(false, held(call("t1-tool-1", tool = "Agent")))
  }

  @Test
  fun `a turn is not held while the agent has a call of its own open`() {
    assertEquals(false, held(open, call("t2-tool-2")))
    assertEquals(false, held(behind(), call("t2-tool-2", ToolStatus.PENDING)))
  }

  @Test
  fun `a turn is not held while something waits for the user`() {
    assertEquals(false, held(open, working = false))
    assertEquals(false, held(open, TranscriptItem.Permission("t2-p", "t2-tool-1", "Run it?", emptyList())))
    assertEquals(false, held(open, TranscriptItem.Question("t2-q", "Which one?", emptyList())))
    assertEquals(true, held(open, TranscriptItem.Question("t2-q", "Which one?", emptyList(), resolved = true)))
  }

  @Test
  fun `a turn is not held before the agent was quiet for the time`() {
    assertEquals(false, held(open, quiet = HELD_QUIET_MS - 1))
    // The agent has said nothing in this turn yet: it thinks about the message.
    assertEquals(false, held(open, quiet = null))
    assertEquals(5_000L, HELD_QUIET_MS)
  }
}
