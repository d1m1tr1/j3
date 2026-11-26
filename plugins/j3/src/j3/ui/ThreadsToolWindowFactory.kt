package j3.ui

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import j3.workspace.J3Workspace
import org.jetbrains.jewel.bridge.addComposeTab

/** The thread list. Only the j3 workspace window has it; a folder opened on its own (dev runs) does not. */
internal class ThreadsToolWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    toolWindow.addComposeTab("Threads") { ThreadsPanel(ThreadsPanelState(emptyList())) }
  }
}
