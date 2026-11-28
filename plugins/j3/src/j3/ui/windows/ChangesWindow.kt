package j3.ui.windows

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import j3.sessions.ThreadSessions
import j3.ui.panel.ThreadPanelController
import j3.ui.right.ChangesTab
import j3.ui.right.ChangesTabActions
import j3.workspace.J3Workspace

/** The Changes window, on the right stripe: what the thread in front changed. */
internal class ChangesWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadPanelController>()
    val changes = ChangesTab(
      project, controller.state, controller.right, controller.refreshing,
      ChangesTabActions(
        commit = controller.actions.commit, gitLog = controller.actions.gitLog, refresh = controller::refresh,
        askPush = controller::askPush, confirmPush = controller::confirmPush, dismissPush = controller::dismissPush,
        browse = { com.intellij.ide.BrowserUtil.browse(it) },
      ),
      comments = { ThreadSessions.getInstance().comments },
      pushes = controller.pushes.states,
    )
    val content = toolWindow.contentManager.factory.createContent(changes, "", false)
    // The panel ends with its content, also when the content goes before the tool window does.
    content.setDisposer(changes)
    content.isCloseable = false
    toolWindow.contentManager.addContent(content)
    // Beside the title: which changes are listed. At the right: read the folder again.
    (toolWindow as? ToolWindowEx)?.setTabActions(ScopeAction(changes::scopeMenu, changes::scopeShownNow, changes::pickScope))
    toolWindow.setTitleActions(listOf(object : DumbAwareAction("Refresh", "Read the folder of the thread again", J3Icons.Refresh) {
      override fun actionPerformed(e: AnActionEvent) = changes.refresh()
    }))
  }
}
