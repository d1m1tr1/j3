package j3.ui.kit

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
  while (queue.peek() != null && System.currentTimeMillis() < end) Thread.sleep(10)
}
