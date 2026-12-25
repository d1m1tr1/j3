package j3

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import java.util.concurrent.atomic.AtomicBoolean

private val LOG = logger<J3Startup>()
private val logged = AtomicBoolean(false)

/** Marks in the log that the j3 plugin is present in this app. Logged once per app start, not once per project. */
internal class J3Startup : ProjectActivity {
  override suspend fun execute(project: Project) {
    // The strips the language plugins put over an editor (no JDK, no interpreter) are not made in a j3 window.
    if (j3.workspace.J3Workspace.isWorkspace(project)) j3.ui.removeLanguageStrips(project)
    // The account pages of the GitHub and GitLab plugins are in no window: j3 signs in through gh.
    j3.ui.removeHostingPages(project)
    // The gear at the end of the top bar stands over the icons of the right side bar.
    j3.ui.TopBarColumn.install(project)
    if (logged.compareAndSet(false, true)) {
      LOG.info("j3 plugin loaded")
      // The login shell's PATH, asked once: agents, sign-in terminals and project commands are looked for on it.
      j3.agents.LoginPath.start()
      // Threads the user asked to go on at reset are watched from the start of the app, not from their tab.
      j3.usage.ContinueAtResetService.getInstance()
      // The settings are read from the start: where worktrees are made is one of them.
      j3.settings.J3SettingsService.getInstance()
      // The adapters of Claude Code and Codex, for the agents that are there. It waits for the settings and runs on the side.
      j3.agents.AdapterService.getInstance().start()
      // The computer does not sleep by itself while agents work. It waits for the settings and runs on the side.
      j3.power.KeepAwakeService.getInstance().start()
      // Worktrees that the settings say are removed without a question. It waits for the settings and runs on the side.
      j3.worktrees.WorktreeCleanupService.getInstance().auto()
      // Threads whose record does not match its folder are not loaded. The user is told once, and the folders stay.
      val notLoaded = com.intellij.openapi.components.service<j3.sessions.ThreadSessions>().store.notLoaded
      j3.threads.notLoadedNotice(notLoaded.size, J3Paths.threads())?.let {
        com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup("j3.threads")
          .createNotification(it, com.intellij.notification.NotificationType.WARNING).notify(project)
      }
      // A settings file that was set aside or blocked: the user is told once.
      j3.settings.J3SettingsService.getInstance().let { service ->
        service.loadedValues()
        service.notice?.let {
          com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup("j3.threads")
            .createNotification(it, com.intellij.notification.NotificationType.WARNING).notify(project)
        }
      }
      // What a snapshot that was cut off by the last end of the app left behind. Off the UI thread: it reads a folder.
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try { j3.checkpoints.Checkpoints.sweepLeftovers() } catch (e: Exception) { LOG.warn("j3: leftovers of snapshots were not removed", e) }
      }
    }
  }
}
