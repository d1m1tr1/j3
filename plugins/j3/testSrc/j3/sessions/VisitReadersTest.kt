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
  fun `closing j3 asks while a thread is in the terminal`() {
    val asked = ArrayList<VisitQuestion>()
    var count = 0
    var answer = 0
    val exit = VisitExit({ count }) { asked += it; answer }
    assertTrue(exit.canExitApplication() && exit.canRestartApplication())
    assertEquals(0, asked.size)
    count = 1
    assertEquals(false, exit.canExitApplication())
    assertEquals(VisitQuestion("Quit j3 with a thread in the terminal?", "Its terminal ends with j3. The conversation is kept, and the thread is back when j3 starts again.", "Keep j3 Open", "Quit"), asked.last())
    count = 2
    answer = 1
    assertTrue(exit.canRestartApplication())
    assertEquals(VisitQuestion("Restart j3 with 2 threads in the terminal?", "Their terminals end with j3. The conversations are kept, and the threads are back when j3 starts again.", "Keep j3 Open", "Restart"), asked.last())
  }
}
