package j3.repos

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PlaceSelectionTest {
  @Test
  fun `the thread is given for the tab and chooser it was worked out for`() {
    val selection = PlaceSelection()
    selection.publish("A", tab = "A", filter = "/p/a")
    assertEquals("A", selection.actionThread(tab = "A", filter = "/p/a"))
  }

  @Test
  fun `after a switch of tab and before the next publish no thread is given`() {
    val selection = PlaceSelection()
    selection.publish("A", tab = "A", filter = "/p/a")
    // The tab is B now; the selection is still A's.
    assertNull(selection.actionThread(tab = "B", filter = "/p/a"))
    assertNull(selection.actionThread(tab = "A", filter = "/p/b"))
  }

  @Test
  fun `the thread and what it was worked out for are read as one value`() {
    val selection = PlaceSelection()
    selection.publish("A", tab = "A", filter = "/p/a")
    val writer = Thread {
      repeat(200_000) { i ->
        if (i % 2 == 0) selection.publish("B", tab = "B", filter = "/p/b") else selection.publish("A", tab = "A", filter = "/p/a")
      }
    }
    writer.start()
    var wrong = 0
    // B's context must never get thread A, and A's never B.
    while (writer.isAlive) {
      if (selection.actionThread(tab = "B", filter = "/p/b") == "A") wrong++
      if (selection.actionThread(tab = "A", filter = "/p/a") == "B") wrong++
    }
    writer.join()
    assertEquals(0, wrong)
  }

  @Test
  fun `the published thread is the one the windows follow`() {
    val selection = PlaceSelection()
    selection.publish("A", tab = "A", filter = null)
    assertEquals("A", selection.current.value.thread)
    selection.publish(null, tab = "B", filter = "/p/b")
    assertNull(selection.current.value.thread)
  }
}
