package j3.ui

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThreadListItemsTest {
  private fun row(id: String, kind: RowKind = RowKind.DONE, children: List<SubagentRow> = emptyList()) = ThreadRow(id, "Title $id", "", kind = kind, children = children)

  private val kid = SubagentRow("k1", "Read the files", ThreadStatus.WORKING, "Working", "3m")

  private val state = ThreadsPanelState(
    listOf(
      ThreadGroup("", listOf(row("D", RowKind.DRAFT)), DRAFT_ID),
      ThreadGroup("Working", listOf(row("W", RowKind.WORKING, children = listOf(kid))), WORKING_ID),
      ThreadGroup("Done", listOf(row("A"), row("B")), DONE_ID),
      ThreadGroup("Settled", listOf(row("S", RowKind.SETTLED)), SETTLED_ID),
    ),
    archivedLink = "Archived · 3",
  )

  @Test
  fun `items are heads, rows, open children and the archived link, in order, with unique keys`() {
    val items = threadListItems(state, "", collapsed = emptySet(), closedKids = emptySet())
    assertEquals(
      listOf("draft:D", "group:working", "working:W", "child:W:k1", "group:done", "done:A", "done:B", "group:settled", "settled:S", "archived-link"),
      items.map { it.key },
    )
    assertEquals(items.size, items.map { it.key }.toSet().size)
    assertEquals(kid, (items[3] as ThreadListItem.Child).child)
    assertEquals("W", (items[3] as ThreadListItem.Child).threadId)
    // The drafts have no head; a closed row of subagents has none of them.
    val closedKids = threadListItems(state, "", emptySet(), closedKids = setOf("W"))
    assertTrue(closedKids.none { it is ThreadListItem.Child })
  }

  @Test
  fun `a closed section has its head only, and a search shows every match`() {
    val items = threadListItems(state, "", collapsed = setOf(SETTLED_ID), closedKids = emptySet())
    val settled = items.single { it.key == "group:settled" } as ThreadListItem.Head
    assertTrue(settled.closed)
    assertTrue(items.none { it.key == "settled:S" })
    // A search: what was found is shown in a closed section too, and the archived link is not, as it is not searched.
    val found = threadListItems(state.search("S"), "S", collapsed = setOf(SETTLED_ID), closedKids = emptySet())
    assertEquals(listOf("group:settled", "settled:S"), found.map { it.key })
    assertEquals(false, (found[0] as ThreadListItem.Head).closed)
  }

  @Test
  fun `the shown thread ids and a thread's place come from the items`() {
    val items = threadListItems(state, "", collapsed = setOf(SETTLED_ID), closedKids = emptySet())
    assertEquals(listOf("D", "W", "A", "B"), idsOfShown(items))
    assertEquals(2, listIndex(items, "W"))
    assertEquals(5, listIndex(items, "A"))
    assertNull(listIndex(items, "S"))
  }

  @Test
  fun `a row in another section or in another order is a re-sort, a fold, a filter, a new row and a new time are not`() {
    val items = threadListItems(state, "", emptySet(), emptySet())
    fun of(vararg groups: ThreadGroup) = threadListItems(ThreadsPanelState(groups.toList()), "", emptySet(), emptySet())
    val working = state.groups[1]
    val done = state.groups[2]
    assertTrue(resorted(of(working, done), of(done.copy(rows = listOf(row("W")) + done.rows))), "W ended: Working to Done")
    assertTrue(resorted(items, items.reversed()), "another order")
    assertEquals(false, resorted(items, items))
    assertEquals(false, resorted(items, threadListItems(state, "", setOf(DONE_ID), setOf("W"))), "folds")
    assertEquals(false, resorted(items, threadListItems(state.search("S"), "S", emptySet(), emptySet())), "a filter")
    assertEquals(false, resorted(of(done), of(done.copy(rows = listOf(row("N")) + done.rows))), "a new row")
    assertEquals(false, resorted(of(done), of(done.copy(rows = done.rows.map { it.copy(time = "2m") }))), "new times")
    assertEquals(false, resorted(emptyList(), items), "the first list")
  }

  // --- the hold ---------------------------------------------------------------------------------------------------------

  private fun thread(id: String, state: ThreadState, finishedAt: Long? = 10, readAt: Long = 100) =
    J3Thread(id, "Title $id", "/p/alpha", "replay", null, state, "session-$id", 0, 0, finishedAt = finishedAt, outcome = TurnOutcome.DONE, readAt = readAt)

  private val now = 1_000_000L

  @Test
  fun `a held row keeps its place with its new words, and a section it alone would start waits for it`() {
    val drawn = threadsPanelState(listOf(thread("A", ThreadState.IDLE), thread("B", ThreadState.IDLE), thread("C", ThreadState.IDLE)), nowMs = now)
    // B starts to wait while the pointer is on it.
    val next = threadsPanelState(listOf(thread("A", ThreadState.IDLE), thread("B", ThreadState.WAITING), thread("C", ThreadState.IDLE)), nowMs = now)
    assertEquals(listOf("needs-you", "done"), next.groups.map { it.id })
    val held = holdRows(drawn, next, setOf("B"))
    val done = held.groups.single { it.id == DONE_ID }
    assertEquals(listOf("A", "B", "C"), done.rows.map { it.threadId })
    // Its new words: the row says Approval where it is.
    assertEquals(ThreadStatus.APPROVAL, done.rows[1].status)
    assertEquals(RowKind.NEEDS_YOU, done.rows[1].kind)
    // The heads count the sections as they are now: Done has two, Needs you has one, although its row is drawn in Done.
    assertEquals(2, done.count)
    assertTrue(held.groups.none { it.id == NEEDS_YOU_ID })
    // The bottom bar is the new one's.
    assertEquals(next.summary, held.summary)
    assertEquals(next.needsYouCount, held.needsYouCount)
    // Its key stays: it is drawn in the section it was in.
    val items = threadListItems(held, "", emptySet(), emptySet())
    assertTrue(items.any { it.key == "done:B" })
    assertTrue(items.none { it.key == "needs-you:B" })
    // A section that only the held row would start is not drawn until the row is let go: a head over the row would
    // move it under the pointer (Review focus 2).
    assertTrue(items.none { it.key == "group:needs-you" })
    assertEquals(listOf("group:done", "done:A", "done:B", "done:C"), items.map { it.key }.filter { it != "archived-link" })
  }

  @Test
  fun `a held row keeps its place in a section that is gone from the new list`() {
    val drawn = threadsPanelState(listOf(thread("A", ThreadState.WORKING, finishedAt = null), thread("B", ThreadState.IDLE)), nowMs = now)
    assertEquals(listOf("working", "done"), drawn.groups.map { it.id })
    // A stops working while the pointer is on it: Working is empty in the new list.
    val next = threadsPanelState(listOf(thread("A", ThreadState.IDLE), thread("B", ThreadState.IDLE)), nowMs = now)
    val held = holdRows(drawn, next, setOf("A"))
    assertEquals(listOf("working", "done"), held.groups.map { it.id })
    assertEquals(listOf("A"), held.groups[0].rows.map { it.threadId })
    assertEquals(0, held.groups[0].count)
    assertEquals(listOf("B"), held.groups[1].rows.map { it.threadId })
    assertEquals(2, held.groups[1].count)
  }

  @Test
  fun `a held row keeps its place when the row above it moves after it`() {
    fun rowOf(id: String) = ThreadRow(id, "Title $id", "")
    val drawn = ThreadsPanelState(listOf(ThreadGroup("Needs you", listOf(rowOf("A"), rowOf("B"), rowOf("C")), NEEDS_YOU_ID)))
    // A became a question and goes after the others; B is under the pointer.
    val next = ThreadsPanelState(listOf(ThreadGroup("Needs you", listOf(rowOf("B"), rowOf("C"), rowOf("A")), NEEDS_YOU_ID)))
    val held = holdRows(drawn, next, setOf("B"))
    assertEquals(listOf("C", "B", "A"), held.groups.single().rows.map { it.threadId })
    // Two held rows keep their places.
    val two = holdRows(drawn, ThreadsPanelState(listOf(ThreadGroup("Needs you", listOf(rowOf("C"), rowOf("B"), rowOf("A")), NEEDS_YOU_ID))), setOf("A", "B"))
    assertEquals(listOf("A", "B", "C"), two.groups.single().rows.map { it.threadId })
  }

  @Test
  fun `a held thread that is gone is dropped`() {
    val drawn = threadsPanelState(listOf(thread("A", ThreadState.IDLE), thread("B", ThreadState.IDLE)), nowMs = now)
    val next = threadsPanelState(listOf(thread("A", ThreadState.IDLE)), nowMs = now)
    val held = holdRows(drawn, next, setOf("B"))
    assertEquals(listOf("A"), held.groups.flatMap { it.rows }.map { it.threadId })
    assertEquals(next, held)
  }

  @Test
  fun `release moves the row`() {
    val drawn = threadsPanelState(listOf(thread("A", ThreadState.IDLE), thread("B", ThreadState.IDLE)), nowMs = now)
    val next = threadsPanelState(listOf(thread("A", ThreadState.IDLE), thread("B", ThreadState.WAITING)), nowMs = now)
    assertEquals(next, holdRows(drawn, next, emptySet()))
    assertEquals(listOf("B"), holdRows(drawn, next, emptySet()).groups.single { it.id == NEEDS_YOU_ID }.rows.map { it.threadId })
  }

  @Test
  fun `Next and Previous go by the drawn order`() {
    val drawn = threadsPanelState(listOf(thread("A", ThreadState.IDLE), thread("B", ThreadState.IDLE), thread("C", ThreadState.IDLE)), nowMs = now)
    val next = threadsPanelState(listOf(thread("A", ThreadState.IDLE), thread("B", ThreadState.WAITING), thread("C", ThreadState.IDLE)), nowMs = now)
    val ids = idsOfShown(threadListItems(holdRows(drawn, next, setOf("B")), "", emptySet(), emptySet()))
    assertEquals(listOf("A", "B", "C"), ids)
    assertEquals("C", neighbourThread(ids, "B", forward = true))
    assertEquals("A", neighbourThread(ids, "B", forward = false))
  }

  // --- the heads and the bottom bar under a filter ----------------------------------------------------------------------

  private fun inProject(id: String, project: String, state: ThreadState, label: String? = null, unread: Boolean = false) =
    J3Thread(id, "Title $id", project, "replay", null, state, "session-$id", 0, 0, finishedAt = 10, outcome = TurnOutcome.DONE, readAt = if (unread) 0 else 100, label = label)

  private val every = listOf(
    inProject("a1", "/p/alpha", ThreadState.WORKING, label = "Blue"),
    inProject("a2", "/p/alpha", ThreadState.WAITING),
    inProject("b1", "/p/beta", ThreadState.WORKING),
    inProject("b2", "/p/beta", ThreadState.WAITING, label = "Blue"),
    inProject("b3", "/p/beta", ThreadState.IDLE, unread = true),
  )

  private fun built(project: String?, marks: MarksFilter = MarksFilter()) =
    threadListState(every, every, project, marks, selected = null, scratchIds = emptySet(), nowMs = now)

  @Test
  fun `under a project filter the heads count the shown threads and the bottom bar counts every thread`() {
    val state = built("/p/alpha")
    assertEquals(1, state.groups.single { it.id == WORKING_ID }.count)
    assertEquals(1, state.groups.single { it.id == NEEDS_YOU_ID }.count)
    assertEquals(2, state.workingCount)
    assertEquals(2, state.needsYouCount)
    assertEquals("2 working · 2 need you", state.summary)
  }

  @Test
  fun `the same under a label filter and Unread only`() {
    val blue = built(null, MarksFilter(labels = setOf("Blue")))
    assertEquals(1, blue.groups.single { it.id == WORKING_ID }.count)
    assertEquals(1, blue.groups.single { it.id == NEEDS_YOU_ID }.count)
    assertEquals("2 working · 2 need you", blue.summary)
    assertTrue(blue.filtered)
    val unread = built(null, MarksFilter(unreadOnly = true))
    assertEquals(listOf(DONE_ID), unread.groups.map { it.id })
    assertEquals(1, unread.groups.single().count)
    assertEquals(2, unread.workingCount)
    assertEquals(2, unread.needsYouCount)
  }

  @Test
  fun `with no filter the two agree`() {
    val state = built(null)
    assertEquals(state.workingCount, state.groups.single { it.id == WORKING_ID }.count)
    assertEquals(state.needsYouCount, state.groups.single { it.id == NEEDS_YOU_ID }.count)
    assertEquals("2 working · 2 need you", state.summary)
  }
}
