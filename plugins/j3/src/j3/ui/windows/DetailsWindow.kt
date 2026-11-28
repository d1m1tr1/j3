package j3.ui.windows

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
      ThreadPanel(state, controller.actions)
    }
    // Beside the title, dim: the thread the details are of.
    (toolWindow as? ToolWindowEx)?.setTabActions(DimTitleAction { controller.state.value?.title })
  }
}
