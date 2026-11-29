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

/** [actions] with the opening of a file of the agent's setup: as a tab that is read. */
private fun withSetupFiles(project: Project, actions: j3.ui.panel.ThreadPanelActions) = j3.ui.panel.ThreadPanelActions(
  openTerminal = actions.openTerminal, projectCommands = actions.projectCommands, commit = actions.commit, gitLog = actions.gitLog, askUsage = actions.askUsage,
  compareSnapshot = actions.compareSnapshot, restoreSnapshot = actions.restoreSnapshot,
  openSetupFile = { asked, moved -> openSetupText(project, asked, moved) },
)

/** On the tab of a file of a setup: the path of the row that opened it. A second click on the row takes the place of that tab. */
private val SETUP_ROW = com.intellij.openapi.util.Key.create<java.nio.file.Path>("j3.setup.row")

/**
 * Opens the file of the row [asked] as a tab that is read, or calls [moved] on the UI thread when it may not be
 * opened any more. Asked at the click, whatever made the row. The tab shows the text that was read through the
 * check ([j3.setup.textToOpen]), and no file of the disk: nothing can be put in the place of the file between the
 * check and the tab.
 */
internal fun openSetupText(project: Project, asked: j3.setup.SetupFile, moved: () -> Unit) {
  val application = com.intellij.openapi.application.ApplicationManager.getApplication()
  application.executeOnPooledThread {
    val read = j3.setup.textToOpen(asked)
    application.invokeLater {
      if (project.isDisposed) return@invokeLater
      if (read == null) {
        moved()
        return@invokeLater
      }
      val manager = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project)
      // Nothing is kept of a tab after it closes: the tabs that are open are asked.
      for (open in manager.openFiles) if (open.getUserData(SETUP_ROW) == asked.file) manager.closeFile(open)
      val shown = com.intellij.testFramework.LightVirtualFile(read.name, read.text).apply { isWritable = false }
      shown.putUserData(SETUP_ROW, asked.file)
      manager.openFile(shown, true)
    }
  }
}
