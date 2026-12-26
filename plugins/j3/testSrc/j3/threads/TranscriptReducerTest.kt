package j3.threads

import j3.agents.AgentEvent
import j3.agents.FileDiff
import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TranscriptReducerTest {
  @Test
  fun `consecutive message chunks grow one item`() {
    var clock = 10L
    val r = TranscriptReducer(1) { clock }
    assertEquals(TranscriptItem.AgentMessage("t1-m1", "He", startedAt = 10L), r.apply(AgentEvent.MessageChunk("He")))
    clock = 25L
    assertEquals(TranscriptItem.AgentMessage("t1-m1", "Hello", startedAt = 10L), r.apply(AgentEvent.MessageChunk("llo")))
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
  fun `#28 - a call keeps the answer that a subagent hands back, and a later update without one keeps it`() {
    val r = TranscriptReducer(1)
    fun said(event: AgentEvent) = (r.apply(event) as TranscriptItem.ToolCall).report
    assertEquals("ok", said(AgentEvent.ToolCallStarted("1", "SubagentHandback", "other", toolName = "SubagentHandback", parent = "a", report = "ok")))
    assertEquals("ok", said(AgentEvent.ToolCallUpdated("1", ToolStatus.DONE, null, "{\"success\":true}", null)))
    assertEquals("better", said(AgentEvent.ToolCallUpdated("1", null, null, null, null, report = "better")))
    assertNull(said(AgentEvent.ToolCallStarted("2", "ls", "execute")))
  }

  @Test
  fun `a call keeps the first description that the agent gives it`() {
    val r = TranscriptReducer(1)
    fun said(event: AgentEvent) = (r.apply(event) as TranscriptItem.ToolCall).description
    assertEquals("Look for a local copy", said(AgentEvent.ToolCallStarted("1", "ls", "execute", description = "Look for a local copy")))
    assertEquals("Look for a local copy", said(AgentEvent.ToolCallUpdated("1", ToolStatus.DONE, null, null, null, description = "Something else")))
    assertEquals("Look for a local copy", said(AgentEvent.ToolCallStarted("1", "ls", "execute", description = "Something else")))
    // Claude says it in an update, after the call.
    assertNull(said(AgentEvent.ToolCallStarted("2", "Terminal", "execute")))
    assertEquals("Write a marker file", said(AgentEvent.ToolCallUpdated("2", null, null, null, null, description = "Write a marker file")))
    assertEquals("Write a marker file", said(AgentEvent.ToolCallUpdated("2", ToolStatus.DONE, null, "ok", null)))
  }

  @Test
  fun `an event that comes late gives its description too, and the one that was sent first stays`() {
    val r = TranscriptReducer(1)
    fun started(id: String, wire: Long) = AgentEvent.ToolCallStarted(id, "ls", "execute", description = "First").also { it.wire = wire }
    fun updated(id: String, wire: Long, text: String?) = AgentEvent.ToolCallUpdated(id, ToolStatus.DONE, null, null, null, description = text).also { it.wire = wire }
    r.applyInOrder(updated("1", 5, null))
    assertEquals("First", r.applyInOrder(started("1", 2))!!.description)
    r.applyInOrder(updated("2", 5, "Second"))
    assertEquals("First", r.applyInOrder(started("2", 2))!!.description)
    // Two that come late, in each order.
    for (order in listOf(listOf(started("3", 2), updated("3", 3, "Second")), listOf(updated("4", 3, "Second"), started("4", 2)))) {
      r.applyInOrder(updated(if (order[0] is AgentEvent.ToolCallStarted) "3" else "4", 5, null))
      assertEquals("First", order.map { r.applyInOrder(it)!! }.last().description)
    }
  }

  @Test
  fun `Codex on 97e830d9ff79 - the description of a call that another reducer hands over stays the first one`() {
    val r = TranscriptReducer(1)
    r.know("1", TranscriptItem.ToolCall("t1-tool-1", "ls", "execute", ToolStatus.RUNNING, description = "First"))
    fun said(wire: Long, text: String) = r.applyInOrder(AgentEvent.ToolCallUpdated("1", null, null, null, null, description = text).also { it.wire = wire })!!.description
    assertEquals("First", said(10, "First"))
    assertEquals("First", said(5, "Second"))
    assertEquals("First", said(11, "Third"))
  }

  @Test
  fun `thoughts and messages are separate runs`() {
    val r = TranscriptReducer(2) { 5L }
    assertEquals(TranscriptItem.Thought("t2-th1", "hm"), r.apply(AgentEvent.ThoughtChunk("hm")))
    assertEquals(TranscriptItem.AgentMessage("t2-m1", "ok", startedAt = 5L), r.apply(AgentEvent.MessageChunk("ok")))
    assertEquals(TranscriptItem.Thought("t2-th2", "again"), r.apply(AgentEvent.ThoughtChunk("again")))
  }

  @Test
  fun `tool updates replace the same item and keep what the update leaves out`() {
    val r = TranscriptReducer(1) { 5L }
    r.apply(AgentEvent.ToolCallStarted("7", "Read file", "read"))
    assertEquals(
      TranscriptItem.ToolCall("t1-tool-7", "Read file", "read", ToolStatus.DONE, "3 lines", null, startedAt = 5, endedAt = 5, answered = false, outputAt = 5),
      r.apply(AgentEvent.ToolCallUpdated("7", ToolStatus.DONE, null, "3 lines", null)),
    )
    assertEquals(
      TranscriptItem.ToolCall("t1-tool-7", "Read file", "read", ToolStatus.DONE, "3 lines", null, startedAt = 5, endedAt = 5, answered = false, outputAt = 5),
      r.apply(AgentEvent.ToolCallUpdated("7", null, null, null, null)),
    )
  }

  @Test
  fun `an update for a tool call that was never started still makes an item`() {
    val item = TranscriptReducer(1) { 5L }.apply(AgentEvent.ToolCallUpdated("9", ToolStatus.RUNNING, "Search", null, null))
    assertEquals(TranscriptItem.ToolCall("t1-tool-9", "Search", "other", ToolStatus.RUNNING, null, null, startedAt = 5, answered = false), item)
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

  private fun tool(item: TranscriptItem?) = item as TranscriptItem.ToolCall

  @Test
  fun `a transcript line written before steps had times, a parent or a tool name still loads`() {
    val old = """{"type":"ToolCall","key":"t1-tool-7","title":"Run make","kind":"execute","status":"DONE","output":"ok"}"""
    val item = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(TranscriptItem.serializer(), old)
    assertEquals(TranscriptItem.ToolCall("t1-tool-7", "Run make", "execute", ToolStatus.DONE, "ok"), item)
    val call = tool(item)
    assertEquals(listOf(null, null, null, null, null, false), listOf(call.startedAt, call.endedAt, call.parent, call.toolName, call.exitCode, call.interrupted))
  }

  @Test
  fun `the start is stamped when a call is first seen and the end when it first completes or fails, each once`() {
    var now = 100L
    val r = TranscriptReducer(1) { now }
    assertEquals(100L to null, tool(r.apply(AgentEvent.ToolCallStarted("7", "Run", "execute"))).let { it.startedAt to it.endedAt })
    now = 200
    assertEquals(100L to null, tool(r.apply(AgentEvent.ToolCallUpdated("7", ToolStatus.RUNNING, null, null, null))).let { it.startedAt to it.endedAt })
    now = 300
    assertEquals(100L to 300L, tool(r.apply(AgentEvent.ToolCallUpdated("7", ToolStatus.DONE, null, "out", null))).let { it.startedAt to it.endedAt })
    now = 400
    // Agents repeat the last status with more output: the end does not move.
    assertEquals(100L to 300L, tool(r.apply(AgentEvent.ToolCallUpdated("7", ToolStatus.DONE, null, "more", null))).let { it.startedAt to it.endedAt })
    assertEquals(100L to 300L, tool(r.apply(AgentEvent.ToolCallUpdated("7", ToolStatus.FAILED, null, null, null))).let { it.startedAt to it.endedAt })
    now = 500
    assertEquals(500L to 500L, tool(r.apply(AgentEvent.ToolCallUpdated("8", ToolStatus.FAILED, "Never announced", null, null))).let { it.startedAt to it.endedAt })
  }

  @Test
  fun `the tool name and the exit code are kept, and an update that has neither changes neither`() {
    val r = TranscriptReducer(1) { 1L }
    assertEquals("Bash", tool(r.apply(AgentEvent.ToolCallStarted("7", "Run", "execute", toolName = "Bash"))).toolName)
    val done = tool(r.apply(AgentEvent.ToolCallUpdated("7", ToolStatus.FAILED, null, null, null, exitCode = 2)))
    assertEquals("Bash" to 2, done.toolName to done.exitCode)
    val later = tool(r.apply(AgentEvent.ToolCallUpdated("7", null, null, "text", null)))
    assertEquals("Bash" to 2, later.toolName to later.exitCode)
    assertNull(tool(r.apply(AgentEvent.ToolCallStarted("8", "Read", "read"))).exitCode)
  }

  @Test
  fun `a child names its parent by the parent's key, also when the parent comes later or never`() {
    val r = TranscriptReducer(2) { 1L }
    r.apply(AgentEvent.ToolCallStarted("agent", "Review", "other", toolName = "Task"))
    assertEquals("t2-tool-agent", tool(r.apply(AgentEvent.ToolCallStarted("c1", "Read", "read", parent = "agent"))).parent)
    // The parent's id comes with an update only.
    r.apply(AgentEvent.ToolCallStarted("c2", "Read", "read"))
    assertEquals("t2-tool-agent", tool(r.apply(AgentEvent.ToolCallUpdated("c2", null, null, null, null, parent = "agent"))).parent)
    // A child before its parent: the key it names is the one the parent gets.
    assertEquals("t2-tool-late", tool(r.apply(AgentEvent.ToolCallStarted("c3", "Read", "read", parent = "late"))).parent)
    assertEquals("t2-tool-late", tool(r.apply(AgentEvent.ToolCallStarted("late", "Implement", "other"))).key)
    assertNull(tool(r.apply(AgentEvent.ToolCallStarted("late", "Implement", "other"))).parent)
    // A parent that never comes is still named: nothing else can have that key.
    assertEquals("t2-tool-ghost", tool(r.apply(AgentEvent.ToolCallStarted("c4", "Read", "read", parent = "ghost"))).parent)
  }

  @Test
  fun `a parent is never from another turn, never the call itself, and does not change once known`() {
    val first = TranscriptReducer(1) { 1L }
    first.apply(AgentEvent.ToolCallStarted("agent", "Review", "other"))
    val second = TranscriptReducer(2) { 1L }
    // The agent reuses the id in the next turn: the child belongs to this turn's call of that id, not to the old one.
    assertEquals("t2-tool-agent", tool(second.apply(AgentEvent.ToolCallStarted("c1", "Read", "read", parent = "agent"))).parent)
    assertNull(tool(second.apply(AgentEvent.ToolCallStarted("self", "Loop", "other", parent = "self"))).parent)
    assertEquals("t2-tool-agent", tool(second.apply(AgentEvent.ToolCallUpdated("c1", null, null, null, null, parent = "other"))).parent)
    assertEquals("t2-tool-agent", tool(second.apply(AgentEvent.ToolCallUpdated("c1", ToolStatus.DONE, null, null, null))).parent)
  }

  @Test
  fun `when the turn ends, every call still open is closed as interrupted, once, and finished ones are left alone`() {
    var now = 10L
    val r = TranscriptReducer(1) { now }
    r.apply(AgentEvent.ToolCallStarted("done", "Read", "read"))
    r.apply(AgentEvent.ToolCallUpdated("done", ToolStatus.DONE, null, null, null))
    r.apply(AgentEvent.ToolCallStarted("pending", "Run", "execute"))
    r.apply(AgentEvent.ToolCallStarted("running", "Build", "execute"))
    r.apply(AgentEvent.ToolCallUpdated("running", ToolStatus.RUNNING, null, "half", null))
    r.apply(AgentEvent.ToolCallStarted("review", "Ready to code?", "switch_mode"))
    now = 70
    val closed = r.close()
    assertEquals(
      listOf(
        TranscriptItem.ToolCall("t1-tool-pending", "Run", "execute", ToolStatus.FAILED, startedAt = 10, endedAt = 70, interrupted = true, answered = false),
        TranscriptItem.ToolCall("t1-tool-running", "Build", "execute", ToolStatus.FAILED, "half", startedAt = 10, endedAt = 70, interrupted = true, answered = false, outputAt = 10),
      ),
      closed.sortedBy { it.key },
    )
    // A plan review is not work that runs: its card says how it ended.
    assertEquals(emptyList<TranscriptItem.ToolCall>(), r.close())
  }

  @Test
  fun `after a Stop a call that ends as failed is interrupted, and one that completes or is a plan review is not`() {
    val r = TranscriptReducer(1) { 10L }
    for (id in listOf("fails", "completes", "failed-before")) r.apply(AgentEvent.ToolCallStarted(id, "Run", "execute"))
    r.apply(AgentEvent.ToolCallStarted("review", "Ready to code?", "switch_mode"))
    r.apply(AgentEvent.ToolCallUpdated("failed-before", ToolStatus.FAILED, null, null, null))
    fun after(id: String, status: ToolStatus) = tool(r.apply(AgentEvent.ToolCallUpdated(id, status, null, null, null), stopped = true))
    assertEquals(listOf(ToolStatus.FAILED, true), after("fails", ToolStatus.FAILED).let { listOf(it.status, it.interrupted) })
    assertEquals(false, after("completes", ToolStatus.DONE).interrupted)
    assertEquals(false, after("failed-before", ToolStatus.FAILED).interrupted)
    assertEquals(false, after("review", ToolStatus.FAILED).interrupted)
    // A call that turns out to be a plan review only afterwards is not interrupted either.
    r.apply(AgentEvent.ToolCallUpdated("late", ToolStatus.FAILED, null, null, null), stopped = true)
    assertEquals(false, tool(r.apply(AgentEvent.ToolCallUpdated("late", null, null, null, null, kind = "switch_mode"), stopped = true)).interrupted)
    assertEquals(false, tool(r.apply(AgentEvent.ToolCallStarted("late", "Ready to code?", "switch_mode"))).interrupted)
    // Said once more with its output, it stays interrupted.
    assertEquals(true, tool(r.apply(AgentEvent.ToolCallUpdated("fails", ToolStatus.FAILED, null, "killed", null))).interrupted)
  }

  @Test
  fun `a call announced again keeps how it ended and what it gave`() {
    var now = 10L
    val r = TranscriptReducer(1) { now }
    // The update came before the announcement, and the announcement is repeated after the end.
    r.apply(AgentEvent.ToolCallUpdated("7", ToolStatus.DONE, null, "out", null, exitCode = 0, parent = "agent"))
    now = 50
    val again = tool(r.apply(AgentEvent.ToolCallStarted("7", "Run make", "execute", paths = listOf("/a"), toolName = "Bash")))
    assertEquals(
      TranscriptItem.ToolCall("t1-tool-7", "Run make", "execute", ToolStatus.DONE, "out", null, listOf("/a"), startedAt = 10, endedAt = 10,
                              parent = "t1-tool-agent", toolName = "Bash", exitCode = 0, answered = false, outputAt = 10),
      again,
    )
    assertEquals(emptyList<TranscriptItem.ToolCall>(), r.close())
    // A plan review stays one when it is announced again as something else.
    r.apply(AgentEvent.ToolCallStarted("p", "Ready to code?", "switch_mode"))
    assertEquals("switch_mode", tool(r.apply(AgentEvent.ToolCallStarted("p", "Edit", "edit"))).kind)
  }

  @Test
  fun `closing the calls goes on when one of them cannot be stored`() {
    val calls = listOf("a", "b", "c").map { TranscriptItem.ToolCall("t1-tool-$it", "Run", "execute", ToolStatus.FAILED, interrupted = true) }
    val stored = ArrayList<String>()
    val failed = storeEach(calls) { if (it.key == "t1-tool-a") throw java.io.IOException("disk full") else if (it.key == "t1-tool-b") error("gone") else stored += it.key }
    assertEquals(listOf("t1-tool-c") to 2, stored to failed)
  }

  @Test
  fun `what a call names is kept only for the agent's own tools for subagents and skills`() {
    val r = TranscriptReducer(1) { 5L }
    assertEquals("codex:codex-rescue", (r.apply(AgentEvent.ToolCallStarted("1", "Check", "think", toolName = "Agent", subject = "codex:codex-rescue")) as TranscriptItem.ToolCall).subject)
    assertNull((r.apply(AgentEvent.ToolCallStarted("2", "ls", "execute", toolName = "Bash", subject = "something")) as TranscriptItem.ToolCall).subject)
    // Named before the tool is known: taken when the tool is said, and only then.
    assertNull((r.apply(AgentEvent.ToolCallStarted("3", "Load", "other", subject = "my-skill")) as TranscriptItem.ToolCall).subject)
    assertEquals("my-skill", (r.apply(AgentEvent.ToolCallUpdated("3", null, null, null, null, toolName = "Skill", subject = "my-skill")) as TranscriptItem.ToolCall).subject)
    assertNull((r.apply(AgentEvent.ToolCallUpdated("4", null, null, null, null, subject = "my-skill")) as TranscriptItem.ToolCall).subject)
  }

  @Test
  fun `the receipt of a subagent that runs in the background is kept as the text of the call, and is not its answer`() {
    // The events of the trial of 2026-12-10, `subagent.jsonl` lines 15 to 23.
    val r = TranscriptReducer(1)
    val call = j3.sessions.subagentEvents().mapNotNull { r.apply(it) }.last() as TranscriptItem.ToolCall
    assertEquals(ToolStatus.DONE, call.status)
    assertEquals(TRIAL_RECEIPT, call.output)
    assertEquals(false, call.answered)
    // The call gets a text of its own later, with a second final update: that is its answer.
    val later = r.apply(AgentEvent.ToolCallUpdated(j3.sessions.AGENT_CALL, ToolStatus.DONE, null, "ok", null, toolName = "Agent")) as TranscriptItem.ToolCall
    assertEquals("ok", later.output)
    assertEquals(true, later.answered)
    // A receipt that comes as the first text of the call, with the end.
    val first = TranscriptReducer(1)
    first.apply(AgentEvent.ToolCallStarted("2", "Check", "think", toolName = "Agent"))
    assertEquals(false, (first.apply(AgentEvent.ToolCallUpdated("2", ToolStatus.DONE, null, "```\n$TRIAL_RECEIPT\n```", null)) as TranscriptItem.ToolCall).answered)
    // A subagent that ends with a text of its own is answered, as before.
    val plain = TranscriptReducer(1)
    plain.apply(AgentEvent.ToolCallStarted("3", "Check", "think", toolName = "Agent"))
    plain.apply(AgentEvent.ToolCallUpdated("3", null, null, "Review the commit.", null))
    assertEquals(true, (plain.apply(AgentEvent.ToolCallUpdated("3", ToolStatus.DONE, null, "No findings.", null)) as TranscriptItem.ToolCall).answered)
  }

  @Test
  fun `Codex on 3a249c42e123 - a receipt is not the answer also when the text of the call changed before it`() {
    // The text of the call changed one time before the receipt: what the subagent was asked came in two forms.
    val r = TranscriptReducer(1)
    r.apply(AgentEvent.ToolCallStarted("1", "Check", "think", toolName = "Agent"))
    r.apply(AgentEvent.ToolCallUpdated("1", null, null, "Review", null))
    assertEquals(true, (r.apply(AgentEvent.ToolCallUpdated("1", null, null, "Review the commit.", null)) as TranscriptItem.ToolCall).answered)
    val launched = r.apply(AgentEvent.ToolCallUpdated("1", ToolStatus.DONE, null, TRIAL_RECEIPT, null)) as TranscriptItem.ToolCall
    assertEquals(TRIAL_RECEIPT, launched.output)
    assertEquals(false, launched.answered)
    // An update with no text leaves it so, and a text of its own is the answer.
    assertEquals(false, (r.apply(AgentEvent.ToolCallUpdated("1", ToolStatus.DONE, null, null, null)) as TranscriptItem.ToolCall).answered)
    assertEquals(true, (r.apply(AgentEvent.ToolCallUpdated("1", ToolStatus.DONE, null, "No findings.", null)) as TranscriptItem.ToolCall).answered)
  }

  @Test
  fun `the text of a subagent's call is its answer only once it has changed, or came with its end`() {
    val r = TranscriptReducer(1) { 5L }
    r.apply(AgentEvent.ToolCallStarted("1", "Check", "think", toolName = "Agent"))
    fun update(id: String, status: ToolStatus?, output: String?) = r.apply(AgentEvent.ToolCallUpdated(id, status, null, output, null)) as TranscriptItem.ToolCall
    // What it was asked, said twice as agents do.
    assertEquals(false, update("1", null, "the prompt").answered)
    assertEquals(false, update("1", ToolStatus.RUNNING, "the prompt").answered)
    assertEquals("the answer" to true, update("1", ToolStatus.DONE, "the answer").let { it.output to it.answered })
    // Ended without a word: the text is still what it was asked.
    r.apply(AgentEvent.ToolCallStarted("2", "Check", "think", toolName = "Agent"))
    update("2", null, "the prompt")
    assertEquals("the prompt" to false, update("2", ToolStatus.FAILED, null).let { it.output to it.answered })
    // An agent that never sends what it asked: the text that comes with the end is the answer.
    r.apply(AgentEvent.ToolCallStarted("3", "Check", "think", toolName = "Agent"))
    assertEquals(true, update("3", ToolStatus.DONE, "the answer").answered)
    // The answer first and the end after it.
    r.apply(AgentEvent.ToolCallStarted("4", "Check", "think", toolName = "Agent"))
    update("4", null, "the prompt")
    update("4", null, "the answer")
    assertEquals(true, update("4", ToolStatus.DONE, null).answered)
  }

  @Test
  fun `an output longer than the limit keeps its start and its end and counts what it left out`() {
    val r = TranscriptReducer(1)
    val text = "a".repeat(250_000) + "z".repeat(250_000)
    val output = (r.apply(AgentEvent.ToolCallUpdated("7", ToolStatus.DONE, null, text, null)) as TranscriptItem.ToolCall).output!!
    val mark = "\n[j3: 300,035 characters left out]\n"
    assertEquals(200_000, output.length)
    assertEquals("a".repeat(100_000) + mark + "z".repeat(100_000 - mark.length), output)
    val kept = output.length - mark.length
    assertEquals(text.length - kept, 300_035)
  }

  @Test
  fun `an output that grows chunk by chunk keeps one mark, its start, and its current end`() {
    val r = TranscriptReducer(1)
    val sb = StringBuilder()
    var n = 0
    repeat(10) {
      repeat(7_000) { sb.append("line ${n++}\n") }
      val output = (r.apply(AgentEvent.ToolCallUpdated("7", ToolStatus.RUNNING, null, sb.toString(), null)) as TranscriptItem.ToolCall).output!!
      assertEquals(true, output.length <= OUTPUT_MAX_CHARS)
      assertEquals(true, output.startsWith("line 0\n"))
      assertEquals(true, output.endsWith("line ${n - 1}\n"))
      if (sb.length > OUTPUT_MAX_CHARS) {
        val mark = Regex("""\[j3: ([\d,]+) characters left out]""").findAll(output).toList()
        assertEquals(1, mark.size)
        assertEquals(sb.length - (output.length - mark.single().value.length - 2), mark.single().groupValues[1].replace(",", "").toInt())
      }
    }
  }

  @Test
  fun `a diff of a file larger than the limit keeps the path and says so`() {
    val r = TranscriptReducer(1)
    val big = "x".repeat(DIFF_SIDE_MAX_CHARS + 1)
    val item = r.apply(AgentEvent.ToolCallUpdated("7", ToolStatus.DONE, null, null, FileDiff("a/B.kt", "old", big))) as TranscriptItem.ToolCall
    assertEquals(FileDiff("a/B.kt", null, null, tooLarge = true), item.diff)
    val small = r.apply(AgentEvent.ToolCallUpdated("8", ToolStatus.DONE, null, null, FileDiff("c.kt", "a", "b"))) as TranscriptItem.ToolCall
    assertEquals(FileDiff("c.kt", "a", "b"), small.diff)
  }

  @Test
  fun `the keys of an own turn have a part`() {
    val r = TranscriptReducer(3, part = 2)
    val keys = listOf(
      r.apply(AgentEvent.MessageChunk("a")),
      r.apply(AgentEvent.ThoughtChunk("b")),
      r.apply(AgentEvent.PlanUpdated(emptyList())),
      r.notice("c", isError = false),
      r.apply(AgentEvent.ToolCallStarted("x", "Read", "read")),
    ).map { it!!.key }
    assertEquals(listOf("t3-o2-m1", "t3-o2-th1", "t3-o2-plan", "t3-o2-n1", "t3-o2-tool-x"), keys)
    // A request and a call under another call name their call with the same part.
    val request = r.apply(AgentEvent.PermissionAsked("r1", "x", "Run it?", listOf(PermissionChoice("allow", "Allow", true)))) as TranscriptItem.Permission
    assertEquals("t3-o2-tool-x", request.toolCallKey)
    assertEquals("t3-o2-tool-x", (r.apply(AgentEvent.ToolCallStarted("y", "Read", "read", parent = "x")) as TranscriptItem.ToolCall).parent)
    assertEquals(listOf("t3-o2-tool-x", "t3-o2-tool-y"), r.close().map { it.key }.sorted())
  }

  @Test
  fun `with no part the keys are as before`() {
    for (r in listOf(TranscriptReducer(3), TranscriptReducer(3, part = 0))) {
      val keys = listOf(
        r.apply(AgentEvent.MessageChunk("a")),
        r.apply(AgentEvent.ThoughtChunk("b")),
        r.apply(AgentEvent.PlanUpdated(emptyList())),
        r.notice("c", isError = false),
        r.apply(AgentEvent.ToolCallStarted("x", "Read", "read")),
      ).map { it!!.key }
      assertEquals(listOf("t3-m1", "t3-th1", "t3-plan", "t3-n1", "t3-tool-x"), keys)
    }
  }

  @Test
  fun `the part of a key is read only at its place after the turn`() {
    assertEquals(2, ownPart("t3-o2-m1"))
    assertEquals(12, ownPart("t10-o12-tool-x"))
    assertNull(ownPart("t3-m1"))
    assertNull(ownPart("t3-tool-o2-x"))
    assertNull(ownPart("t3-o-m1"))
    assertNull(ownPart("t3-o2"))
    assertNull(ownPart("perm-t3-o2-m1"))
  }

  @Test
  fun `the next part of a turn is one more than its highest part`() {
    val user = TranscriptItem.UserMessage("t3-u", "go")
    assertEquals(1, nextOwnPart(emptyList(), 3))
    assertEquals(1, nextOwnPart(listOf(user, TranscriptItem.AgentMessage("t3-m1", "a")), 3))
    val parts = listOf(user, TranscriptItem.AgentMessage("t3-o1-m1", "a"), TranscriptItem.AgentMessage("t3-o2-m1", "b"))
    assertEquals(3, nextOwnPart(parts, 3))
    // The parts of another turn do not count, and a turn whose number starts with the same digit is another turn.
    assertEquals(1, nextOwnPart(parts, 4))
    assertEquals(1, nextOwnPart(listOf(TranscriptItem.AgentMessage("t31-o5-m1", "a")), 3))
    // A tool call whose id looks like a part is none.
    assertEquals(1, nextOwnPart(listOf(TranscriptItem.AgentMessage("t3-tool-o7-x", "a")), 3))
  }

  @Test
  fun `the head of a key of a tool call is its turn and its part`() {
    assertEquals(1 to 0, headOf("t1-tool-x"))
    assertEquals(3 to 2, headOf("t3-o2-tool-x"))
    assertEquals(12 to 0, headOf("t12-tool-toolu_01-tool-x"))
    assertNull(headOf("bg-t1-tool-x"))
    assertNull(headOf("t1-m1"))
    assertNull(headOf("t1-o2-m1"))
    assertNull(headOf("t-tool-x"))
    assertNull(headOf("perm-t1-tool-x"))
  }

  @Test
  fun `a reducer gives the key of a call, and changes a stored call that it was told of`() {
    val r = TranscriptReducer(1)
    assertEquals("t1-tool-c1", r.keyOf("c1"))
    assertEquals("t3-o2-tool-c1", TranscriptReducer(3, part = 2).keyOf("c1"))
    val stored = TranscriptItem.ToolCall(
      "t1-tool-c1", "sleep 12", "execute", ToolStatus.PENDING, startedAt = 5, parent = "t1-tool-agent", toolName = "Bash", answered = false, command = "sleep 12",
    )
    r.know("c1", stored)
    val ended = r.apply(AgentEvent.ToolCallUpdated("c1", ToolStatus.DONE, null, "ok", null)) as TranscriptItem.ToolCall
    assertEquals(stored.copy(status = ToolStatus.DONE, output = "ok", endedAt = ended.endedAt, outputAt = ended.outputAt), ended)
    assertEquals(listOf("sleep 12", "execute", "sleep 12", "t1-tool-agent"), listOf(ended.title, ended.kind, ended.command, ended.parent))
    // A call that the reducer has is not replaced.
    r.know("c1", stored.copy(title = "another"))
    assertEquals("sleep 12", (r.apply(AgentEvent.ToolCallUpdated("c1", null, null, null, null)) as TranscriptItem.ToolCall).title)
    assertEquals(ToolStatus.DONE, (r.apply(AgentEvent.ToolCallUpdated("c1", null, null, null, null)) as TranscriptItem.ToolCall).status)
    // A stored call that is open is closed with the calls of the reducer.
    val other = TranscriptReducer(1)
    other.know("c2", stored.copy(key = "t1-tool-c2"))
    assertEquals(listOf("t1-tool-c2" to true), other.close().map { it.key to it.interrupted })
  }

  private fun started(wire: Long) =
    AgentEvent.ToolCallStarted("c1", "sleep 12", "execute", listOf("/p/a"), toolName = "Bash", parent = "agent", command = "sleep 12").also { it.wire = wire }

  private fun updated(wire: Long, status: ToolStatus? = null, output: String? = null, title: String? = null) =
    AgentEvent.ToolCallUpdated("c1", status, title, output, null).also { it.wire = wire }

  @Test
  fun `an event that is older than the last one of its call gives only what no later event said`() {
    val r = TranscriptReducer(1)
    val ended = r.applyInOrder(updated(9, ToolStatus.DONE, "all"))!!
    assertEquals("Tool", ended.title)
    val named = r.applyInOrder(started(1))!!
    assertEquals(
      ended.copy(title = "sleep 12", kind = "execute", paths = listOf("/p/a"), toolName = "Bash", parent = "t1-tool-agent", command = "sleep 12"), named,
    )
    // The status and the output of a later event stay. An event of no call gives nothing.
    assertEquals(named, r.applyInOrder(updated(2, ToolStatus.RUNNING, "part")))
    assertNull(r.applyInOrder(AgentEvent.MessageChunk("a")))
  }

  @Test
  fun `Codex on 7d4493385cb6 - of the older events the newest that says a thing counts, in each order of reading`() {
    val wire = listOf(started(1), updated(2, ToolStatus.RUNNING, "part"), updated(3, output = "full"), updated(4, ToolStatus.DONE), updated(5, title = "slept"))
    fun orders(of: List<AgentEvent>): List<List<AgentEvent>> = if (of.isEmpty()) listOf(emptyList()) else of.flatMap { first -> orders(of - first).map { listOf(first) + it } }
    for (order in orders(wire)) {
      val r = TranscriptReducer(1)
      val last = order.map { r.applyInOrder(it)!! }.last()
      val said = listOf(last.status, last.output, last.title, last.kind, last.interrupted, last.endedAt != null, last.command, last.parent)
      assertEquals(listOf(ToolStatus.DONE, "full", "slept", "execute", false, true, "sleep 12", "t1-tool-agent"), said, "$order")
      assertEquals(emptyList<TranscriptItem.ToolCall>(), r.close())
    }
  }

  @Test
  fun `Codex on 7d4493385cb6 - a call that was closed takes the end that is read later, and no event opens it again`() {
    val r = TranscriptReducer(1)
    r.applyInOrder(started(1))
    val closed = r.close().single()
    assertEquals(ToolStatus.FAILED to true, closed.status to closed.interrupted)
    val still = r.applyInOrder(updated(2, ToolStatus.RUNNING, "part"))!!
    assertEquals(listOf(ToolStatus.FAILED, true, closed.endedAt, "part"), listOf(still.status, still.interrupted, still.endedAt, still.output))
    val done = r.applyInOrder(updated(3, ToolStatus.DONE, "full"))!!
    assertEquals(listOf(ToolStatus.DONE, false, "full"), listOf(done.status, done.interrupted, done.output))
  }

  @Test
  fun `the end of background work leaves no row of its own`() {
    val ended = j3.agents.AgentEvent.BackgroundEnded("task", BackgroundState.GONE)
    assertEquals(null, TranscriptReducer(1).apply(ended))
  }
}
