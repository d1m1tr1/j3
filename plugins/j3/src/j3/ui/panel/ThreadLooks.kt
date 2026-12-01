package j3.ui.panel

import j3.threads.ThreadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Tells the store which threads were looked at, one at a time and off the UI thread, in the order of the changes of
 * the tab and the clicks of Mark Unread. A tab left before a click is noted before it, so it does not make the
 * thread read again. [inFront] is the thread whose tab is in front now.
 */
class ThreadLooks(private val store: ThreadStore, private val scope: CoroutineScope, private val now: () -> Long = System::currentTimeMillis, private val inFront: () -> String?) {
  private val queue = Dispatchers.IO.limitedParallelism(1)

  /** The tab of [first] was in front when the window was made. Noted only while it still is. */
  fun opened(first: String): Job? = scope.launch(queue) { store.markRead(first) { inFront() == first } }

  /** The tab of [left] was left and the tab of [came] came to the front at [at]. Null when neither is a thread's. */
  fun tabChanged(left: String?, came: String?, at: Long): Job? {
    if (left == null && came == null) return null
    return scope.launch(queue) {
      if (left != null) store.markRead(left, at, leaving = true)
      if (came != null) store.markRead(came, at) { inFront() == came }
    }
  }

  /** Marks [threadId] unread. Whether it is in front is what it is at the click; the thread in front becomes unread when its tab is left. */
  fun markUnread(threadId: String): Job {
    val visible = inFront() == threadId
    return scope.launch(queue) { store.markUnread(threadId) { visible } }
  }

  /** Marks [threadId] read as of this moment, in the order of the clicks and the changes of the tab: a turn that ends while the write waits stays unread. */
  fun markSeen(threadId: String): Job {
    val at = now()
    return scope.launch(queue) { store.markSeen(threadId, at) }
  }
}
