package j3.update

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/*
 * j3 › Check for Updates (issue #18): j3's action in the place of the platform's `CheckForUpdate`, so that the macOS
 * app menu, the Help menu and the welcome window call it. A press opens the window and looks; nothing looks by itself.
 */

/** The id of the platform's action that j3's takes the place of. */
const val CHECK_FOR_UPDATE_ID: String = "CheckForUpdate"

/** The press of Check for Updates: visible and enabled everywhere, the macOS app menu too. */
class J3CheckForUpdates : DumbAwareAction(CHECK_FOR_UPDATES + "…", "Look on GitHub for a new version of j3", null) {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = true
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: com.intellij.openapi.wm.IdeFocusManager.getGlobalInstance().lastFocusedFrame?.project
    showUpdateWindow(project)
  }
}

/** The one window of Check for Updates, while it is open. On the UI thread only. */
private var shown: J3UpdateWindow? = null

/**
 * Opens the window, or brings the open one to the front, and looks (Calls made 10): unless a download, a proof or a
 * proven file is there, which the window then shows. The switch is read now, at the press. On the UI thread.
 */
internal fun showUpdateWindow(project: Project?) {
  val updates = J3UpdatesService.getInstance().updates
  val open = shown?.takeIf { it.isShowing }
  if (open != null) open.window?.toFront()
  else J3UpdateWindow(project, updates).also { window ->
    shown = window
    com.intellij.openapi.util.Disposer.register(window.disposable) { if (shown === window) shown = null }
    window.show()
  }
  updates.check()
  project?.let { showProgressWhileDownloading(it) }
}

private fun running(state: UpdateState) = state is UpdateState.Downloading || state is UpdateState.Proving

/** The projects whose status bar shows the download now: one line each, whatever the presses. */
private val progressShown = java.util.Collections.synchronizedSet(HashSet<Project>())

/**
 * The line at the bottom of [project]'s window while a download or its proofs run (Calls made 10, the plan's "line at
 * the bottom"). Its stop is the window's Cancel. Only for a download that runs now: nothing waits for one to come, and
 * a project that closes ends its line.
 */
internal fun showProgressWhileDownloading(project: Project) {
  val service = J3UpdatesService.getInstance()
  if (project.isDisposed || !running(service.updates.state.value) || !progressShown.add(project)) return
  val job = service.scope.launch {
    try {
      val running = service.updates.state.value.takeIf(::running) ?: return@launch
      val version = (running as? UpdateState.Downloading)?.release?.version ?: (running as UpdateState.Proving).release.version
      try {
        com.intellij.platform.ide.progress.withBackgroundProgress(project, "Downloading j3 $version", cancellable = true) {
          com.intellij.platform.util.progress.reportRawProgress { reporter ->
            service.updates.state.takeWhile { it is UpdateState.Downloading || it is UpdateState.Proving }.collect { state ->
              when (state) {
                is UpdateState.Downloading -> {
                  reporter.fraction(if (state.size > 0) state.done.toDouble() / state.size else 0.0)
                  reporter.text("${megabytes(state.done)} of ${sizeWords(state.size)} · from github.com")
                }
                else -> reporter.text("j3 checks the download…")
              }
            }
          }
        }
      }
      catch (e: kotlinx.coroutines.CancellationException) {
        // The stop of the line at the bottom: as the window's Cancel. Not when the project closed: the download goes on.
        if (!project.isDisposed && e.message != "the project closed") service.updates.cancel()
        throw e
      }
    }
    finally {
      progressShown.remove(project)
    }
  }
  // The project's line ends with the project; the download goes on.
  val end = com.intellij.openapi.Disposable { job.cancel(kotlinx.coroutines.CancellationException("the project closed")) }
  if (!com.intellij.openapi.util.Disposer.tryRegister(project, end)) job.cancel()
  job.invokeOnCompletion { com.intellij.openapi.util.Disposer.dispose(end) }
}
