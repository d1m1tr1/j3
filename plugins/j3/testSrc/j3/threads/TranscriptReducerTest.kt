package j3.threads

import j3.agents.AgentEvent
import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TranscriptReducerTest {
  @Test
  fun `consecutive message chunks grow one item`() {
    val r = TranscriptReducer(1)
    assertEquals(TranscriptItem.AgentMessage("t1-m1", "He"), r.apply(AgentEvent.MessageChunk("He")))
    assertEquals(TranscriptItem.AgentMessage("t1-m1", "Hello"), r.apply(AgentEvent.MessageChunk("llo")))
  }

  @Test
  fun `a tool call between messages starts a new message item`() {
    val r = TranscriptReducer(1)
    val keys = listOf(
      r.apply(AgentEvent.MessageChunk("a")),
      r.apply(AgentEvent.ToolCallStarted("7", "Read", "read")),
      r.apply(AgentEvent.MessageChunk("b")),
    ).map { it!!.key }
    assertEquals(listOf("t1-m1", "t1-tool-7", "t1-m2"), keys)
  }

  @Test
  fun `thoughts and messages are separate runs`() {
    val r = TranscriptReducer(2)
    assertEquals(TranscriptItem.Thought("t2-th1", "hm"), r.apply(AgentEvent.ThoughtChunk("hm")))
    assertEquals(TranscriptItem.AgentMessage("t2-m1", "ok"), r.apply(AgentEvent.MessageChunk("ok")))
    assertEquals(TranscriptItem.Thought("t2-th2", "again"), r.apply(AgentEvent.ThoughtChunk("again")))
  }

  @Test
  fun `tool updates replace the same item and keep what the update leaves out`() {
    val r = TranscriptReducer(1)
    r.apply(AgentEvent.ToolCallStarted("7", "Read file", "read"))
    assertEquals(
      TranscriptItem.ToolCall("t1-tool-7", "Read file", "read", ToolStatus.DONE, "3 lines", null),
      r.apply(AgentEvent.ToolCallUpdated("7", ToolStatus.DONE, null, "3 lines", null)),
    )
    assertEquals(
      TranscriptItem.ToolCall("t1-tool-7", "Read file", "read", ToolStatus.DONE, "3 lines", null),
      r.apply(AgentEvent.ToolCallUpdated("7", null, null, null, null)),
    )
  }

  @Test
  fun `an update for a tool call that was never started still makes an item`() {
    val item = TranscriptReducer(1).apply(AgentEvent.ToolCallUpdated("9", ToolStatus.RUNNING, "Search", null, null))
    assertEquals(TranscriptItem.ToolCall("t1-tool-9", "Search", "other", ToolStatus.RUNNING, null, null), item)
  }

  @Test
  fun `ten thousand chunks make one item`() {
    val r = TranscriptReducer(1)
    val keys = HashSet<String>()
    var last: TranscriptItem? = null
    repeat(10_000) { last = r.apply(AgentEvent.MessageChunk("x")); keys += last!!.key }
    assertEquals(setOf("t1-m1"), keys)
    assertEquals(10_000, (last as TranscriptItem.AgentMessage).text.length)
  }

  @Test
  fun `permission asked makes an unresolved permission item`() {
    val choices = listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))
    assertEquals(
      TranscriptItem.Permission("perm-r1", "t1-tool-7", "Run it?", choices, null, false),
      TranscriptReducer(1).apply(AgentEvent.PermissionAsked("r1", "7", "Run it?", choices)),
    )
  }

  @Test
  fun `failed makes an error notice with the message and turn ended makes nothing`() {
    val r = TranscriptReducer(3)
    assertEquals(TranscriptItem.Notice("t3-n1", "Agent process exited (code 1)", true), r.apply(AgentEvent.Failed("Agent process exited (code 1)")))
    assertNull(r.apply(AgentEvent.TurnEnded("end_turn")))
  }

  @Test
  fun `a question is an item of its own, and a notice from the connection is a quiet line`() {
    val r = TranscriptReducer(2)
    val fields = listOf(j3.agents.QuestionField("q", "Which?", freeText = true))
    assertEquals(TranscriptItem.Question("question-r1", "Pick one", fields), r.apply(AgentEvent.QuestionAsked("r1", null, "Pick one", fields)))
    assertNull(r.apply(AgentEvent.QuestionWithdrawn("r1")))
    assertEquals(TranscriptItem.Notice("t2-n1", "Declined.", isError = false), r.apply(AgentEvent.Notice("Declined.")))
  }

  @Test
  fun `a tool call takes the kind a later update gives it, and a plan review stays one`() {
    val r = TranscriptReducer(1)
    r.apply(AgentEvent.ToolCallStarted("1", "Tool", "other"))
    val updated = r.apply(AgentEvent.ToolCallUpdated("1", null, null, null, null, kind = "switch_mode")) as TranscriptItem.ToolCall
    assertEquals("switch_mode", updated.kind)
    // No later update makes it an ordinary tool call again: no mode may then answer its request.
    val again = r.apply(AgentEvent.ToolCallUpdated("1", null, null, null, null, kind = "edit")) as TranscriptItem.ToolCall
    assertEquals("switch_mode", again.kind)
    val unchanged = r.apply(AgentEvent.ToolCallUpdated("1", ToolStatus.DONE, null, null, null)) as TranscriptItem.ToolCall
    assertEquals("switch_mode", unchanged.kind)
    r.apply(AgentEvent.ToolCallStarted("2", "Read", "read"))
    assertEquals("edit", (r.apply(AgentEvent.ToolCallUpdated("2", null, null, null, null, kind = "edit")) as TranscriptItem.ToolCall).kind)
  }
}
