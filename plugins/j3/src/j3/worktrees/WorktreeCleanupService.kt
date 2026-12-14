package j3.worktrees

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import j3.projects.J3Projects
import j3.sessions.ThreadSessions
import j3.settings.J3SettingsService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LOG = logger<WorktreeCleanupService>()

/**
 * Cleans up worktrees in the app: by itself where the settings say so, and by hand after the user saw the list.
 * Both go through [WorktreeCleaner] and its rule. Every removal is written to the log.
 */
@Service(Service.Level.APP)
class WorktreeCleanupService(private val scope: CoroutineScope) {
  private fun cleaner(stopped: java.util.concurrent.CompletableFuture<Unit> = java.util.concurrent.CompletableFuture()): WorktreeCleaner {
    val sessions = ThreadSessions.getInstance()
    return WorktreeCleaner(
      sessions.store, LeftWorktrees(), { cleanupProjects(J3Projects().list(), j3.projects.RemovedProjects().list()) }, log = { LOG.info("j3 worktree clean-up: $it") }, closeSession = { sessions.close(it) },
      sessionIn = { path -> realFolder(path).let { folder -> sessions.runningIn().any { realFolder(it) == folder } } },
      ending = { path -> realFolder(path).let { folder -> sessions.endingIn { realFolder(it) == folder } } },
      folders = sessions.folders, stopped = stopped,
    )
  }

  /** What a clean-up of every kind would do now. */
  suspend fun plan(): List<CleanupItem> = withContext(Dispatchers.IO) { cleaner().plan(CleanupCause.entries.toSet()) }

  suspend fun clean(causes: Set<CleanupCause>, only: Set<String>? = null): List<CleanupResult> = withContext(Dispatchers.IO) {
    // A clean-up waits for agents to end. When this is cancelled, as when the app closes, it waits no longer.
    val stopped = java.util.concurrent.CompletableFuture<Unit>()
    val watch = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
      try {
        kotlinx.coroutines.awaitCancellation()
      }
      finally {
        stopped.complete(Unit)
      }
    }
    val results = try {
      cleaner(stopped).clean(causes, only)
    }
    finally {
      watch.cancel()
    }
    for (result in results) {
      if (!result.removed && (result.problem ?: result.item.keep) != null) {
        LOG.info("j3 worktree clean-up: kept ${result.item.worktree.path}: ${result.problem ?: result.item.keep}")
      }
      if (result.removed && result.problem != null) LOG.warn("j3 worktree clean-up: ${result.item.worktree.path}: ${result.problem}")
    }
    results
  }

  /**
   * Cleans up what the settings say is cleaned without a question: [cause], or every kind for null. The settings
   * are asked once they were read. [then] gets what was done, off the UI thread.
   */
  fun auto(cause: CleanupCause? = null, then: suspend (List<CleanupResult>) -> Unit = {}): Job = scope.launch(Dispatchers.IO) {
    val causes = cleanupCauses(J3SettingsService.getInstance().loadedValues().worktrees).filter { cause == null || it == cause }.toSet()
    if (causes.isEmpty()) return@launch
    try {
      then(clean(causes))
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      LOG.warn("j3 worktree clean-up failed", e)
    }
  }

  /** Shows the user what would be removed and what stays, and removes what was shown when the user says so. */
  fun byHand(project: Project?) {
    scope.launch(Dispatchers.IO) {
      val items = try {
        plan()
      }
      catch (e: Exception) {
        LOG.warn("j3 worktree clean-up: the worktrees could not be looked at", e)
        return@launch
      }
      val lines = cleanupLines(items)
      val ui = Dispatchers.EDT + ModalityState.any().asContextElement()
      val go = withContext(ui) {
        if (lines.remove.isEmpty()) {
          Messages.showInfoMessage(project, cleanupQuestion(lines), "Clean Up Worktrees")
          false
        }
        else Messages.showYesNoDialog(
          project, cleanupQuestion(lines), "Clean Up Worktrees", if (lines.remove.size == 1) "Remove 1 Worktree" else "Remove ${lines.remove.size} Worktrees", "Cancel", null,
        ) == Messages.YES
      }
      if (!go) return@launch
      // Only the worktrees the user saw in the list, and each is looked at again.
      val shown = items.filter { it.keep == null && !it.gone }.map { it.worktree.path }.toSet()
      val results = clean(CleanupCause.entries.toSet(), only = shown)
      withContext(ui) { Messages.showInfoMessage(project, cleanupSummary(results.filter { it.item.worktree.path in shown }), "Clean Up Worktrees") }
    }
  }

  companion object {
    fun getInstance(): WorktreeCleanupService = service()
  }
}
