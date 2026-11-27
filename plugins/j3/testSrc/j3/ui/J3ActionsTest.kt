package j3.ui

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class J3ActionsTest {
  private val rows = listOf("A", "B", "C")

  @Test
  fun `the next and the previous thread are the neighbours in the list as shown, round and round`() {
    assertEquals("B", neighbourThread(rows, "A", forward = true))
    assertEquals("C", neighbourThread(rows, "B", forward = true))
    assertEquals("A", neighbourThread(rows, "C", forward = true))
    assertEquals("C", neighbourThread(rows, "A", forward = false))
    assertEquals("A", neighbourThread(rows, "B", forward = false))
  }

  @Test
  fun `with no thread in front, or one that is not in the list, next is the first and previous the last`() {
    assertEquals("A", neighbourThread(rows, null, forward = true))
    assertEquals("C", neighbourThread(rows, null, forward = false))
    assertEquals("A", neighbourThread(rows, "gone", forward = true))
    assertEquals("C", neighbourThread(rows, "gone", forward = false))
  }

  @Test
  fun `there is no neighbour in an empty list or beside the only thread`() {
    assertNull(neighbourThread(emptyList(), "A", forward = true))
    assertNull(neighbourThread(emptyList(), null, forward = false))
    assertNull(neighbourThread(listOf("A"), "A", forward = true))
    assertNull(neighbourThread(listOf("A"), "A", forward = false))
    assertEquals("A", neighbourThread(listOf("A"), null, forward = true))
  }

  @Test
  fun `the rows of the list are taken group by group, as they are shown`() {
    val state = ThreadsPanelState(listOf(
      ThreadGroup("Working", listOf(ThreadRow("W", "w", ""))),
      ThreadGroup("alpha", listOf(ThreadRow("A", "a", ""), ThreadRow("B", "b", ""))),
      ThreadGroup("Settled", listOf(ThreadRow("S", "s", ""))),
    ))
    assertEquals(listOf("W", "A", "B", "S"), shownThreadIds(state))
    // A closed group shows no rows, so Next does not go into it.
    assertEquals(listOf("W", "A", "B"), shownThreadIds(state, collapsed = setOf("Settled")))
    assertEquals(listOf("S"), shownThreadIds(state, collapsed = setOf("Working", "alpha")))
    // A search shows what it finds, also in a closed group, and nothing else.
    assertEquals(listOf("B"), shownThreadIds(state, query = "b"))
    assertEquals(listOf("S"), shownThreadIds(state, query = " S ", collapsed = setOf("Settled")))
    assertEquals(emptyList<String>(), shownThreadIds(state, query = "nothing"))
  }

  @Test
  fun `an action acts on the thread in front only when what is known about it is about that thread`() {
    val known = FrontThread("A", "/x/alpha", canSettle = true, canStop = false)
    assertEquals(known, currentFront(known, "A"))
    // The tab changed a moment ago and what is known is still about the tab before.
    assertNull(currentFront(known, "B"))
    assertNull(currentFront(known, null))
    assertNull(currentFront(null, "A"))
  }

  private fun thread(state: ThreadState, project: String = "/x/alpha") = J3Thread("A", "Title", project, "replay", null, state, null, 0, 0)

  @Test
  fun `what can be done with the thread in front follows its state`() {
    assertNull(frontThread(null))
    val idle = frontThread(thread(ThreadState.IDLE))!!
    assertEquals(FrontThread("A", project = "/x/alpha", canSettle = true, canStop = false), idle)
    assertEquals(FrontThread("A", "/x/alpha", canSettle = true, canStop = false), frontThread(thread(ThreadState.IDLE).copy(outcome = TurnOutcome.FAILED, finishedAt = 5)))
    // The menu offers Settle for an idle thread only; so does the key.
    assertEquals(FrontThread("A", "/x/alpha", canSettle = false, canStop = true), frontThread(thread(ThreadState.WORKING)))
    assertEquals(FrontThread("A", "/x/alpha", canSettle = false, canStop = true), frontThread(thread(ThreadState.WAITING)))
    assertEquals(FrontThread("A", "/x/alpha", canSettle = false, canStop = false), frontThread(thread(ThreadState.SETTLED)))
    // Nothing here asks the file system: a folder that does not exist is taken as it is written.
    assertEquals("/no/such/folder", frontThread(thread(ThreadState.IDLE, "/no/such/folder"))!!.project)
  }

  @Test
  fun `a key that j3 gives a meaning in its window runs the j3 action and nothing else`() {
    // ⌘K: the platform's Commit and j3's palette.
    assertEquals(KeyOrder(first = listOf(1), suppressed = listOf(0, 2)), keyOrder(listOf("CheckinProject", "j3.Palette", null)))
    assertEquals(KeyOrder(listOf(0), listOf(1)), keyOrder(listOf("j3.NewThread", "NewElement")))
    for (id in listOf("j3.Palette", "j3.NewThread", "j3.NewThreadInProject", "j3.SettleThread", "j3.NextThread", "j3.PreviousThread", "j3.FocusComposer",
                      "j3.StopTurn", "j3.ToggleThreads", "j3.ToggleThreadPanel", "j3.ToggleTerminal", "j3.PinThread")) {
      assertEquals(KeyOrder(listOf(1), listOf(0)), keyOrder(listOf("Other", id)), id)
    }
  }

  @Test
  fun `keys that j3 shares with the platform, and keys without a j3 action, are left as they are`() {
    assertNull(keyOrder(listOf("Find", "Replace")))
    assertNull(keyOrder(emptyList()))
    // Find in Thread and Comment for Agent are only there in their own places: elsewhere the platform's action must run.
    assertNull(keyOrder(listOf("Find", "j3.FindInThread")))
    assertNull(keyOrder(listOf("j3.CommentForAgent", "Other")))
    // A j3 action alone needs no ordering.
    assertNull(keyOrder(listOf("j3.Palette")))
    assertFalse(ownsItsKey("j3.FindInThread"))
    // In a modal window (a file chooser, the settings) the j3 actions do not run, so the key stays the window's own.
    assertNull(keyOrder(listOf("FileChooser.NewFolder", "j3.NewThread"), inModalWindow = true))
    assertEquals(KeyOrder(listOf(1), listOf(0)), keyOrder(listOf("FileChooser.NewFolder", "j3.NewThread"), inModalWindow = false))
    assertTrue(ownsItsKey("j3.StopTurn"))
  }
}
