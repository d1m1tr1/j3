package j3.attention

import com.intellij.ide.impl.ProjectUtil
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationActivationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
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
 * Tells the user about threads that need them: a notification for each event, and the count on the Dock icon. The
 * app's one, over every open j3 window: one tracker, one notification per event, one badge, and events keep being
 * told while no j3 window is open. It starts with the first j3 window and knows the threads as they are then, so
 * nothing from before is told. "In front" is the thread in front of any open j3 window ([watch]).
 */
@Service(Service.Level.APP)
internal class AttentionService(private val scope: CoroutineScope) {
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

  /** The j3 windows open now, each with when it was last in front. */
  private val windows = java.util.concurrent.ConcurrentHashMap<Project, Long>()

  /** A thread `Open thread` asked for while no window showed it: opened by the first window that does. */
  private val pending = java.util.concurrent.atomic.AtomicReference<String?>(null)

  /** The thread in front of each open j3 window. */
  private fun visible(): Set<String> = windows.keys.filter { !it.isDisposed }.mapNotNull { it.service<ThreadPanelController>().visible.value }.toSet()

  /**
   * Takes [project]'s window into account while it is open: the thread in front of it is seen; a thread asked for
   * while no window showed it is opened there.
   */
  fun watch(project: Project) {
    windows[project] = System.currentTimeMillis()
    val job = scope.launch {
      project.service<ThreadPanelController>().visible.collect { nudge.update { it + 1 } }
    }
    com.intellij.openapi.util.Disposer.register(project) {
      job.cancel()
      windows.remove(project)
    }
    claimPending(project)
  }

  /** Opens the pending thread in [project]'s window when that window shows it; one window takes it, once. */
  private fun claimPending(project: Project) {
    val threadId = pending.get() ?: return
    scope.launch(Dispatchers.IO) {
      if (project.isDisposed || !shows(project, threadId) || !pending.compareAndSet(threadId, null)) return@launch
      ApplicationManager.getApplication().invokeLater({ if (!project.isDisposed) project.service<ThreadsController>().actions.open(threadId) }, project.disposed)
    }
  }

  init {
    scope.launch(Dispatchers.IO) {
      combine(sessions.store.revision, nudge) { _, _ -> }.collect {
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
      override fun applicationActivated(ideFrame: IdeFrame) {
        ideFrame.project?.let { if (windows.containsKey(it)) windows[it] = System.currentTimeMillis() }
        sawVisible()
      }

      override fun applicationDeactivated(ideFrame: IdeFrame) = sawVisible()

      override fun delayedApplicationDeactivated(ideFrame: Window) {
        badgeLost = true
        nudge.update { it + 1 }
      }
    })
  }

  private fun sawVisible() {
    val visible = visible()
    if (visible.isEmpty()) return
    // The store writes the thread's file.
    scope.launch(Dispatchers.IO) {
      // Only if it is still in front of a window when this runs: a tab left meanwhile may have made the thread unread.
      for (id in visible) sessions.store.markRead(id) { id in visible() }
      nudge.update { it + 1 }
    }
  }

  private suspend fun look() {
    val store = sessions.store
    // A thread of a project taken out of j3 is no reason to look: not in the badge, not told.
    val threads = j3.projects.visibleThreads(store.list(), j3.workspaces.WorkspacesService.getInstance().removedFolders())
    val visible = visible()
    val now = System.currentTimeMillis()
    val active = appActive()
    val events = tracker.changed(threads, { openAsks(store.transcript(it.id)) }, now)
    for (event in events) deliver(event, visible, active)
    showBadge(badgeCount(threads, visible, active, now))
  }

  /** Whether j3 is the app in front. The windows say it, so it is asked on the UI thread, under a modal dialog too. */
  private suspend fun appActive(): Boolean = askedOn(Dispatchers.EDT + ModalityState.any().asContextElement()) { ApplicationManager.getApplication().isActive }

  private suspend fun deliver(event: AttentionEvent, visible: Set<String>, active: Boolean) {
    val settings = J3SettingsService.getInstance().loaded()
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
        .notify(windows.keys.firstOrNull { !it.isDisposed })
      null -> return
    }
    if (settings.sound) Toolkit.getDefaultToolkit().beep()
  }

  /** Whether [project]'s window shows a thread of [threadProject] among [workspaces] ([j3.workspaces.shownIn]). Reads nothing. */
  private fun shows(project: Project, threadProject: String?, workspaces: List<j3.workspaces.Workspace>): Boolean {
    val id = j3.workspace.J3Workspace.workspaceIdOf(project) ?: return false
    val workspace = workspaces.firstOrNull { it.id == id } ?: return false
    return j3.workspaces.shownIn(threadProject, workspace, workspaces, j3.workspaces.WorkspacesService.getInstance().removed.value)
  }

  /** The project of the thread [threadId] as the workspaces see it: null for a thread with no project. Off the UI thread. */
  private fun threadProject(threadId: String): String? =
    sessions.store.get(threadId)?.projectPath?.takeIf { !j3.threads.Scratch.isScratch(it) }

  /** [shows], reading the workspaces and the thread. Off the UI thread. */
  private fun shows(project: Project, threadId: String): Boolean =
    shows(project, threadProject(threadId), j3.workspaces.WorkspacesService.getInstance().all())

  /**
   * Opens the thread where [openThreadIn] says: the front j3 window that shows it, else the open one used last that
   * does, else the workspace used last that shows it. The workspaces are read off the UI thread.
   */
  private fun open(threadId: String) {
    val open = windows.keys.filter { !it.isDisposed }
    val front = com.intellij.openapi.wm.IdeFocusManager.getGlobalInstance().lastFocusedFrame?.project
    scope.launch(Dispatchers.IO) {
      val workspaces = j3.workspaces.WorkspacesService.getInstance().all()
      val threadProject = threadProject(threadId)
      val seen = open.map { AttentionWindow(it.locationHash, it == front, windows[it] ?: 0, shows(it, threadProject, workspaces)) }
      val where = openThreadIn(seen, threadProject, workspaces)
      withContext(Dispatchers.EDT) {
        when (where) {
          is OpenThreadIn.Window -> open.firstOrNull { it.locationHash == where.key && !it.isDisposed }?.let { project ->
            project.service<ThreadsController>().actions.open(threadId)
            ProjectUtil.focusProjectWindow(project, true)
          }
          is OpenThreadIn.Workspace -> {
            pending.set(threadId)
            // A window that opened while the workspaces were read takes it too.
            for (project in windows.keys) claimPending(project)
            j3.workspace.J3Workspace.openWorkspace(where.id)
          }
        }
      }
    }
  }

  private suspend fun showBadge(count: Int) {
    _badge.value = count
    val again = badgeLost
    if (!again && shownBadge == count) return
    badgeLost = false
    shownBadge = count
    withContext(Dispatchers.EDT) { AppIcon.getInstance().setErrorBadge(windows.keys.firstOrNull { !it.isDisposed }, if (count == 0) null else count.toString()) }
    LOG.info("j3 attention: badge=$count")
  }

  companion object {
    fun getInstance(): AttentionService = ApplicationManager.getApplication().getService(AttentionService::class.java)

    private const val GROUP = "j3.threads"
    private const val EVERY_MS = 30_000L
    private const val KEPT = 20
  }
}

/** What [ask] says when it runs in [ui], whatever thread the caller is on. */
internal suspend fun <T> askedOn(ui: kotlin.coroutines.CoroutineContext, ask: () -> T): T = withContext(ui) { ask() }
