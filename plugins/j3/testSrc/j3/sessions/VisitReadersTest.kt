package j3.sessions

import j3.palette.MessageIndex
import j3.talk.readThread
import j3.talk.searchHistory
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TerminalVisit
import j3.threads.TranscriptItem
import j3.threads.VisitMessage
import j3.threads.VisitState
import j3.threads.beginVisit
import j3.threads.visitReturns
import j3.ui.RowAct
import j3.ui.chat.findInThread
import j3.ui.rowMenu
import j3.ui.settleInStore
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What was said in the terminal is part of the conversation for whoever reads or searches it, and a stay there is not cut off (#30). */
class VisitReadersTest {
  private val items = listOf(
    TranscriptItem.UserMessage("t1-u", "Round the totals"), TranscriptItem.AgentMessage("t1-a", "Done."),
    TranscriptItem.Visit("visit-v1", "claude", 1, 2, messages = listOf(VisitMessage(true, "Fix the tax line"), VisitMessage(false, "The tax line is fixed"))),
    TranscriptItem.UserMessage("t2-u", "Go on"),
  )
  private val order = listOf("Round the totals", "Done.", "Fix the tax line", "The tax line is fixed", "Go on")

  private fun assertOrder(text: String) {
    val places = order.map { text.indexOf(it) }
    assertTrue(places.all { it >= 0 } && places == places.sorted(), "$places in $text")
  }

  @Test
  fun `another agent gets what was said there, in its place`() {
    assertOrder(handoffText(items, { it })!!)
    val switched = switchText(items, { it })!!
    assertOrder(switched.text)
    assertTrue("User: Fix the tax line" in switched.text && "Agent: The tax line is fixed" in switched.text)
    assertOrder(readThread(items))
    // The secrets are taken out of it, too.
    assertTrue("tax" !in handoffText(items, { it.replace("tax", "***") })!!)
  }

  @Test
  fun `a search finds it at its line`() {
    assertEquals(listOf("visit-v1" to 2), findInThread(items, "tax line").map { it.itemKey to it.occurrences })
    val found = searchHistory("t", items, "is fixed", 10, null)!!
    assertTrue("visit-v1" in found.toString(), "$found")
    val index = MessageIndex()
    index.put("t", "Title", items)
    assertEquals(listOf("visit-v1"), index.search("tax line").map { it.itemKey })
  }

  @Test
  fun `a thread in the terminal is not settled or deleted, and its menu says why`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/tmp", "claude", null, "New thread").id
    store.update(id) { it.copy(sessionId = "s1") }
    store.beginVisit(id, TerminalVisit("v1", "claude", "s1"))
    for (state in listOf(VisitState.IN_TERMINAL, VisitState.RETURNING)) {
      assertEquals(state, store.get(id)!!.visit!!.state)
      assertNull(settleInStore(store, id, true))
      assertEquals(ThreadState.IDLE, store.get(id)!!.state)
      val menu = rowMenu(store.get(id)!!, unread = false, scratch = false)
      for (act in listOf(RowAct.SETTLE, RowAct.DELETE)) assertEquals("Return from the terminal first", menu.single { it.act == act }.why, "$act")
      store.visitReturns(id, "v1", 5)
    }
    store.update(id) { it.copy(visit = it.visit!!.copy(state = VisitState.CANNOT_RETURN)) }
    // Nothing runs there any more: the user may be done with it.
    assertNull(rowMenu(store.get(id)!!, unread = false, scratch = false).single { it.act == RowAct.DELETE }.why)
    assertNotNull(settleInStore(store, id, true))
  }

  @Test
  fun `closing j3 or a window asks while a thread is in the terminal, and once`() {
    val asked = ArrayList<VisitQuestion>()
    var there = emptySet<String>()
    var answer = 0
    var now = 0L
    val exit = VisitExit({ there }, now = { now }) { asked += it; answer }
    assertTrue(exit.canExitApplication() && exit.canRestartApplication() && exit.mayClose(emptySet()))
    assertEquals(0, asked.size)
    there = setOf("v1")
    assertEquals(false, exit.canExitApplication())
    assertEquals(VisitQuestion("Quit j3 with a thread in the terminal?", "Its terminal ends with j3. The conversation is kept, and the thread is back when j3 starts again.", "Keep j3 Open", "Quit"), asked.last())
    assertEquals(false, exit.mayClose(there))
    assertEquals(VisitQuestion("Close this window with a thread in the terminal?", "Its terminal ends with the window. The conversation is kept, and the thread comes back.", "Keep It Open", "Close"), asked.last())
    there = setOf("v1", "v2")
    answer = 1
    assertTrue(exit.canRestartApplication())
    assertEquals(VisitQuestion("Restart j3 with 2 threads in the terminal?", "Their terminals end with j3. The conversations are kept, and the threads are back when j3 starts again.", "Keep j3 Open", "Restart"), asked.last())
    // The windows close with j3: the user has said it already. Not for a stay that began since, and not later.
    val before = asked.size
    assertTrue(exit.mayClose(setOf("v2")))
    assertEquals(before, asked.size)
    answer = 0
    assertEquals(false, exit.mayClose(setOf("v3")))
    now += 60_001
    assertEquals(false, exit.mayClose(setOf("v2")))
  }

  @Test
  fun `a yes to a change of the workspace counts for that change only`() = kotlinx.coroutines.runBlocking {
    var asked = 0
    var answer = 1
    val there = setOf("v1")
    val exit = VisitExit({ there }, now = { 0L }) { asked++; answer }
    // The window that is replaced closes in it, and does not ask again.
    assertTrue(exit.during({ exit.mayClose(there) }) { assertTrue(exit.mayClose(there)) })
    assertEquals(1, asked)
    // The new workspace did not open, or the change was stopped: the window is still there, and asks when it closes.
    exit.during({ exit.mayClose(there) }) { }
    assertEquals(2, asked)
    exit.mayClose(there)
    assertEquals(3, asked)
    exit.during({ true }) { }
    val failing = VisitExit({ there }, now = { 0L }) { asked++; answer }
    runCatching { failing.during({ failing.mayClose(there) }) { throw java.util.concurrent.CancellationException("stopped") } }
    assertEquals(4, asked)
    answer = 0
    assertEquals(false, failing.mayClose(there))
    assertEquals(5, asked)
    // A no changes nothing.
    assertEquals(false, failing.during({ failing.mayClose(there) }) { error("it does not run") })
  }

  @Test
  fun `a long stay is found by its last words, and each message on its own`() {
    val long = listOf(TranscriptItem.UserMessage("t1-u", "Hello"), TranscriptItem.Visit("visit-v1", "claude", 1, 2, messages = List(4) { VisitMessage(it % 2 == 0, "part $it " + "x".repeat(20_000)) } + VisitMessage(false, "the last words")))
    val found = searchHistory("t", long, "last words", 10, null)!!
    assertTrue("visit-v1-4" in found.toString() && "terminal" in found.toString() && "\"partial\":false" in found.toString(), "$found")
    // The next page goes on inside the stay.
    val next = searchHistory("t", long, "part", 1, "visit-v1-3")!!
    assertTrue("visit-v1-2" in next.toString() && "\"turn\":1" in next.toString(), "$next")
    val index = MessageIndex(maxThreadBytes = 2 * 30_000)
    index.put("t", "Title", long)
    assertEquals(listOf("visit-v1"), index.search("the last words").map { it.itemKey })
  }

  @Test
  fun `another thread reads no secret of j3 that was said there`() {
    val told = listOf(TranscriptItem.Visit("visit-v1", "claude", 1, 2, messages = listOf(VisitMessage(true, "It has J3_TALK_SECRET=abcdefghijklmnopqrstuvwxyz012345 in it"))))
    val read = readThread(told, mask = handoffMask(emptyList()))
    assertTrue("abcdefghijklmnop" !in read && "It has" in read, read)
  }

  @Test
  fun `why a thread cannot go is known without its session`() = withTempHome {
    val store = ThreadStore()
    val id = store.create(j3.J3Paths.home().toString(), "claude", null, "New thread").id
    val session = "01a2b03a-bb27-7c01-8914-1757300e5296"
    fun why(change: (j3.threads.J3Thread) -> j3.threads.J3Thread) = visitRefusal(change(store.get(id)!!.copy(sessionId = session)), VisitLink.shared)
    assertNull(why { it })
    assertEquals(VisitRefusal.NO_SESSION, why { it.copy(sessionId = null) })
    assertEquals(VisitRefusal.WORKING, why { it.copy(state = ThreadState.WORKING) })
    assertEquals(VisitRefusal.QUESTION, why { it.copy(state = ThreadState.WAITING) })
    assertEquals(VisitRefusal.BACKGROUND, why { it.copy(live = it.live.copy(commands = 1)) })
    assertEquals(VisitRefusal.CLOSED, why { it.copy(state = ThreadState.SETTLED) })
    fun away(state: VisitState) = why { it.copy(visit = TerminalVisit("v1", "claude", session, state = state)) }
    assertEquals(VisitRefusal.AWAY, away(VisitState.IN_TERMINAL))
    // Its program has ended: the menu does not say that it goes on there.
    assertEquals(VisitRefusal.NOT_BACK, away(VisitState.CANNOT_RETURN))
    assertNull(j3.ui.chat.visitEntry(VisitRefusal.NOT_BACK, "Claude Code"))
  }
}
