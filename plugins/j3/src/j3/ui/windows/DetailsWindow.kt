package j3.ui.windows

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ex.ToolWindowEx
import j3.ui.panel.ThreadPanel
import j3.ui.panel.ThreadPanelController
import j3.workspace.J3Workspace
import org.jetbrains.jewel.bridge.addComposeTab

/** The Details window, on the right stripe: where the thread in front works, what it used, and its snapshots. */
internal class DetailsWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadPanelController>()
    // The window is already titled "Details": an untitled single tab avoids a second title.
    toolWindow.addComposeTab("") {
      val state by controller.state.collectAsState()
      val threadId = state?.threadId
      // What the agent announced for the session, when the thread has one: the group Commands.
      val commands by remember(threadId) {
        threadId?.let { id -> j3.sessions.ThreadSessions.getInstance().getOrNull(id)?.commands } ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList())
      }.collectAsState()
      // Read off the UI thread, once for a thread, its folder and its commands: not with every word of the agent.
      val setup by produceState(emptyList<j3.setup.SetupGroupView>(), threadId, state?.folder, commands) {
        val now = state
        value = if (now == null) emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          val agent = j3.sessions.ThreadSessions.getInstance().store.get(now.threadId)?.agentId.orEmpty()
          j3.setup.readSetupView(agent, now.folder, commands.map { it.name })
        }
      }
      val actions = remember(controller) { withSetupFiles(project, controller.actions) }
      ThreadPanel(state, actions, setup)
    }
    // Beside the title, dim: the thread the details are of.
    (toolWindow as? ToolWindowEx)?.setTabActions(DimTitleAction { controller.state.value?.title })
  }
}

/** [actions] with the opening of a file of the agent's setup: as a tab that is read, like any file of the j3 window. */
private fun withSetupFiles(project: Project, actions: j3.ui.panel.ThreadPanelActions) = j3.ui.panel.ThreadPanelActions(
  openTerminal = actions.openTerminal, projectCommands = actions.projectCommands, commit = actions.commit, gitLog = actions.gitLog, askUsage = actions.askUsage,
  compareSnapshot = actions.compareSnapshot, restoreSnapshot = actions.restoreSnapshot,
  openSetupFile = { asked, moved ->
    com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
      // Asked at the click, whatever made the row: the real path of the file now, still a prose file in a scanned folder.
      // That real path is opened, never the path of the row: a link is not followed a second time.
      val real = j3.setup.fileToOpen(asked)
      val found = real?.let { com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it) }?.takeIf { !it.isDirectory }
      if (found == null) {
        moved()
        return@executeOnPooledThread
      }
      com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater {
        if (!project.isDisposed) com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFile(found, true)
      }
    }
  },
)
