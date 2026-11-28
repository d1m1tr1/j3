package j3.ui.windows

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAwareAction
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
    toolWindow.setTitleActions(listOf(object : DumbAwareAction("Locate Open File", "Select the file of the editor tab in front", J3Icons.Locate) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT

      /** The file of the editor tab in front, when it is a file on disk. */
      private fun inFront() = FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.takeIf { it.isInLocalFileSystem && !it.isDirectory }

      override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = controller.state.value != null && inFront() != null
      }

      override fun actionPerformed(e: AnActionEvent) {
        inFront()?.let { files.locate(it.path) }
      }
    }))
  }
}
