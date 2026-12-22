package j3.ui.windows

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicLong

/** One ask of Running now's Details (#79 Call 14): show the Background group of [threadId] and focus its first item. */
data class RevealRequest(val threadId: String, val id: Long, val at: Long = 0)

/**
 * How long a request waits for the window to show its thread, in milliseconds: a request that the window could not
 * take then (the user went to another thread) is let go, and never reveals the group later.
 */
const val REVEAL_WAIT_MS = 5_000L

/**
 * Keeps the requests of Running now's Details until the Details window takes them (#79 Call 14, Ruling 7). The newest
 * request wins; one is taken once, by the window that shows its thread, and is then gone.
 */
class RevealRequests {
  private val made = AtomicLong()
  private val _pending = MutableStateFlow<RevealRequest?>(null)

  /** The request that waits for the window; null for none. */
  val pending: StateFlow<RevealRequest?> = _pending

  fun ask(threadId: String, at: Long = System.currentTimeMillis()): RevealRequest =
    RevealRequest(threadId, made.incrementAndGet(), at).also { _pending.value = it }

  /** The window that shows [threadId] takes the waiting request for it, once, at [now]; null when there is none for it. */
  fun take(threadId: String?, now: Long): RevealRequest? {
    val asked = _pending.value ?: return null
    if (now - asked.at > REVEAL_WAIT_MS) {
      _pending.compareAndSet(asked, null)
      return null
    }
    if (asked.threadId != threadId) return null
    return asked.takeIf { _pending.compareAndSet(it, null) }
  }
}

/**
 * Running now's Details: shows and activates the Details window (also when it is hidden, or its content was never
 * made), and leaves a request that the window takes when it shows the thread: it unfolds Now and the Background group
 * and focuses the first item ([DetailsWindowFactory]).
 */
@Service(Service.Level.PROJECT)
class DetailsReveal(private val project: Project) {
  val requests = RevealRequests()

  /** Asks to show the Background group of [threadId]. On the UI thread. */
  fun request(threadId: String) {
    requests.ask(threadId)
    if (project.isDisposed) return
    // Details shows the thread in front: in a split the press can come from the tab of another one.
    if (project.service<j3.ui.panel.ThreadPanelController>().visible.value != threadId) {
      com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFile(project.service<j3.ui.chat.ThreadFiles>().file(threadId), true)
    }
    ToolWindowManager.getInstance(project).getToolWindow(DETAILS_WINDOW)?.activate(null, true)
  }

  companion object {
    /** The id of the Details window. */
    const val DETAILS_WINDOW = "Details"

    fun getInstance(project: Project): DetailsReveal = project.service()
  }
}
