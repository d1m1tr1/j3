package j3.ui.panel

import j3.threads.ThreadStore
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThreadLooksTest {
  private class Fixture(val store: ThreadStore, val a: String, val b: String)

  private fun fixture(): Fixture {
    val store = ThreadStore()
    val a = store.create("/repo", "replay", null, "A").id
    val b = store.create("/repo", "replay", null, "B").id
    for (id in listOf(a, b)) store.update(id) { it.copy(finishedAt = 5L) }
    return Fixture(store, a, b)
  }

  @Test
  fun `Mark Unread after leaving the tab comes after the look the leaving noted`() = withTempHome {
    val f = fixture()
    var front: String? = f.a
    val scope = CoroutineScope(SupervisorJob())
    val looks = ThreadLooks(f.store, scope) { front }
    runBlocking {
      looks.opened(f.a)?.join()
      // The tab of B comes to the front, then the user marks A unread from the list.
      front = f.b
      val left = looks.tabChanged(left = f.a, came = f.b, at = 100L)
      val unread = looks.markUnread(f.a)
      left?.join()
      unread.join()
    }
    assertEquals(0L, f.store.get(f.a)?.readAt)
    assertEquals(100L, f.store.get(f.b)?.readAt)
    scope.cancel()
  }

  @Test
  fun `Mark Unread on the thread in front is applied when its tab is left`() = withTempHome {
    val f = fixture()
    var front: String? = f.a
    val scope = CoroutineScope(SupervisorJob())
    val looks = ThreadLooks(f.store, scope) { front }
    runBlocking {
      looks.opened(f.a)?.join()
      looks.markUnread(f.a).join()
      // Still in front: read.
      assertTrue(f.store.get(f.a)!!.readAt > 0)
      front = f.b
      looks.tabChanged(left = f.a, came = f.b, at = System.currentTimeMillis() + 1_000)?.join()
    }
    assertEquals(0L, f.store.get(f.a)?.readAt)
    scope.cancel()
  }

  @Test
  fun `a tab that is no longer in front when its look runs is not noted as read`() = withTempHome {
    val f = fixture()
    var front: String? = f.b
    val scope = CoroutineScope(SupervisorJob())
    val looks = ThreadLooks(f.store, scope) { front }
    runBlocking {
      front = f.a
      looks.tabChanged(left = null, came = f.b, at = 100L)?.join()
    }
    assertEquals(0L, f.store.get(f.b)?.readAt)
    scope.cancel()
  }

  @Test
  fun `Mark Read reads the thread as of the click, not as of the write`() = withTempHome {
    val f = fixture()
    val scope = CoroutineScope(SupervisorJob())
    val asked = ArrayList<Thread>()
    val looks = ThreadLooks(f.store, scope, now = { asked += Thread.currentThread(); 7L }) { null }
    runBlocking { looks.markSeen(f.a).join() }
    // The time is taken where the click is, before the write waits its turn: a turn that ends meanwhile stays unread.
    assertEquals(listOf(Thread.currentThread()), asked)
    assertEquals(7L, f.store.get(f.a)?.readAt)
    scope.cancel()
  }
}
