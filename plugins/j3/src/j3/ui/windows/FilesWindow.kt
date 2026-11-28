package j3.ui.windows

import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import j3.ui.panel.ThreadPanelController
import j3.ui.right.FilesTab
import j3.workspace.J3Workspace

/** The Files window, on the left stripe: the files of the folder of the thread in front. */
internal class FilesWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadPanelController>()
    val files = FilesTab(project, controller.state, controller.right) { controller.visible.value }
    val content = toolWindow.contentManager.factory.createContent(files, "", false)
    content.setDisposer(files)
    content.isCloseable = false
    toolWindow.contentManager.addContent(content)
  }
}
