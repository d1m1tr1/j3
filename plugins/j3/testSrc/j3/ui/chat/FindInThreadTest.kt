package j3.ui.chat

import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class FindInThreadTest {
  @Test
  fun `a drawn flowchart is searched by its source`() {
    val text = "```mermaid\nflowchart TD\nA[Paste] --> B{Has pictures?}\nB -->|yes| C[Attach pictures]\n```"
    assertEquals(listOf(FindMatch("diagram", 1)), findInThread(listOf(TranscriptItem.AgentMessage("diagram", text)), "Has pictures?"))
  }

  private val items = listOf(
    TranscriptItem.UserMessage("t1-u", "Add expiry to share links"),
    TranscriptItem.Thought("t1-th1", "The share module has a ShareLink class."),
    TranscriptItem.ToolCall("t1-tool-1", "Edit src/share/ShareLink.kt", "edit", ToolStatus.DONE),
    TranscriptItem.Permission("p1", "t1-tool-2", "Run it?", listOf(PermissionChoice("allow", "Allow share", true))),
    TranscriptItem.AgentMessage("t1-m1", "Done. SHARE links expire; share tokens do not."),
    TranscriptItem.Notice("t1-n1", "Stopped.", false),
  )

  @Test
  fun `matches are found whatever the case, in the order of the conversation, with how often each item has it`() {
    assertEquals(
      listOf(FindMatch("t1-u", 1), FindMatch("t1-th1", 2), FindMatch("t1-tool-1", 2), FindMatch("t1-m1", 2)),
      findInThread(items, "share"),
    )
  }

  @Test
  fun `Codex on ca6c900031ad - a late step of a background subagent is found where the chat draws it, before the answer of its turn`() {
    val late = listOf(
      TranscriptItem.UserMessage("t1-u", "go"),
      TranscriptItem.ToolCall("t1-tool-a", "Wait", "think", ToolStatus.DONE, toolName = "Agent"),
      TranscriptItem.Background("bg-t1-tool-a", "a1", "t1-tool-a", "Wait", "", startedAt = 1, kind = "subagent"),
      TranscriptItem.AgentMessage("t1-m1", "the needle"),
      TranscriptItem.UserMessage("t2-u", "more"),
      TranscriptItem.ToolCall("t1-tool-c1", "find needle", "execute", ToolStatus.DONE, parent = "t1-tool-a"),
    )
    assertEquals(listOf("t1-tool-c1", "t1-m1"), findInThread(late, "needle").map { it.itemKey })
  }

  @Test
  fun `a command is found by what it is for, and a call that does not show its description is not`() {
    val look = TranscriptItem.ToolCall("t1-tool-1", "ls ~/XcodeProjects | rg -i adapter", "execute", ToolStatus.DONE, description = "Look for a local copy")
    assertEquals(listOf(FindMatch("t1-tool-1", 1)), findInThread(listOf(look), "local copy"))
    assertEquals(listOf(FindMatch("t1-tool-1", 1)), findInThread(listOf(look), "adapter"))
    // The title of a subagent is its description: it counts once.
    val agent = TranscriptItem.ToolCall("t1-tool-2", "Check the parser", "think", ToolStatus.DONE, toolName = "Agent", description = "Check the parser")
    assertEquals(listOf(FindMatch("t1-tool-2", 1)), findInThread(listOf(agent), "parser"))
  }

  @Test
  fun `notices are searched and what a permission offers is not`() {
    assertEquals(listOf(FindMatch("t1-n1", 1)), findInThread(items, "stopped"))
    assertEquals(emptyList<FindMatch>(), findInThread(items, "allow share"))
  }

  @Test
  fun `nothing to look for finds nothing`() {
    assertEquals(emptyList<FindMatch>(), findInThread(items, ""))
    assertEquals(emptyList<FindMatch>(), findInThread(items, "   "))
    assertEquals(emptyList<FindMatch>(), findInThread(emptyList(), "x"))
  }

  @Test
  fun `occurrences do not overlap, and the text is searched as typed`() {
    assertEquals(listOf(FindMatch("m", 2)), findInThread(listOf(TranscriptItem.AgentMessage("m", "aaaa")), "aa"))
    assertEquals(listOf(FindMatch("m", 1)), findInThread(listOf(TranscriptItem.AgentMessage("m", "a.b and axb")), "a.b"))
  }

  @Test
  fun `the summary counts the items that match`() {
    val matches = findInThread(items, "share")
    assertEquals("2 of 4", findSummary("share", matches, 1))
    assertEquals("No matches", findSummary("zebra", emptyList(), -1))
    assertEquals("", findSummary("  ", emptyList(), -1))
  }

  @Test
  fun `next and previous wrap around, and survive the list shrinking under them`() {
    assertEquals(1, nextMatch(4, 0, forward = true))
    assertEquals(0, nextMatch(4, 3, forward = true))
    assertEquals(3, nextMatch(4, 0, forward = false))
    assertEquals(0, nextMatch(4, -1, forward = true))
    assertEquals(3, nextMatch(4, -1, forward = false))
    assertEquals(-1, nextMatch(0, 2, forward = true))
    // Four matches became two while the agent was still writing: the place held is brought back inside.
    assertEquals(0, nextMatch(2, 3, forward = true))
    assertEquals(1, nextMatch(2, 5, forward = false))
  }

  @Test
  fun `a request made before the chat is there waits for it, once and not for long`() {
    FindRequests.open("T1", "share", nowMs = 1_000)
    assertEquals("share", FindRequests.takePending("T1", nowMs = 2_000)?.query)
    assertEquals(null, FindRequests.takePending("T1", nowMs = 2_000))
    // Too late: the find bar must not open by itself a minute after it was asked for.
    FindRequests.open("T2", "x", nowMs = 1_000)
    assertEquals(null, FindRequests.takePending("T2", nowMs = 1_000 + FindRequests.PENDING_MS + 1))
    // A chat that was there took the request as it came.
    FindRequests.open("T3", "x", nowMs = 1_000)
    FindRequests.handled("T3")
    assertEquals(null, FindRequests.takePending("T3", nowMs = 1_001))
    // Another thread's request is not this one's.
    FindRequests.open("T4", "x", nowMs = 1_000)
    assertEquals(null, FindRequests.takePending("T5", nowMs = 1_001))
    assertEquals("x", FindRequests.takePending("T4", nowMs = 1_001)?.query)
    // Requests nobody took do not pile up: an old one goes when a new one is made.
    FindRequests.open("T6", "x", nowMs = 1_000)
    FindRequests.open("T7", "x", nowMs = 1_000 + FindRequests.PENDING_MS + 1)
    assertEquals(1, FindRequests.pendingCount)
  }

  @Test
  fun `a request to show a line names the item and no query, and waits for the chat like any other`() {
    FindRequests.show("T9", "t1-tool-agent-1", nowMs = 1_000)
    val request = FindRequests.takePending("T9", nowMs = 2_000)
    assertEquals(listOf("t1-tool-agent-1", null), listOf(request?.itemKey, request?.query))
    assertEquals(null, FindRequests.takePending("T9", nowMs = 2_000))
  }

  @Test
  fun `the notice that a background command ended is searched by its words`() {
    val notice = TranscriptItem.CommandEnded("bg-end-t1-tool-1", "npm run build", "failed", 1, 41)
    val background = TranscriptItem.Background("bg-t1-tool-1", "task", "t1-tool-1", "npm run build", "/tmp/p/s/tasks/task.output", startedAt = 0, state = "failed")
    assertEquals(listOf(FindMatch("bg-end-t1-tool-1", 1)), findInThread(items + background + notice, "npm run build"))
    assertEquals(listOf(FindMatch("bg-end-t1-tool-1", 1)), findInThread(items + background + notice, "failed (exit 1)"))
  }

  @Test
  fun `the notice that a background subagent ended is searched by its words`() {
    val notice = TranscriptItem.CommandEnded("bg-end-t1-tool-a", "Wait and say ok", "finished", null, 2_100, kind = "subagent")
    assertEquals(listOf(FindMatch("bg-end-t1-tool-a", 1)), findInThread(items + notice, "Wait and say ok"))
    assertEquals(listOf(FindMatch("bg-end-t1-tool-a", 1)), findInThread(items + notice, "Subagent Wait and say ok finished"))
    assertEquals(emptyList<FindMatch>(), findInThread(items + notice, "Command Wait"))
  }

  @Test
  fun `a search that ends after a message was sent does not take the conversation from its end`() {
    assertTrue(showsMatch(newQuery = true, sentSince = false, lost = true, follows = true))
    assertFalse(showsMatch(newQuery = true, sentSince = true, lost = true, follows = true))
    // The same search, and its match is gone: only a conversation that stands somewhere goes to the next one.
    assertTrue(showsMatch(newQuery = false, sentSince = false, lost = true, follows = false))
    assertFalse(showsMatch(newQuery = false, sentSince = false, lost = true, follows = true))
    assertFalse(showsMatch(newQuery = false, sentSince = false, lost = false, follows = false))
  }
}
