package j3.ui

import j3.palette.PaletteItem
import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The list's search, with what the message index found. */
class ThreadsSearchTest {
  private fun thread(id: String, title: String, project: String = "/x/alpha", state: ThreadState = ThreadState.IDLE) =
    J3Thread(id, title, project, "replay", null, state, "session-$id", 0, 0)

  private fun hit(threadId: String, key: String, snippet: String) = PaletteItem.MessageItem(threadId, key, snippet, "title of $threadId")

  private val state = threadsPanelState(listOf(
    thread("A", "Share links"),
    thread("B", "Billing page", project = "/x/beta"),
    thread("C", "Dark mode", state = ThreadState.SETTLED),
    thread("D", "Working on it", state = ThreadState.WORKING),
  ))

  @Test
  fun `search progress covers debounce, partial results and replacement queries`() {
    assertEquals(false, MessageHits().searching(" a "))
    assertEquals(true, MessageHits().searching("ab"))
    assertEquals(true, MessageHits("ab", pending = true).searching(" ab "))
    assertEquals(true, MessageHits("a").searching("ab"))
    assertEquals(false, MessageHits("ab").searching(" ab "))
    assertEquals(false, MessageHits("ab", pending = true).searching(" "))
  }

  @Test
  fun `threads found by title or project come first, then the threads found only by a message, with the snippet under the title`() {
    val found = state.search("share", listOf(hit("C", "t2-a", "…we share the token…"), hit("B", "t1-u", "share it")))
    assertEquals(listOf("Done", "In messages"), found.groups.map { it.title })
    assertEquals(listOf("A"), found.groups[0].rows.map { it.threadId })
    // In the order the hits came: the index gives the newest first.
    assertEquals(listOf("C" to "…we share the token…", "B" to "share it"), found.groups[1].rows.map { it.threadId to it.subtitle })
    // The row is the thread's own row otherwise: its title, status and project.
    assertEquals(listOf("Dark mode" to ThreadStatus.SETTLED, "Billing page" to ThreadStatus.IDLE), found.groups[1].rows.map { it.title to it.status })
    assertEquals(MESSAGES_ID, found.groups[1].id)
    // A thread found by a message is drawn with the words that were found under its title, a settled one too.
    assertEquals(listOf(RowKind.FOUND, RowKind.FOUND), found.groups[1].rows.map { it.kind })
    assertTrue(found.groups.map { it.id }.toSet().size == 2)
  }

  @Test
  fun `each thread is shown once - by its title when that matches, and once for many messages`() {
    val found = state.search("share", listOf(hit("A", "t1-u", "share one"), hit("B", "t3-a", "share newest"), hit("B", "t1-u", "share oldest")))
    assertEquals(listOf("A", "B"), found.groups.flatMap { it.rows }.map { it.threadId })
    assertEquals("", found.groups[0].rows.single().subtitle)
    assertEquals("share newest", found.groups[1].rows.single().subtitle)
  }

  @Test
  fun `a query of one character, or none, does not look at messages`() {
    val hits = listOf(hit("B", "t1-u", "s"))
    assertEquals(state, state.search(" ", hits))
    assertEquals(listOf("A"), state.search("s", hits).groups.flatMap { it.rows }.map { it.threadId }.filter { it == "A" || it == "B" })
    assertTrue(state.search("q", hits).groups.isEmpty())
    assertEquals(listOf("B"), state.search("qq", listOf(hit("B", "t1-u", "qq"))).groups.single().rows.map { it.threadId })
  }

  @Test
  fun `a message of a thread the list does not show is not a row`() {
    // Another project is picked, or the thread was deleted a moment ago.
    assertTrue(state.search("zz", listOf(hit("gone", "t1-u", "zz top"))).groups.isEmpty())
  }

  @Test
  fun `hits are used only for the query they were found for`() {
    val hits = MessageHits("share", listOf(hit("B", "t1-u", "share it")))
    assertEquals(hits.items, hits.forQuery(" share "))
    assertEquals(emptyList<PaletteItem.MessageItem>(), hits.forQuery("shar"))
    assertEquals(emptyList<PaletteItem.MessageItem>(), MessageHits().forQuery("share"))
  }

  @Test
  fun `next and previous go through the threads found by a message too`() {
    val hits = listOf(hit("C", "t2-a", "share"))
    assertEquals(listOf("A", "C"), shownThreadIds(state, "share", INITIALLY_COLLAPSED, hits))
    // The list works its rows out once and takes the ids from them.
    assertEquals(listOf("A", "C"), idsOfShown(state.search("share", hits), "share", INITIALLY_COLLAPSED))
    assertEquals(listOf("A", "B", "D"), idsOfShown(state, "", INITIALLY_COLLAPSED).sorted())
  }

  @Test
  fun `the threads whose messages the list may show are the ones it has rows for`() {
    assertEquals(setOf("A", "B", "C", "D"), state.threadIds)
    assertEquals(emptySet<String>(), ThreadsPanelState(emptyList()).threadIds)
  }
}
