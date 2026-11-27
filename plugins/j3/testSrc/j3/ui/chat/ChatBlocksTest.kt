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

  @Test
  fun `the summary counts tool calls and edited files`() {
    val items = listOf(user(1), TranscriptItem.Thought("t1-th1", "hm"), tool("1", "src/a.kt"), tool("2", "src/b.kt"), tool("3", "src/a.kt"), tool("4"), message("t1-m1"))
    val activity = chatBlocks(items, turnRunning = false)[1] as ChatBlock.Activity
    assertEquals("4 steps · 2 files edited", activity.summary)
  }

  @Test
  fun `one step and one file are singular`() {
    val one = chatBlocks(listOf(user(1), tool("1", "src/a.kt"), message("t1-m1")), turnRunning = false)[1] as ChatBlock.Activity
    assertEquals("1 step · 1 file edited", one.summary)
    val none = chatBlocks(listOf(user(1), tool("1"), message("t1-m1")), turnRunning = false)[1] as ChatBlock.Activity
    assertEquals("1 step", none.summary)
  }

  @Test
  fun `an activity of thoughts only says thinking`() {
    val activity = chatBlocks(listOf(user(1), TranscriptItem.Thought("t1-th1", "hm")), turnRunning = true)[1] as ChatBlock.Activity
    assertEquals("Thinking", activity.summary)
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

  @Test
  fun `the fold line says working, or worked and for how long`() {
    val done = ChatBlock.Activity("k", emptyList(), "6 steps · 2 files edited", running = false, seconds = 48)
    assertEquals("Worked for 48s · 6 steps · 2 files edited", activityLabel(done))
    assertEquals("Worked for 1m 12s · 6 steps · 2 files edited", activityLabel(done.copy(seconds = 72)))
    assertEquals("Worked · 6 steps · 2 files edited", activityLabel(done.copy(seconds = null)))
    // While it runs the list of steps is what matters; the clock is in the thread list.
    assertEquals("Working · 6 steps · 2 files edited", activityLabel(done.copy(running = true)))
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
  fun `a running fold shows how long the turn has run so far`() {
    val running = ChatBlock.Activity("k", emptyList(), "2 steps", running = true)
    assertEquals("Working · 2 steps · 0:24", activityLabel(running, elapsedSeconds = 24))
    assertEquals("Working · 2 steps", activityLabel(running, elapsedSeconds = null))
    // A finished fold says how long the turn took, never a clock.
    assertEquals("Worked for 48s · 2 steps", activityLabel(running.copy(running = false, seconds = 48), elapsedSeconds = 99))
  }
}
