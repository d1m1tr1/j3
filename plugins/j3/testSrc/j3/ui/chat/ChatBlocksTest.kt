package j3.ui.chat

import j3.agents.FileDiff
import j3.agents.PermissionChoice
import j3.agents.PlanEntry
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatBlocksTest {
  private fun user(n: Int) = TranscriptItem.UserMessage("t$n-u", "do it")
  private fun message(key: String) = TranscriptItem.AgentMessage(key, "text")
  private fun tool(id: String, diffPath: String? = null) =
    TranscriptItem.ToolCall("t1-tool-$id", "Tool $id", "edit", ToolStatus.DONE, null, diffPath?.let { FileDiff(it, "a", "b") })
  private fun permission(id: String, resolved: Boolean) =
    TranscriptItem.Permission("perm-$id", "t1-tool-x", "Run?", listOf(PermissionChoice("allow", "Allow", true)), if (resolved) "allow" else null, resolved)

  private fun kinds(blocks: List<ChatBlock>) = blocks.map { if (it is ChatBlock.Activity) "Activity(${it.steps.size})" else (it as ChatBlock.Single).item::class.simpleName }

  @Test
  fun `tool calls between two messages become one activity`() {
    val blocks = chatBlocks(listOf(user(1), message("t1-m1"), tool("1"), tool("2"), message("t1-m2")), turnRunning = false)
    assertEquals(listOf("UserMessage", "AgentMessage", "Activity(2)", "AgentMessage"), kinds(blocks))
  }

  @Test
  fun `thoughts and plans belong to the activity`() {
    val items = listOf(user(1), TranscriptItem.Thought("t1-th1", "hm"), TranscriptItem.Plan("t1-plan", listOf(PlanEntry("a", false))), tool("1"), message("t1-m1"))
    assertEquals(listOf("UserMessage", "Activity(3)", "AgentMessage"), kinds(chatBlocks(items, turnRunning = false)))
  }

  @Test
  fun `in Plan mode a step list that has no review is one card after the work of its turn, and in Normal mode it stays in the log`() {
    val steps = TranscriptItem.Plan("t1-plan", listOf(PlanEntry("Read", true), PlanEntry("Write", false)))
    val items = listOf(user(1), TranscriptItem.Thought("t1-th1", "hm"), steps, tool("1"), message("t1-m1"))
    fun shape(blocks: List<ChatBlock>) = blocks.map { if (it is ChatBlock.PlanSteps) "PlanSteps(${it.steps.size})" else if (it is ChatBlock.Activity) "Activity(${it.steps.size})" else (it as ChatBlock.Single).item::class.simpleName }
    assertEquals(listOf("UserMessage", "Activity(3)", "AgentMessage"), shape(chatBlocks(items, turnRunning = false)))
    // The card stands after the work log, before what the agent said at the end. The log keeps its row.
    val planning = chatBlocks(items, turnRunning = false, planMode = true)
    assertEquals(listOf("UserMessage", "Activity(3)", "PlanSteps(2)", "AgentMessage"), shape(planning))
    assertEquals(listOf(PlanEntry("Read", true), PlanEntry("Write", false)), planning.filterIsInstance<ChatBlock.PlanSteps>().single().steps)
    // Once: the newest list of the thread, and no card for an older turn's.
    val two = items + listOf(user(2), TranscriptItem.Plan("t2-plan", listOf(PlanEntry("Read", true), PlanEntry("Write", true), PlanEntry("Test", false))), tool("2"))
    assertEquals(listOf("UserMessage", "Activity(3)", "AgentMessage", "UserMessage", "Activity(2)", "PlanSteps(3)"), shape(chatBlocks(two, turnRunning = true, planMode = true)))
    // A plan review is the card of its plan: no second card of steps.
    val reviewed = items + listOf(
      TranscriptItem.ToolCall("t1-tool-r", "Ready?", "switch_mode", ToolStatus.PENDING, output = "1. One"),
      TranscriptItem.Permission("review-1", "t1-tool-r", "Ready?", listOf(PermissionChoice("yes", "Yes", true)), kind = "switch_mode"),
    )
    assertTrue(chatBlocks(reviewed, turnRunning = true, planMode = true).none { it is ChatBlock.PlanSteps })
    // A plan that was approved earlier does not hide the step list of a new planning in a later turn.
    val approved = items + listOf(
      TranscriptItem.ToolCall("t1-tool-r", "Ready?", "switch_mode", ToolStatus.PENDING, output = "1. One"),
      TranscriptItem.Permission("review-1", "t1-tool-r", "Ready?", listOf(PermissionChoice("yes", "Yes", true)), "yes", true, kind = "switch_mode"),
      user(2), TranscriptItem.Plan("t2-plan", listOf(PlanEntry("New", false))), tool("2"),
    )
    assertEquals(listOf(PlanEntry("New", false)), chatBlocks(approved, turnRunning = true, planMode = true).filterIsInstance<ChatBlock.PlanSteps>().single().steps)
    // The words of the card: the steps, numbered.
    assertEquals("1. Read\n2. Write", planStepsMarkdown(listOf(PlanEntry("Read", true), PlanEntry("Write\nand more", false))))
  }

  @Test
  fun `a permission that waits is part of the activity, where the log shows its card`() {
    val blocks = chatBlocks(listOf(user(1), tool("1"), permission("a", resolved = false), tool("2")), turnRunning = true)
    assertEquals(listOf("UserMessage", "Activity(3)"), kinds(blocks))
    assertEquals(listOf("UserMessage", "Activity(1)"), kinds(chatBlocks(listOf(user(1), permission("a", resolved = false)), turnRunning = true)))
  }

  @Test
  fun `what the agent says between steps is part of the activity, and what it says after the last step is not`() {
    val items = listOf(user(1), message("t1-m1"), tool("1"), message("t1-m2"), message("t1-m3"), tool("2"), message("t1-m4"))
    val blocks = chatBlocks(items, turnRunning = false)
    assertEquals(listOf("UserMessage", "AgentMessage", "Activity(4)", "AgentMessage"), kinds(blocks))
    assertEquals(listOf("t1-tool-1", "t1-m2", "t1-m3", "t1-tool-2"), (blocks[2] as ChatBlock.Activity).steps.map { it.key })
    // A notice, a question and the user's next message end the activity: what was said before them stays outside it.
    val cut = listOf(user(1), tool("1"), message("t1-m1"), TranscriptItem.Notice("t1-n1", "Stopped.", false), tool("2"))
    assertEquals(listOf("UserMessage", "Activity(1)", "AgentMessage", "Notice", "Activity(1)"), kinds(chatBlocks(cut, turnRunning = false)))
  }

  @Test
  fun `a resolved permission joins the activity`() {
    val blocks = chatBlocks(listOf(user(1), tool("1"), permission("a", resolved = true), tool("2"), message("t1-m1")), turnRunning = false)
    assertEquals(listOf("UserMessage", "Activity(3)", "AgentMessage"), kinds(blocks))
  }

  // --- the number of the turn -------------------------------------------------------------------------------------------

  private fun turns(blocks: List<ChatBlock>) = blocks.filterIsInstance<ChatBlock.Activity>().map { it.turn to it.continued }

  @Test
  fun `the work of each turn carries the number of its turn`() {
    val second = TranscriptItem.ToolCall("t2-tool-1", "Tool", "edit", ToolStatus.DONE, null, null)
    val items = listOf(user(1), tool("1"), message("t1-m1"), user(2), second)
    assertEquals(listOf(1 to false, 2 to false), turns(chatBlocks(items, turnRunning = true)))
    // The number of the last one is the turn the info line and the bottom bar say.
    assertEquals(turnOf(items), turns(chatBlocks(items, turnRunning = true)).last().first)
  }

  @Test
  fun `a turn that a notice or a question split keeps one number, and its later work is marked as continued`() {
    val question = TranscriptItem.Question("t1-q1", "Which one?", emptyList(), resolved = true)
    val items = listOf(user(1), tool("1"), TranscriptItem.Notice("t1-n1", "Mode changed.", false), tool("2"), question, tool("3"), user(2), tool("4"))
    assertEquals(listOf(1 to false, 1 to true, 1 to true, 2 to false), turns(chatBlocks(items, turnRunning = false)))
  }

  @Test
  fun `a steered message starts no turn - the work after it is the same turn, continued`() {
    val items = listOf(user(1), tool("1"), user(9).copy(steer = true), tool("2"), user(2), tool("3"))
    assertEquals(listOf(1 to false, 1 to true, 2 to false), turns(chatBlocks(items, turnRunning = false)))
    assertEquals(2, turnOf(items))
  }

  @Test
  fun `after the conversation was cut back the numbers are the ones of the messages that are left`() {
    val items = j3.threads.visibleItems(listOf(user(1), tool("1"), user(2), tool("2"), TranscriptItem.Cut("cut-1", "t2-u", 0), user(3), tool("3")))
    assertEquals(listOf(1 to false, 2 to false), turns(chatBlocks(items, turnRunning = false)))
    assertEquals(2, turnOf(items))
  }

  @Test
  fun `only the last activity of a running turn is running`() {
    val items = listOf(user(1), tool("1"), TranscriptItem.Notice("t1-n1", "Mode changed.", false), tool("2"))
    val running = chatBlocks(items, turnRunning = true).filterIsInstance<ChatBlock.Activity>()
    assertEquals(listOf(false, true), running.map { it.running })
    assertTrue(chatBlocks(items, turnRunning = false).filterIsInstance<ChatBlock.Activity>().none { it.running })
    // The agent is saying something after its last step: the log stays as it is until the turn ends.
    val endsWithMessage = chatBlocks(listOf(user(1), tool("1"), message("t1-m1")), turnRunning = true).filterIsInstance<ChatBlock.Activity>()
    assertTrue(endsWithMessage.single().running)
    // An earlier turn's activity is never the running one.
    val two = chatBlocks(listOf(user(1), tool("1"), user(2), message("t2-m1")), turnRunning = true).filterIsInstance<ChatBlock.Activity>()
    assertFalse(two.single().running)
    val afterNotice = chatBlocks(listOf(user(1), tool("1"), TranscriptItem.Notice("t1-n1", "Stopped.", false)), turnRunning = true).filterIsInstance<ChatBlock.Activity>()
    assertFalse(afterNotice.single().running)
  }

  @Test
  fun `the activity key does not change as steps are added`() {
    val before = chatBlocks(listOf(user(1), tool("1"), tool("2")), turnRunning = true)[1]
    val after = chatBlocks(listOf(user(1), tool("1"), tool("2"), tool("3")), turnRunning = true)[1]
    assertEquals("activity:t1-tool-1", before.key)
    assertEquals(before.key, after.key)
  }

  @Test
  fun `every item ends up in exactly one block, in order`() {
    val items = listOf(user(1), tool("1"), permission("a", true), message("t1-m1"), TranscriptItem.Notice("t1-n1", "Stopped.", false), user(2), tool("9"))
    val flattened = chatBlocks(items, turnRunning = false).flatMap { if (it is ChatBlock.Activity) it.steps else listOf((it as ChatBlock.Single).item) }
    assertEquals(items, flattened)
  }

  @Test
  fun `no items gives no blocks`() {
    assertTrue(chatBlocks(emptyList(), turnRunning = false).isEmpty())
  }

  // --- how long a turn took -------------------------------------------------------------------------------------------

  private fun activities(blocks: List<ChatBlock>) = blocks.filterIsInstance<ChatBlock.Activity>()

  @Test
  fun `the first activity of a finished turn carries how long the turn took`() {
    val items = listOf(user(1).copy(seconds = 48), tool("1"), TranscriptItem.Notice("t1-n1", "Mode changed.", false), tool("2"), message("t1-m2"))
    assertEquals(listOf(48L, null), activities(chatBlocks(items, turnRunning = false)).map { it.seconds })
  }

  @Test
  fun `each turn has its own duration, and a turn without one has none`() {
    val second = TranscriptItem.ToolCall("t2-tool-1", "Tool", "edit", ToolStatus.DONE, null, null)
    val third = TranscriptItem.ToolCall("t3-tool-1", "Tool", "edit", ToolStatus.DONE, null, null)
    val items = listOf(user(1).copy(seconds = 5), tool("1"), user(2), second, user(3).copy(seconds = 61), third)
    assertEquals(listOf(5L, null, 61L), activities(chatBlocks(items, turnRunning = false)).map { it.seconds })
  }

  // --- the line over a turn's work --------------------------------------------------------------------------------------

  private val counts = listOf(StepKind.AGENT to 2, StepKind.COMMAND to 11, StepKind.READ to 6, StepKind.EDIT to 1, StepKind.SEARCH to 3, StepKind.OTHER to 4)

  private fun head(turn: Int = 1, continued: Boolean = false, steps: Int = 9, running: Boolean = false, elapsed: Long? = null, seconds: Long? = 242,
                   counts: List<Pair<StepKind, Int>> = listOf(StepKind.COMMAND to 11, StepKind.READ to 6), open: Boolean = false) =
    turnHead(turn, continued, steps, running, elapsed, seconds, counts, open)

  @Test
  fun `a finished turn says how long it worked and its steps, in one plain line`() {
    assertEquals("Worked for 21s · 6 steps", head(steps = 6, seconds = 21))
    assertEquals("Worked for 4m 02s · 9 steps", head())
    assertEquals("Worked for 38s · 1 step", head(steps = 1, seconds = 38))
    // The summary is no part of the line, folded or open.
    assertEquals("Worked for 4m 02s · 9 steps", head(open = true, counts = counts))
    // How long it took is not known: it is left out.
    assertEquals("Worked · 2 steps", head(steps = 2, seconds = null, counts = listOf(StepKind.OTHER to 2)))
  }

  @Test
  fun `a running turn says how long it has worked`() {
    assertEquals("Working for 14s · 6 steps", head(steps = 6, running = true, elapsed = 14, seconds = null))
    assertEquals("Working for 1m 12s · 4 steps", head(steps = 4, running = true, elapsed = 72, seconds = null, open = true))
    assertEquals("Working · 4 steps", head(steps = 4, running = true, elapsed = null, seconds = null))
    // A running turn never says a time it took.
    assertEquals("Working for 5s · 4 steps", head(steps = 4, running = true, elapsed = 5, seconds = 300))
    assertEquals("Working for 3s · thinking", head(steps = 0, running = true, elapsed = 3, seconds = null, counts = emptyList()))
  }

  @Test
  fun `a turn with no step says no count`() {
    assertEquals("Worked for 21s", head(steps = 0, seconds = 21, counts = emptyList()))
  }

  @Test
  fun `earlier work and continued work keep their older line`() {
    assertEquals("Turn 2, continued · 3 steps · ran 2 commands", head(turn = 2, continued = true, steps = 3, seconds = null, counts = listOf(StepKind.COMMAND to 2)))
    assertEquals("Turn 2, continued · thinking · 0:07", head(turn = 2, continued = true, steps = 1, running = true, elapsed = 7, seconds = null, counts = emptyList(), open = true))
  }

  @Test
  fun `the folded summary is the tip of the head`() {
    assertEquals("read 6 files, ran 11 commands", turnHeadTip(1, false, 9, false, null, 242, listOf(StepKind.COMMAND to 11, StepKind.READ to 6), false))
    assertEquals("read 6 files, edited 1 file, ran 11 commands, searched 3 times, 2 subagents", turnHeadTip(3, false, 9, false, null, 242, counts, false))
    assertEquals("read 1 file, ran 1 command, searched 1 time, 1 subagent",
                 turnHeadTip(1, false, 1, false, null, 38, listOf(StepKind.AGENT to 1, StepKind.COMMAND to 1, StepKind.READ to 1, StepKind.SEARCH to 1), false))
    // Nothing done, or the work is open: no tip.
    assertEquals(null, turnHeadTip(1, false, 2, false, null, 5, listOf(StepKind.OTHER to 2), false))
    assertEquals(null, turnHeadTip(1, false, 9, false, null, 242, counts, true))
  }

  @Test
  fun `only the last finished turn with a stored end has an end time at the right`() {
    val zone = java.time.ZoneId.of("UTC")
    val at = java.time.Instant.parse("2026-12-08T18:24:30Z").toEpochMilli()
    val done = ChatBlock.Activity("a", emptyList(), running = false, seconds = 5, turn = 2)
    assertEquals("18:24", turnEndTime(done, true, 2, at, emptyList(), zone))
    assertEquals(null, turnEndTime(done, false, 2, at, emptyList(), zone))
    assertEquals(null, turnEndTime(done.copy(running = true), true, 2, at, emptyList(), zone))
    assertEquals(null, turnEndTime(done, true, 2, null, emptyList(), zone))
    // The last turn has an answer only: the last work is of an older turn, which gets no time.
    assertEquals(null, turnEndTime(done, true, 3, at, emptyList(), zone))
    // A cut after the time took the turn back: the time is of a turn that is gone. An older cut leaves it.
    assertEquals(null, turnEndTime(done, true, 2, at, listOf(at + 1000), zone))
    assertEquals("18:24", turnEndTime(done, true, 2, at, listOf(at - 1000), zone))
  }

  @Test
  fun `a screen reader hears the head and then the summary`() {
    assertEquals("Worked for 21s · 6 steps, read 6 files, ran 11 commands", turnHeadSpoken("Worked for 21s · 6 steps", "read 6 files, ran 11 commands"))
    assertEquals("Worked for 21s · 6 steps", turnHeadSpoken("Worked for 21s · 6 steps", null))
  }

  @Test
  fun `the time a turn took is in seconds, in minutes and seconds, or in hours and minutes`() {
    assertEquals("38s", turnTime(38))
    assertEquals("4m 02s", turnTime(242))
    assertEquals("1h 05m", turnTime(3900))
    assertEquals("0s", turnTime(-4))
    assertEquals("1m 00s", turnTime(60))
  }

  @Test
  fun `the steps of a turn are the lines seen when it is open`() {
    val (_, rows) = workLog(listOf(tool("1"), TranscriptItem.Thought("t1-th1", "hm"), message("t1-m1"), tool("2"), permission("x", resolved = false)), null, "", 0, running = true)
    // Two edits and a thought: what the agent said and the request that waits are no steps.
    assertEquals(3, stepCount(rows))
    assertEquals(0, stepCount(emptyList()))
  }

  // --- the clock on a running turn --------------------------------------------------------------------------------------

  @Test
  fun `a clock reads minutes and seconds, and hours once there are any`() {
    assertEquals("0:00", clock(0))
    assertEquals("0:24", clock(24))
    assertEquals("12:05", clock(725))
    assertEquals("1:02:03", clock(3723))
    assertEquals("0:00", clock(-3))
  }

  @Test
  fun `work before the first message has no turn, and the first message's work is turn 1 and not continued`() {
    val items = listOf(tool("0"), TranscriptItem.Notice("n", "Handed over.", false), user(1), tool("1"))
    assertEquals(listOf(0 to false, 1 to false), turns(chatBlocks(items, turnRunning = false)))
    assertEquals(0, turnOf(listOf(tool("0"))))
    assertEquals("Earlier work · 2 steps · ran 2 commands", turnHead(0, false, 2, false, null, null, listOf(StepKind.COMMAND to 2), open = false))
  }

  private fun wrote(key: String, path: String, title: String) = TranscriptItem.ToolCall(
    key, "Write $path", "edit", j3.agents.ToolStatus.DONE, diff = j3.agents.FileDiff(path, null, "# $title\n"), paths = listOf(path))

  @Test
  fun `a completed turn lists HTML in its document card by file name`() {
    val items = listOf(TranscriptItem.UserMessage("t1-u", "design it"), wrote("t1-a", "docs/demo.HTM", "Ignore this"))
    val documents = chatBlocks(items, turnRunning = false).filterIsInstance<ChatBlock.Documents>().single()
    assertEquals(listOf(j3.threads.TurnDocument("docs/demo.HTM", "demo.HTM", 1)), documents.card.rows)
  }

  @Test
  fun `the documents a turn wrote stand in a card at its end, once the turn is over`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "design it"), wrote("t1-a", "/w/docs/spec.md", "Spec"), TranscriptItem.AgentMessage("t1-m", "Done."),
      TranscriptItem.UserMessage("t2-u", "plan it"), wrote("t2-a", "/w/docs/plan.md", "Plan"), TranscriptItem.AgentMessage("t2-m", "Planned."),
    )
    val done = chatBlocks(items, turnRunning = false)
    assertEquals(listOf("t1-u", "activity:t1-a", "t1-m", "files:1", "documents:1", "t2-u", "activity:t2-a", "t2-m", "files:2", "documents:2"), done.map { it.key })
    val card = (done[4] as ChatBlock.Documents).card
    assertEquals(listOf(j3.threads.TurnDocument("/w/docs/spec.md", "Spec", 1)), card.rows)
    // The turn that runs has no card yet: it may write more.
    assertEquals(listOf("t1-u", "activity:t1-a", "t1-m", "files:1", "documents:1", "t2-u", "activity:t2-a", "t2-m"), chatBlocks(items, turnRunning = true).map { it.key })
  }

  @Test
  fun `many documents of one turn are one line, and a turn that wrote none has no card`() {
    val many = listOf(TranscriptItem.UserMessage("t1-u", "format the docs")) + (1..12).map { wrote("t1-a$it", "/w/docs/$it.md", "Doc $it") } +
               listOf(TranscriptItem.UserMessage("t2-u", "thanks"), TranscriptItem.AgentMessage("t2-m", "Welcome."))
    val blocks = chatBlocks(many, turnRunning = false)
    val cards = blocks.filterIsInstance<ChatBlock.Documents>()
    assertEquals(listOf("12 documents changed"), cards.map { it.card.line })
    assertEquals(1, cards.single().turn)
    assertEquals("t2-m", blocks.last().key)
  }

  // --- Codex on Ask another thread ---------------------------------------------------------------------------------

  @Test
  fun `what another thread writes into this one while it works does not end the work that runs`() {
    val offer = TranscriptItem.AnswerOffer("offer-q", "b", "Tidy routes", 9, "fine", "Fix paste")
    val sent = TranscriptItem.Notice("sent-q", "Sent to “Tidy routes” · turn 1 → its turn 9", isError = false, link = "b")
    val blocks = chatBlocks(listOf(user(1), tool("a"), offer, sent, tool("b")), turnRunning = true)
    assertEquals(listOf("UserMessage", "Activity(2)", "AnswerOffer", "Notice"), kinds(blocks))
    assertTrue((blocks[1] as ChatBlock.Activity).running)
    // They stand at the end of the turn they came in, before the next message.
    assertEquals(listOf("UserMessage", "Activity(1)", "AnswerOffer", "UserMessage", "Activity(1)"), kinds(chatBlocks(listOf(user(1), tool("a"), offer, user(2), tool("b")), turnRunning = false)))
  }

  private fun edit(key: String, path: String, before: String?, after: String?, kind: String = "edit") =
    TranscriptItem.ToolCall(key, "Edit $path", kind, ToolStatus.DONE, diff = FileDiff(path, before, after), paths = listOf(path))

  private fun finished(vararg steps: TranscriptItem) = ChatBlock.Activity("activity:x", steps.toList(), running = false)

  @Test
  fun `two edits of one path are one file with the lines summed`() {
    val turn = turnFiles(finished(edit("a", "/w/A.kt", "1\n", "1\n2\n"), edit("b", "/w/A.kt", "1\n2\n", "1\n2\n3\n4\n"), edit("c", "/w/B.kt", "x\ny\n", "x\n")))
    assertEquals(TurnFiles(2, 3, 1), turn)
  }

  @Test
  fun `a turn with only reads or a turn that runs has no files`() {
    val read = TranscriptItem.ToolCall("r", "Read", "read", ToolStatus.DONE, paths = listOf("/w/A.kt"))
    assertEquals(null, turnFiles(finished(read)))
    assertEquals(null, turnFiles(finished(edit("a", "/w/A.kt", "1\n", "2\n")).copy(running = true)))
  }

  @Test
  fun `a delete with no lines counts the file and no line`() {
    val delete = TranscriptItem.ToolCall("d", "Delete", "delete", ToolStatus.DONE, paths = listOf("/w/Old.kt"))
    assertEquals(TurnFiles(1, 0, 0), turnFiles(finished(delete)))
  }

  @Test
  fun `the words of the row`() {
    assertEquals("1 file changed", turnFilesText(1))
    assertEquals("3 files changed", turnFilesText(3))
    assertEquals("3 files changed, 11 added, 2 removed, Review", turnFilesSpoken(TurnFiles(3, 11, 2)))
    assertEquals("1 file changed, Review", turnFilesSpoken(TurnFiles(1, 0, 0)))
    assertEquals(j3.ui.right.ChangeScope.THIS_TURN, turnFilesScope(true))
    assertEquals(j3.ui.right.ChangeScope.SINCE_START, turnFilesScope(false))
  }

  @Test
  fun `a finished turn ends with the row, and only the last turn says this turn`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "a"), edit("t1-a", "/w/A.kt", "1\n", "2\n"), TranscriptItem.AgentMessage("t1-m", "ok"),
      TranscriptItem.UserMessage("t2-u", "b"), edit("t2-a", "/w/B.kt", null, "x\n"), TranscriptItem.AgentMessage("t2-m", "ok"),
      TranscriptItem.UserMessage("t3-u", "c"), TranscriptItem.AgentMessage("t3-m", "no edit"),
    )
    val files = chatBlocks(items, turnRunning = false).filterIsInstance<ChatBlock.Files>()
    assertEquals(listOf("files:1", "files:2"), files.map { it.key })
    assertEquals(listOf(false, false), files.map { it.last })
    val two = chatBlocks(items.take(6), turnRunning = false).filterIsInstance<ChatBlock.Files>()
    assertEquals(listOf(false, true), two.map { it.last })
    // The turn that runs has no row yet.
    assertEquals(listOf("files:1"), chatBlocks(items.take(6), turnRunning = true).filterIsInstance<ChatBlock.Files>().map { it.key })
  }

  @Test
  fun `the row stands before the documents card of its turn`() {
    val items = listOf(TranscriptItem.UserMessage("t1-u", "design"), wrote("t1-a", "/w/docs/spec.md", "Spec"), TranscriptItem.AgentMessage("t1-m", "Done."))
    assertEquals(listOf("t1-u", "activity:t1-a", "t1-m", "files:1", "documents:1"), chatBlocks(items, turnRunning = false).map { it.key })
  }

  @Test
  fun `an absolute and a relative name of one file count once`() {
    val turn = turnFiles(finished(edit("a", "/w/src/A.kt", "1\n", "2\n"), edit("b", "src/./A.kt", "2\n", "3\n"), edit("c", "src/x/../A.kt", "3\n", "4\n")), "/w")
    assertEquals(1, turn?.files)
  }

  @Test
  fun `a binary edit with no counts is one file and no line`() {
    val binary = TranscriptItem.ToolCall("b", "Edit", "edit", ToolStatus.DONE, diff = FileDiff("/w/a.png", null, null, tooLarge = true), paths = listOf("/w/a.png"))
    assertEquals(TurnFiles(1, 0, 0), turnFiles(finished(binary, binary), "/w"))
  }

  @Test
  fun `a file outside the thread's folder is not counted`() {
    val notes = edit("n", "/home/.j3/threads/t/notes.md", "1\n", "1\n2\n3\n")
    assertEquals(TurnFiles(1, 1, 0), turnFiles(finished(edit("a", "/w/A.kt", "1\n", "1\n2\n"), notes, edit("u", "../other/B.kt", "1\n", "2\n")), "/w"))
    assertEquals(null, turnFiles(finished(notes), "/w"))
    assertEquals(null, turnFiles(finished(edit("s", "/w-other/A.kt", "1\n", "2\n")), "/w"))
  }

  @Test
  fun `a step that names a file inside and a file outside counts only the lines of the inside one`() {
    val outsideDiff = TranscriptItem.ToolCall("m", "Edit", "edit", ToolStatus.DONE, diff = FileDiff("/home/notes.md", "1\n", "1\n2\n3\n"), paths = listOf("/w/A.kt", "/home/notes.md"))
    assertEquals(TurnFiles(1, 0, 0), turnFiles(finished(outsideDiff), "/w"))
    val insideDiff = outsideDiff.copy(diff = FileDiff("/w/A.kt", "1\n", "1\n2\n"))
    assertEquals(TurnFiles(1, 1, 0), turnFiles(finished(insideDiff), "/w"))
  }

  @Test
  fun `with no folder known every edited file counts`() {
    assertEquals(1, turnFiles(finished(edit("n", "/home/.j3/threads/t/notes.md", "1\n", "2\n")))?.files)
  }

  private fun background(id: String, state: String = "running") =
    TranscriptItem.Background("bg-t1-tool-$id", "task-$id", "t1-tool-$id", "npm run dev", "/tmp/p/s/tasks/task-$id.output", startedAt = 5_000, state = state, sessionId = "s")
  private fun ended(id: String) = TranscriptItem.CommandEnded("bg-end-t1-tool-$id", "npm run dev", "finished", 0, 41)

  @Test
  fun `a background command makes no block, and does not change the activity of its turn`() {
    val plain = listOf(user(1), tool("1"), tool("2"), message("t1-m1"))
    val with = listOf(user(1), tool("1"), background("1"), tool("2"), message("t1-m1"))
    assertEquals(chatBlocks(plain, turnRunning = false), chatBlocks(with, turnRunning = false))
    assertEquals(chatBlocks(plain, turnRunning = true), chatBlocks(with, turnRunning = true))
    // Also as the last item, and between the last step and the words of the agent.
    assertEquals(chatBlocks(plain, turnRunning = false), chatBlocks(plain + background("1"), turnRunning = false))
    val last = listOf(user(1), tool("1"), tool("2"), background("2"), message("t1-m1"))
    assertEquals(chatBlocks(plain, turnRunning = false), chatBlocks(last, turnRunning = false))
    assertEquals(listOf("UserMessage"), kinds(chatBlocks(listOf(user(1), background("1")), turnRunning = false)))
  }

  @Test
  fun `the notice of an end between two steps of a running turn does not split the work, and stands after it`() {
    val blocks = chatBlocks(listOf(user(1), tool("1"), ended("0"), tool("2")), turnRunning = true)
    assertEquals(listOf("UserMessage", "Activity(2)", "CommandEnded"), kinds(blocks))
    assertTrue(activities(blocks).single().running)
    // The words of the agent between the steps stay in the work.
    val words = chatBlocks(listOf(user(1), tool("1"), message("t1-m1"), ended("0"), message("t1-m2"), tool("2"), message("t1-m3")), turnRunning = true)
    assertEquals(listOf("UserMessage", "Activity(4)", "CommandEnded", "AgentMessage"), kinds(words))
    assertTrue(activities(words).single().running)
  }

  @Test
  fun `the notice of an end after a finished turn stands after the blocks of that turn and before the next message`() {
    val blocks = chatBlocks(listOf(user(1), tool("1"), message("t1-m1"), ended("1"), user(2), message("t2-m1")), turnRunning = false)
    assertEquals(listOf("UserMessage", "Activity(1)", "AgentMessage", "CommandEnded", "UserMessage", "AgentMessage"), kinds(blocks))
    assertEquals(listOf("UserMessage", "AgentMessage", "CommandEnded"), kinds(chatBlocks(listOf(user(1), message("t1-m1"), ended("1")), turnRunning = false)))
  }

  @Test
  fun `the notice of an end stands before the words of the agent that follow it`() {
    // No step follows the notice: the words after it are no part of the work.
    val blocks = chatBlocks(listOf(user(1), tool("1"), message("t1-m1"), ended("1"), message("t1-m2")), turnRunning = true)
    assertEquals(listOf("UserMessage", "Activity(1)", "AgentMessage", "CommandEnded", "AgentMessage"), kinds(blocks))
    assertEquals(listOf("t1-m1", "bg-end-t1-tool-1", "t1-m2"), blocks.drop(2).map { (it as ChatBlock.Single).item.key })
    assertTrue(activities(blocks).single().running)
    // With no work in the turn, the notice stands where it is.
    val bare = chatBlocks(listOf(user(1), message("t1-m1"), ended("1"), message("t1-m2")), turnRunning = false)
    assertEquals(listOf("t1-u", "t1-m1", "bg-end-t1-tool-1", "t1-m2"), bare.map { (it as ChatBlock.Single).item.key })
  }

  private fun agent(id: String, state: String = "running") = background(id, state).copy(command = "Wait and say ok", kind = "subagent", callId = "toolu_$id")
  private fun agentEnded(id: String) = TranscriptItem.CommandEnded("bg-end-t1-tool-$id", "Wait and say ok", "finished", null, 2_100, kind = "subagent")

  @Test
  fun `the notice of the end of a subagent stands where a notice of a command stands, and its item makes no block`() {
    // After the answer `started` of a turn that ended.
    val after = chatBlocks(listOf(user(1), tool("1"), agent("1"), message("t1-m1"), agentEnded("1")), turnRunning = false)
    assertEquals(listOf("UserMessage", "Activity(1)", "AgentMessage", "CommandEnded"), kinds(after))
    assertEquals("bg-end-t1-tool-1", (after.last() as ChatBlock.Single).item.key)
    // Between two steps of a running turn: the work is not split, and the notice stands after it.
    val between = chatBlocks(listOf(user(1), tool("1"), agent("1"), agentEnded("1"), tool("2")), turnRunning = true)
    assertEquals(listOf("UserMessage", "Activity(2)", "CommandEnded"), kinds(between))
    assertTrue(activities(between).single().running)
    // The item of a subagent makes no block, as the item of a command.
    val plain = listOf(user(1), tool("1"), tool("2"), message("t1-m1"))
    val with = listOf(user(1), tool("1"), agent("1"), tool("2"), message("t1-m1"))
    assertEquals(chatBlocks(plain, turnRunning = false), chatBlocks(with, turnRunning = false))
    assertEquals(chatBlocks(plain, turnRunning = true), chatBlocks(with, turnRunning = true))
    assertEquals(listOf("UserMessage"), kinds(chatBlocks(listOf(user(1), agent("1")), turnRunning = false)))
  }

  @Test
  fun `the rows of the background commands are all those of the transcript, and only a followed running one is shown as running`() {
    val items = listOf(user(1), tool("1"), background("1"), background("2"), background("3", state = "finished"), background("4", state = "paused"))
    val rows = backgroundRows(items)
    assertEquals(listOf("task-1", "task-2", "task-3", "task-4"), rows.map { it.taskId })
    assertEquals(
      BackgroundRow("task-1", "npm run dev", 5_000, j3.threads.BackgroundState.RUNNING, null, null, "/tmp/p/s/tasks/task-1.output", "s", toolKey = "t1-tool-1"),
      rows.first(),
    )
    assertEquals(j3.threads.BackgroundState.GONE, rows.last().state)
    // A running row that the live session does not follow is not running for the line. An ended row is not either.
    assertEquals(listOf("task-2"), backgroundRunning(rows, setOf("task-2", "task-3", "task-4")).map { it.taskId })
    assertEquals(listOf("task-1", "task-2"), backgroundRunning(rows, setOf("task-1", "task-2")).map { it.taskId })
    assertEquals(emptyList<BackgroundRow>(), backgroundRunning(rows, emptySet()))
  }
  // --- a turn that the agent started by itself -------------------------------------------------------------------------

  private fun ownTool(part: Int, id: String) = TranscriptItem.ToolCall("t1-o$part-tool-$id", "Tool $id", "execute", ToolStatus.DONE)
  private fun shape(blocks: List<ChatBlock>) = blocks.map { if (it is ChatBlock.Activity) "Activity(${it.steps.joinToString(",") { step -> step.key }})" else if (it is ChatBlock.Files) "Files" else (it as ChatBlock.Single).item.key }

  @Test
  fun `the work of an own turn is a new activity of the same turn, continued, after the answer and the notice before it`() {
    val items = listOf(user(1), tool("1"), message("t1-m1"), ended("1"), ownTool(1, "w"), message("t1-o1-m1"))
    val blocks = chatBlocks(items, turnRunning = false)
    assertEquals(listOf("t1-u", "Activity(t1-tool-1)", "t1-m1", "bg-end-t1-tool-1", "Activity(t1-o1-tool-w)", "t1-o1-m1"), shape(blocks))
    assertEquals(listOf(1 to false, 1 to true), turns(blocks))
    assertEquals("activity:t1-o1-tool-w", activities(blocks).last().key)
    val head = turnHead(1, continued = true, steps = 1, running = false, elapsed = null, seconds = null, counts = listOf(StepKind.COMMAND to 1), open = true)
    assertTrue(head.startsWith("Turn 1, continued"), head)
  }

  @Test
  fun `while an own turn runs, its work is the running activity, and words alone mark no earlier work`() {
    val items = listOf(user(1), tool("1"), message("t1-m1"), ended("1"), ownTool(1, "w"), message("t1-o1-m1"))
    assertEquals(listOf(false, true), activities(chatBlocks(items, turnRunning = true)).map { it.running })
    // Only words so far: the work of the prompt is not running again.
    val words = listOf(user(1), tool("1"), message("t1-m1"), message("t1-o1-m1"))
    val blocks = chatBlocks(words, turnRunning = true)
    assertEquals(listOf("t1-u", "Activity(t1-tool-1)", "t1-m1", "t1-o1-m1"), shape(blocks))
    assertEquals(listOf(false), activities(blocks).map { it.running })
    // A turn of a prompt that runs with words after its work is running, as before.
    assertEquals(listOf(true), activities(chatBlocks(listOf(user(1), tool("1"), message("t1-m1")), turnRunning = true)).map { it.running })
  }

  @Test
  fun `a request in an own turn stays in the activity of that turn`() {
    val ask = TranscriptItem.Permission("perm-r1", "t1-o1-tool-w", "Run?", listOf(PermissionChoice("allow", "Allow", true)), null, false)
    val items = listOf(user(1), tool("1"), message("t1-m1"), ownTool(1, "w"), ask, ownTool(1, "v"))
    val blocks = chatBlocks(items, turnRunning = true)
    assertEquals(listOf("t1-u", "Activity(t1-tool-1)", "t1-m1", "Activity(t1-o1-tool-w,perm-r1,t1-o1-tool-v)"), shape(blocks))
    assertEquals(listOf(false, true), activities(blocks).map { it.running })
    // The request alone, as the first step of the own turn: its activity runs.
    val first = chatBlocks(listOf(user(1), tool("1"), message("t1-m1"), message("t1-o1-m1"), ask), turnRunning = true)
    assertEquals(listOf(false, true), activities(first).map { it.running })
  }

  @Test
  fun `Codex on fa7c915a3d1a - a request that comes before its call in an own turn starts the work of that turn`() {
    val ask = TranscriptItem.Permission("perm-r1", "t1-o1-tool-b", "Run?", listOf(PermissionChoice("allow", "Allow", true)), null, false)
    val blocks = chatBlocks(listOf(user(1), tool("1"), message("t1-m1"), ask, ownTool(1, "b")), turnRunning = true)
    assertEquals(listOf("t1-u", "Activity(t1-tool-1)", "t1-m1", "Activity(perm-r1,t1-o1-tool-b)"), shape(blocks))
    assertEquals(listOf(false, true), activities(blocks).map { it.running })
    assertEquals(listOf(1 to false, 1 to true), turns(blocks))
  }

  @Test
  fun `the notice of an end that is written after the work of an own turn stands after that work`() {
    val items = listOf(user(1), tool("1"), message("t1-m1"), ownTool(1, "w"), ended("1"), message("t1-o1-m1"))
    assertEquals(listOf("t1-u", "Activity(t1-tool-1)", "t1-m1", "Activity(t1-o1-tool-w)", "bg-end-t1-tool-1", "t1-o1-m1"), shape(chatBlocks(items, turnRunning = false)))
    // Between two steps of the own turn it does not split the work.
    val between = listOf(user(1), tool("1"), message("t1-m1"), ownTool(1, "w"), ended("1"), ownTool(1, "v"))
    assertEquals(listOf("t1-u", "Activity(t1-tool-1)", "t1-m1", "Activity(t1-o1-tool-w,t1-o1-tool-v)", "bg-end-t1-tool-1"), shape(chatBlocks(between, turnRunning = false)))
  }

  @Test
  fun `two own turns give two continued activities, and the next message starts a new turn`() {
    val second = TranscriptItem.ToolCall("t2-tool-1", "Tool", "execute", ToolStatus.DONE)
    val items = listOf(user(1), tool("1"), message("t1-m1"), ownTool(1, "w"), message("t1-o1-m1"), ownTool(2, "w"), message("t1-o2-m1"), user(2), second)
    val blocks = chatBlocks(items, turnRunning = false)
    assertEquals(listOf("activity:t1-tool-1", "activity:t1-o1-tool-w", "activity:t1-o2-tool-w", "activity:t2-tool-1"), activities(blocks).map { it.key })
    assertEquals(listOf(1 to false, 1 to true, 1 to true, 2 to false), turns(blocks))
    assertEquals(listOf("t1-u", "Activity(t1-tool-1)", "t1-m1", "Activity(t1-o1-tool-w)", "t1-o1-m1", "Activity(t1-o2-tool-w)", "t1-o2-m1", "t2-u", "Activity(t2-tool-1)"), shape(blocks))
    // The work of an own turn is continued also when the turn of the prompt had words only.
    assertEquals(listOf(1 to true), turns(chatBlocks(listOf(user(1), message("t1-m1"), ownTool(1, "w")), turnRunning = false)))
    assertEquals(listOf(1 to true, 1 to true), turns(chatBlocks(listOf(user(1), message("t1-m1"), ownTool(1, "w"), message("t1-o1-m1"), ownTool(2, "v")), turnRunning = false)))
  }

  @Test
  fun `the files row of a turn comes after its own turn, counts the edits of both, and waits while the own turn runs`() {
    val own = edit("t1-o1-tool-e", "/w/B.kt", "1\n", "1\n2\n")
    val items = listOf(user(1), edit("t1-tool-e", "/w/A.kt", "1\n", "1\n2\n"), message("t1-m1"), own, message("t1-o1-m1"))
    val blocks = chatBlocks(items, turnRunning = false, workDir = "/w")
    assertEquals(listOf("t1-u", "Activity(t1-tool-e)", "t1-m1", "Activity(t1-o1-tool-e)", "t1-o1-m1", "Files"), shape(blocks))
    assertEquals(TurnFiles(2, 2, 0), blocks.filterIsInstance<ChatBlock.Files>().single().turn)
    assertTrue(chatBlocks(items, turnRunning = true, workDir = "/w").none { it is ChatBlock.Files })
  }

  @Test
  fun `a transcript with no own turn gives the blocks that it gave before`() {
    val first = listOf(user(1), message("t1-m1"), tool("1"), tool("2"), message("t1-m2"))
    assertEquals(listOf("t1-u", "t1-m1", "Activity(t1-tool-1,t1-tool-2)", "t1-m2"), shape(chatBlocks(first, turnRunning = false)))
    val second = listOf(user(1), message("t1-m1"), tool("1"), message("t1-m2"), message("t1-m3"), tool("2"), message("t1-m4"))
    assertEquals(listOf("t1-u", "t1-m1", "Activity(t1-tool-1,t1-m2,t1-m3,t1-tool-2)", "t1-m4"), shape(chatBlocks(second, turnRunning = false)))
    val third = listOf(user(1), tool("1"), permission("a", resolved = false), tool("2"))
    val running = chatBlocks(third, turnRunning = true)
    assertEquals(listOf("t1-u", "Activity(t1-tool-1,perm-a,t1-tool-2)"), shape(running))
    assertTrue(activities(running).single().running)
  }

  // --- a late step of a background subagent is drawn under its row (part 34, Task 20) -----------------------------------

  /** The call that started a background subagent in turn 1, its item, and a step of that subagent with the key head of turn 1. */
  private val launcher = TranscriptItem.ToolCall("t1-tool-a", "Wait and say ok", "think", ToolStatus.DONE, toolName = "Agent")
  private fun child(id: String, parent: String = "t1-tool-a") = TranscriptItem.ToolCall("t1-tool-$id", "sleep 12", "execute", ToolStatus.DONE, parent = parent)

  @Test
  fun `a late step of a background subagent stands in the work of the turn that started it, before the answer of that turn`() {
    val items = listOf(user(1), launcher, agent("a"), message("t1-m1"), child("c1"))
    assertEquals(listOf(user(1), launcher, child("c1"), agent("a"), message("t1-m1")), underTheirRows(items))
    assertEquals(listOf("t1-u", "Activity(t1-tool-a,t1-tool-c1)", "t1-m1"), shape(chatBlocks(items, turnRunning = false)))
  }

  @Test
  fun `a step that came in a later turn of the user is in the work of the turn of its subagent, and the later turn has its own blocks only`() {
    val second = TranscriptItem.ToolCall("t2-tool-x", "Tool x", "execute", ToolStatus.DONE)
    val items = listOf(user(1), launcher, agent("a"), message("t1-m1"), user(2), second, child("c1"), message("t2-m1"))
    val blocks = chatBlocks(items, turnRunning = false)
    assertEquals(listOf("t1-u", "Activity(t1-tool-a,t1-tool-c1)", "t1-m1", "t2-u", "Activity(t2-tool-x)", "t2-m1"), shape(blocks))
    assertEquals(listOf(1 to false, 2 to false), turns(blocks))
  }

  @Test
  fun `a step that came in an own turn is in the first work, and the continued work has the rows of the own turn only`() {
    val items = listOf(user(1), launcher, agent("a"), message("t1-m1"), ownTool(1, "w"), child("c1"), message("t1-o1-m1"))
    val blocks = chatBlocks(items, turnRunning = false)
    assertEquals(listOf("t1-u", "Activity(t1-tool-a,t1-tool-c1)", "t1-m1", "Activity(t1-o1-tool-w)", "t1-o1-m1"), shape(blocks))
    assertEquals(listOf(1 to false, 1 to true), turns(blocks))
    // The step comes first in the own turn, before a row of that turn: the own turn is still one work.
    val first = listOf(user(1), launcher, agent("a"), message("t1-m1"), child("c1"), ownTool(1, "w"), message("t1-o1-m1"))
    assertEquals(shape(blocks), shape(chatBlocks(first, turnRunning = false)))
  }

  @Test
  fun `two late steps and a request of the second keep their order under the row of their subagent, after the steps that stand there`() {
    val early = child("c0")
    val ask = TranscriptItem.Permission("perm-1", "t1-tool-c2", "Run?", listOf(PermissionChoice("allow", "Allow", true)), "allow", true)
    val nested = child("c3", parent = "t1-tool-c2")
    val items = listOf(user(1), launcher, agent("a"), early, tool("z"), message("t1-m1"), user(2), child("c1"), message("t2-m1"), child("c2"), ask, nested)
    assertEquals(
      listOf(user(1), launcher, agent("a"), early, child("c1"), child("c2"), ask, nested, tool("z"), message("t1-m1"), user(2), message("t2-m1")),
      underTheirRows(items),
    )
  }

  @Test
  fun `a step of a subagent with no background item, and a step whose subagent started after a border, do not move`() {
    // No item of a background subagent: the very list.
    val plain = listOf(user(1), launcher, message("t1-m1"), user(2), child("c1"))
    assertTrue(underTheirRows(plain) === plain)
    // A background command is no subagent.
    val command = listOf(user(1), tool("1"), background("1"), message("t1-m1"), user(2), child("c1", parent = "t1-tool-1"))
    assertTrue(underTheirRows(command) === command)
    // Nothing is late: the very list.
    val inTurn = listOf(user(1), launcher, agent("a"), child("c1"), message("t1-m1"))
    assertTrue(underTheirRows(inTurn) === inTurn)
    // The row of the subagent is not in the list, as after a cut: its step stays where it is.
    val cut = listOf(user(1), agent("a"), message("t1-m1"), user(2), child("c1"))
    assertTrue(underTheirRows(cut) === cut)
    // A way up that is longer than 8 calls is not followed.
    val chain = (1..10).map { TranscriptItem.ToolCall("t1-tool-n$it", "n", "execute", ToolStatus.DONE, parent = if (it == 1) "t1-tool-a" else "t1-tool-n${it - 1}") }
    val deep = listOf(user(1), launcher, agent("a"), message("t1-m1"), user(2)) + chain
    assertEquals(listOf("t1-tool-n9", "t1-tool-n10"), underTheirRows(deep).takeLast(2).map { it.key })
  }

  @Test
  fun `a transcript with no background subagent is read as it is, and gives the blocks that it gave`() {
    val lists = listOf(
      listOf(user(1), tool("1"), message("t1-m1"), user(2), TranscriptItem.ToolCall("t2-tool-1", "Tool", "edit", ToolStatus.DONE, null, null)),
      listOf(user(1), tool("1"), TranscriptItem.Notice("t1-n1", "Mode changed.", false), tool("2"), TranscriptItem.Question("t1-q1", "Which one?", emptyList(), resolved = true), tool("3"), user(2), tool("4")),
      listOf(user(1), tool("1"), user(9).copy(steer = true), tool("2"), user(2), tool("3")),
    )
    for (list in lists) assertTrue(underTheirRows(list) === list)
    assertEquals(listOf(1 to false, 2 to false), turns(chatBlocks(lists[0], turnRunning = true)))
    assertEquals(listOf(1 to false, 1 to true, 1 to true, 2 to false), turns(chatBlocks(lists[1], turnRunning = false)))
    assertEquals(listOf(1 to false, 1 to true, 2 to false), turns(chatBlocks(lists[2], turnRunning = false)))
  }

  @Test
  fun `the notice of the end of a subagent that stands after a late step stays after the work of its turn`() {
    val items = listOf(user(1), launcher, agent("a", state = "finished"), message("t1-m1"), child("c1"), agentEnded("a"))
    assertEquals(listOf("t1-u", "Activity(t1-tool-a,t1-tool-c1)", "t1-m1", "bg-end-t1-tool-a"), shape(chatBlocks(items, turnRunning = false)))
  }

  @Test
  fun `issue 25 task 7 - the lines of a stop stand with the talk items, after the turn's work`() {
    assertTrue(fromAnotherThread(TranscriptItem.StoppedBy("talk-stopped-by-1", "a", "Alpha", 1L)))
    assertTrue(fromAnotherThread(TranscriptItem.StartedStopped("talk-stopped-1", "b", "Bravo", 1L)))
  }

  @Test
  fun `issue 25 task 7 - the threads a stop's lines link to are looked up, and a thread that is gone is not`() {
    val there = j3.threads.J3Thread("a", "Alpha", "/p", "replay", null, sessionId = null, createdAt = 0, updatedAt = 0)
    val items = listOf(TranscriptItem.StoppedBy("k1", "a", "Alpha", 1L), TranscriptItem.StartedStopped("k2", "gone", "Gone", 1L))
    val found = startedThreads(items, { id -> there.takeIf { it.id == id } }) { "Replay" }
    assertEquals(setOf("a"), found.keys)
  }
}
