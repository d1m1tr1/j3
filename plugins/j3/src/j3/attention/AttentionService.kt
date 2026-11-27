package j3.attention

import com.intellij.ide.impl.ProjectUtil
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationActivationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.AppIcon
import com.intellij.ui.SystemNotifications
import j3.sessions.ThreadSessions
import j3.settings.J3SettingsService
import j3.ui.ThreadsController
import j3.ui.panel.ThreadPanelController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Toolkit
import java.awt.Window

private val LOG = logger<AttentionService>()

/** An event and where it went. [channel] is null for an event that was not shown. */
data class AttentionDelivery(val event: AttentionEvent, val channel: AttentionChannel?)

/**
 * Tells the user about threads that need them: a notification for each event, and the count on the Dock icon.
 * It starts with the j3 window and knows the threads as they are then, so nothing from before is told.
 */
@Service(Service.Level.PROJECT)
internal class AttentionService(private val project: Project, private val scope: CoroutineScope) {
  // Everything the coroutines started in `init` use is declared above it.
  private val sessions = ThreadSessions.getInstance()
  private val tracker = AttentionTracker(sessions.store.list())

  /** Goes up when there is a reason to look that is not a change of a thread: time passing, the app left. */
  private val nudge = MutableStateFlow(0L)
  private val _badge = MutableStateFlow(0)
  private val _delivered = MutableStateFlow<List<AttentionDelivery>>(emptyList())

  /** What the Dock icon was last asked to show; null before the first time. */
  private var shownBadge: Int? = null

  /** The Dock icon is to be set again whatever it was asked to show before. */
  @Volatile
  private var badgeLost = false

  /** The number of threads that need the user. */
  val badge: StateFlow<Int> = _badge

  /** The last events and where each went, oldest first. For looking at from a dev command. */
  val delivered: StateFlow<List<AttentionDelivery>> = _delivered

  init {
    scope.launch(Dispatchers.IO) {
      val visible = project.service<ThreadPanelController>().visible
      combine(sessions.store.revision, visible, nudge) { _, _, _ -> }.collect {
        try {
          look()
        }
        catch (e: CancellationException) {
          throw e
        }
        catch (e: Exception) {
          LOG.warn("j3 attention: could not look", e)
        }
      }
    }
    scope.launch {
      // A limit resets with nothing changing in the store.
      while (true) {
        delay(EVERY_MS)
        nudge.update { it + 1 }
      }
    }
    ApplicationManager.getApplication().messageBus.connect(scope).subscribe(ApplicationActivationListener.TOPIC, object : ApplicationActivationListener {
      // The platform ignores a badge while the app is active and clears it on activation. The count is set again
      // once the app is no longer active. `applicationDeactivated` is too early: the app still counts as active in it.
      // Coming back to j3 and leaving it both count as having seen the thread in front up to now.
      override fun applicationActivated(ideFrame: IdeFrame) = sawVisible()

      override fun applicationDeactivated(ideFrame: IdeFrame) = sawVisible()

      override fun delayedApplicationDeactivated(ideFrame: Window) {
        badgeLost = true
        nudge.update { it + 1 }
      }
    })
  }

  private fun sawVisible() {
    val visible = project.service<ThreadPanelController>().visible.value ?: return
    // The store writes the thread's file.
    scope.launch(Dispatchers.IO) {
      // Only if it is still in front when this runs: a tab left meanwhile may have made the thread unread.
      sessions.store.markRead(visible) { project.service<ThreadPanelController>().visible.value == visible }
      nudge.update { it + 1 }
    }
  }

  private suspend fun look() {
    val store = sessions.store
    val threads = store.list()
    val visible = project.service<ThreadPanelController>().visible.value
    val now = System.currentTimeMillis()
    val events = tracker.changed(threads, { openAsk(it, store.transcript(it.id)) }, now)
    for (event in events) deliver(event, visible)
    showBadge(badgeCount(threads, visible, ApplicationManager.getApplication().isActive, now))
  }

  private suspend fun deliver(event: AttentionEvent, visible: String?) {
    val settings = J3SettingsService.getInstance().loaded()
    val active = ApplicationManager.getApplication().isActive
    val channel = if (shouldNotify(event, visible, active, settings)) attentionChannel(active) else null
    _delivered.update { (it + AttentionDelivery(event, channel)).takeLast(KEPT) }
    // The thread's title stays out of the log.
    LOG.info("j3 attention: ${event.kind} thread=${event.threadId} active=$active channel=$channel")
    when (channel) {
      AttentionChannel.SYSTEM -> withContext(Dispatchers.EDT) {
        SystemNotifications.getInstance().notify("j3.thread", event.title, event.text) { open(event.threadId) }
      }
      // A balloon's text is HTML.
      AttentionChannel.BALLOON -> NotificationGroupManager.getInstance().getNotificationGroup(GROUP)
        .createNotification(StringUtil.escapeXmlEntities(event.title), StringUtil.escapeXmlEntities(event.text), NotificationType.INFORMATION)
        .addAction(NotificationAction.createSimpleExpiring("Open thread") { open(event.threadId) })
        .notify(project)
      null -> return
    }
    if (settings.sound) Toolkit.getDefaultToolkit().beep()
  }

  /** Brings the j3 window forward on the thread. Runs on the UI thread. */
  private fun open(threadId: String) {
    if (project.isDisposed) return
    project.service<ThreadsController>().actions.open(threadId)
    ProjectUtil.focusProjectWindow(project, true)
  }

  private suspend fun showBadge(count: Int) {
    _badge.value = count
    val again = badgeLost
    if (!again && shownBadge == count) return
    badgeLost = false
    shownBadge = count
    withContext(Dispatchers.EDT) { AppIcon.getInstance().setErrorBadge(project, if (count == 0) null else count.toString()) }
    LOG.info("j3 attention: badge=$count")
  }

  private companion object {
    const val GROUP = "j3.threads"
    const val EVERY_MS = 30_000L
    const val KEPT = 20
  }
}
