package j3.ui.chat

import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FindInThreadTest {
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
}
