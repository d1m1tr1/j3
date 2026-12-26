package j3.ui

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RowMenuTest {
  private fun thread(state: ThreadState = ThreadState.IDLE, branch: String? = "j3/fix-paste", session: String? = "sess-1", pinned: Boolean = false, started: Boolean = true) = J3Thread(
    "t-1", "Fix paste", "/x/shop", "claude", null, state, session, 0, 0, branch = branch, worktreePath = branch?.let { "/x/wt/fix-paste" }, pinned = pinned,
    finishedAt = if (started) 10 else null, outcome = if (started) TurnOutcome.DONE else null,
  )

  @Test
  fun `a first reply whose work ended with its session offers Mark Read and Mark Unread`() {
    // #79: such a reply wrote turnFinishedAt and no finishedAt.
    val gone = thread(started = false).copy(outcome = TurnOutcome.DONE, turnFinishedAt = 10)
    assertTrue(rowMenu(gone, unread = true, scratch = false).any { it.act == RowAct.MARK_READ })
    assertTrue(rowMenu(gone, unread = false, scratch = false).any { it.act == RowAct.MARK_UNREAD })
  }

  private fun texts(entries: List<RowMenuEntry>): List<String> = entries.map { (if (it.lineAbove) "| " else "") + it.text + if (it.sub.isEmpty() && !it.opens) "" else " ›" }

  @Test
  fun `the menu of a done thread is the board's, top to bottom`() {
    val menu = rowMenu(thread(), unread = false, scratch = false)
    assertEquals(listOf("Rename", "Pin", "Mark Unread", "Colour label ›", "Reviewer… ›", "Copy ›", "| Settle", "New Thread on This Branch", "Continue in New Thread", "| Delete…"), texts(menu))
    assertEquals(listOf("Thread link", "Folder path", "Branch", "Agent session id"), menu.first { it.act == RowAct.COPY }.sub.map { it.text })
    assertEquals(listOf(RowAct.COPY_LINK, RowAct.COPY_FOLDER, RowAct.COPY_BRANCH, RowAct.COPY_SESSION), menu.first { it.act == RowAct.COPY }.sub.map { it.act })
  }

  @Test
  fun `an unread row offers Mark Read, a pinned one Unpin, a settled one Reopen, and one that works neither`() {
    assertEquals(RowAct.MARK_READ, rowMenu(thread(), unread = true, scratch = false)[2].act)
    assertEquals("Mark Read", rowMenu(thread(), unread = true, scratch = false)[2].text)
    assertEquals("Unpin", rowMenu(thread(pinned = true), unread = false, scratch = false)[1].text)
    val settled = rowMenu(thread(ThreadState.SETTLED), unread = false, scratch = false)
    assertEquals(listOf("Reopen"), texts(settled).filter { "Reopen" in it || "Settle" in it })
    val working = rowMenu(thread(ThreadState.WORKING), unread = false, scratch = false)
    assertEquals(emptyList<String>(), texts(working).filter { "Reopen" in it || "Settle" in it })
    // The line above the group of the thread's own steps stands above its first entry, whichever that is.
    assertEquals("| New Thread on This Branch", texts(working)[6])
  }

  @Test
  fun `a settled thread's menu gains Archive, first of its own steps, and no other thread's does`() {
    val settled = rowMenu(thread(ThreadState.SETTLED), unread = false, scratch = false)
    assertEquals(listOf("Rename", "Pin", "Colour label ›", "Reviewer… ›", "Copy ›", "| Archive", "Reopen", "New Thread on This Branch", "Continue in New Thread", "| Delete…"), texts(settled))
    // A settled thread is never unread (isUnread): the board's menu has neither Mark Unread nor Mark Read for it.
    assertEquals(false, rowMenu(thread(ThreadState.SETTLED), unread = true, scratch = false).any { it.act == RowAct.MARK_UNREAD || it.act == RowAct.MARK_READ })
    assertEquals(false, isUnread(thread(ThreadState.SETTLED).copy(unreadWhenLeft = true, readAt = 0), inFront = false))
    assertEquals(RowAct.ARCHIVE, settled[5].act)
    for (state in listOf(ThreadState.IDLE, ThreadState.WORKING, ThreadState.WAITING)) assertEquals(false, rowMenu(thread(state), unread = false, scratch = false).any { it.act == RowAct.ARCHIVE }, "$state")
    // An archived thread is archived already.
    assertEquals(false, rowMenu(thread(ThreadState.SETTLED).copy(archivedAt = 5), unread = false, scratch = false).any { it.act == RowAct.ARCHIVE })
    assertEquals("archive", menuIcon("Archive"))
  }

  @Test
  fun `what has nothing to act on is left out`() {
    // No branch: nothing to copy and nothing to start from. No session: no id of it.
    val bare = rowMenu(thread(branch = null, session = null), unread = false, scratch = false)
    assertEquals(listOf("Thread link", "Folder path"), bare.first { it.act == RowAct.COPY }.sub.map { it.text })
    assertEquals(false, bare.any { it.act == RowAct.NEW_ON_BRANCH })
    // A thread with no project: no thread is started beside it.
    val scratch = rowMenu(thread(), unread = false, scratch = true)
    assertEquals(false, scratch.any { it.act == RowAct.NEW_ON_BRANCH || it.act == RowAct.CONTINUE })
    assertEquals(listOf("Thread link", "Folder path", "Agent session id"), scratch.first { it.act == RowAct.COPY }.sub.map { it.text })
    // A thread that never had a message has no conversation to continue, and nothing to be unread.
    val draft = rowMenu(thread(session = null, started = false), unread = false, scratch = false)
    assertEquals(false, draft.any { it.act == RowAct.CONTINUE || it.act == RowAct.MARK_UNREAD || it.act == RowAct.MARK_READ })
  }

  @Test
  fun `copy gives the link, the folder, the branch and the agent's session id, each alone`() {
    val t = thread()
    assertEquals("j3://thread/t-1", copyValue(t, RowAct.COPY_LINK))
    assertEquals("/x/wt/fix-paste", copyValue(t, RowAct.COPY_FOLDER))
    assertEquals("j3/fix-paste", copyValue(t, RowAct.COPY_BRANCH))
    assertEquals("sess-1", copyValue(t, RowAct.COPY_SESSION))
    assertNull(copyValue(thread(session = null), RowAct.COPY_SESSION))
    assertNull(copyValue(thread(branch = null), RowAct.COPY_BRANCH))
    assertNull(copyValue(t, RowAct.DELETE))
  }

  @Test
  fun `a thread link names a thread and nothing else`() {
    assertEquals("j3://thread/0b1c-2d", threadLink("0b1c-2d"))
    assertEquals("0b1c-2d", threadOfLink("j3://thread/0b1c-2d"))
    assertEquals("0b1c-2d", threadOfLink("  j3://thread/0b1c-2d\n"))
    assertEquals("A_b.c:9", threadOfLink(threadLink("A_b.c:9")))
    for (other in listOf(
      "j3://thread/", "j3://thread", "j3://settings/0b1c", "j3://thread/0b1c/delete", "j3://thread/0b1c?do=delete", "j3://thread/0b1c#x", "j3://thread/a b",
      "j3://thread/../x", "j3://thread/a%2Fb", "http://thread/0b1c", "https://example.com/j3://thread/0b1c", "J3://THREAD/0b1c", "j3:thread/0b1c", "j3://user@thread/0b1c",
      "j3://thread:80/0b1c", "j3://thread/" + "a".repeat(101), "j3://thread/0b1c j3://thread/0b1d", "",
    )) assertNull(threadOfLink(other), other)
    assertEquals("a".repeat(100), threadOfLink("j3://thread/" + "a".repeat(100)))
  }

  @Test
  fun `a thread is unread when a turn ended since it was looked at, or when the user asked for that while it is in front`() {
    val done = thread().copy(finishedAt = 50, readAt = 40)
    assertEquals(true, isUnread(done, inFront = false))
    // What is in front is seen as it happens.
    assertEquals(false, isUnread(done, inFront = true))
    assertEquals(false, isUnread(done.copy(readAt = 60), inFront = false))
    // Marked unread while in front: it says so at once, and is unread when its tab is left.
    assertEquals(true, isUnread(done.copy(readAt = 60, unreadWhenLeft = true), inFront = true))
    // A failed turn that was not looked at is unread too, and a thread that finished none is not.
    assertEquals(true, isUnread(done.copy(outcome = TurnOutcome.FAILED), inFront = false))
    assertEquals(false, isUnread(thread(started = false), inFront = false))
    // A settled thread asks for nothing.
    assertEquals(false, isUnread(done.copy(state = ThreadState.SETTLED), inFront = false))
  }

  @Test
  fun `a click on a link opens the web in the browser, a thread link its thread, and anything else nothing`() {
    assertEquals(LinkAct.Browse("https://example.invalid/x"), linkAct("https://example.invalid/x"))
    assertEquals(LinkAct.Thread("0b1c"), linkAct("j3://thread/0b1c"))
    for (other in listOf("j3://thread/0b1c?do=delete", "j3://settings/x", "file:///etc/hosts", "javascript:alert(1)", "")) assertEquals(LinkAct.Nothing, linkAct(other), other)
  }

  @Test
  fun `a thread whose background subagent runs is not unread by the end of a turn, and the user's own mark stays`() {
    val done = thread().copy(finishedAt = 50, readAt = 10)
    assertEquals(true, isUnread(done, inFront = false))
    assertEquals(false, isUnread(done.copy(live = j3.threads.LiveCounts(subagents = 1)), inFront = false))
    assertEquals(true, isUnread(done.copy(live = j3.threads.LiveCounts(subagents = 1), unreadWhenLeft = true), inFront = true))
    assertEquals(true, isUnread(done.copy(live = j3.threads.LiveCounts(subagents = 1), unreadWhenLeft = true), inFront = false))
  }

  @Test
  fun `a thread with live work is not offered Mark Read until it is done`() {
    val done = thread().copy(finishedAt = 50, readAt = 10)
    assertEquals(false, isUnread(done.copy(live = j3.threads.LiveCounts(commands = 1)), inFront = false))
    assertEquals(true, isUnread(done.copy(live = j3.threads.LiveCounts(commands = 1), unreadWhenLeft = true), inFront = false))
  }

  @Test
  fun `Codex on 5b8a36be6f7c - the unread mark of the user holds through the store while a background subagent runs`() = j3.withTempHome {
    val store = j3.threads.ThreadStore()
    val id = store.create("/x/shop", "replay", null, "Fix paste").id
    store.update(id) { it.copy(finishedAt = 50, outcome = TurnOutcome.DONE, readAt = 60, live = j3.threads.LiveCounts(subagents = 1)) }
    assertEquals(false, isUnread(store.get(id)!!, inFront = false))
    // Marked unread while it is not in front: unread at once.
    store.markUnread(id, visible = false)
    assertEquals(true, isUnread(store.get(id)!!, inFront = false))
    store.markSeen(id, at = 70)
    assertEquals(false, isUnread(store.get(id)!!, inFront = false))
    // Marked unread while it is in front: unread there, and after its tab is left.
    store.markUnread(id, visible = true)
    assertEquals(true, isUnread(store.get(id)!!, inFront = true))
    store.markRead(id, at = 80, leaving = true)
    assertEquals(true, isUnread(store.get(id)!!, inFront = false))
    // The thread comes to the front again: it is read, and the end of the turn makes it unread no more.
    store.markRead(id, at = 90)
    assertEquals(false, isUnread(store.get(id)!!, inFront = false))
  }
}
