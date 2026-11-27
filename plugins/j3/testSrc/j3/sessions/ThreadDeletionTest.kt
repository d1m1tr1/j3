package j3.sessions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThreadDeletionTest {
  @Test
  fun `a thread counts as being deleted from the first step to the last, and a session made meanwhile is closed too`() {
    val deleting = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    val steps = ArrayList<String>()
    var live = 1
    assertTrue(beginDeletion(deleting, "A"))
    // Asked twice: the second one does nothing.
    assertFalse(beginDeletion(deleting, "A"))
    assertTrue("A" in deleting)
    finishDeletion(
      deleting, "A",
      close = { id -> steps += "close $id (${id in deleting})"; live = 0 },
      // Somebody opens the thread again in this moment, and a new session is made for it.
      delete = { id -> steps += "delete $id (${id in deleting})"; live = 1 },
    )
    assertEquals(listOf("close A (true)", "delete A (true)", "close A (true)"), steps)
    assertEquals(0, live)
    assertFalse("A" in deleting)
  }

  @Test
  fun `a deletion that fails still lets go of the thread`() {
    val deleting = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    beginDeletion(deleting, "A")
    runCatching { finishDeletion(deleting, "A", close = {}, delete = { error("disk") }) }
    assertFalse("A" in deleting)
  }
}
