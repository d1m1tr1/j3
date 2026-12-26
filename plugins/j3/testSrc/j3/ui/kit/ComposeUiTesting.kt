package j3.ui.kit

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import kotlinx.coroutines.test.StandardTestDispatcher

/**
 * Runs a Compose UI test whose effects resume on the test's own thread, as they resume on the UI thread in the app.
 * Without a test dispatcher, a coroutine that resumes from IO, Default or a timer writes Compose state on that
 * background thread while the test observes snapshots.
 */
@OptIn(ExperimentalTestApi::class)
internal fun runJ3ComposeUiTest(block: ComposeUiTest.() -> Unit) =
  runComposeUiTest(effectContext = StandardTestDispatcher(), block = block)

/**
 * Waits, [maxMs] at most, until no Swing timer is pending. A Compose scene that a test closed can leave a frame of
 * Skia's Swing dispatcher on a timer for a few ms; the platform's test frame fails the test that ends while one is
 * pending, which is then often the next one. Each Compose UI test calls this after it.
 */
internal fun awaitSwingTimers(maxMs: Long = 2000) {
  val queueClass = Class.forName("javax.swing.TimerQueue")
  val shared = queueClass.getMethod("sharedInstance").also { it.isAccessible = true }.invoke(null)
  val queue = com.intellij.util.ReflectionUtil.getField(queueClass, shared, java.util.concurrent.DelayQueue::class.java, "queue")
  val end = System.currentTimeMillis() + maxMs
  fun flushEdt() {
    if (!javax.swing.SwingUtilities.isEventDispatchThread()) runCatching { javax.swing.SwingUtilities.invokeAndWait {} }
  }
  // Flush EDT first so any SwingDispatcher timer queued by a closing Compose scene enters TimerQueue before we inspect it.
  flushEdt()
  while (System.currentTimeMillis() < end) {
    if (queue.peek() == null) {
      flushEdt()
      if (queue.peek() == null) break
    }
    Thread.sleep(10)
  }
}
