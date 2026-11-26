package j3.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.wm.ToolWindowManager
import j3.workspace.J3Workspace
import javax.swing.Icon

/**
 * A button in the window's top bar that shows and hides one side of the layout: the thread list, the panel about the
 * selected thread, or the terminal. It is lit while that part is showing.
 */
internal abstract class ToggleSideAction(private val toolWindowId: String, text: String, icon: Icon) : DumbAwareToggleAction(text, null, icon) {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  private fun toolWindow(e: AnActionEvent) = e.project?.takeIf { J3Workspace.isWorkspace(it) }?.let { ToolWindowManager.getInstance(it).getToolWindow(toolWindowId) }

  override fun update(e: AnActionEvent) {
    super.update(e)
    // Only in the j3 window, and only for a part that exists there.
    e.presentation.isEnabledAndVisible = toolWindow(e) != null
  }

  override fun isSelected(e: AnActionEvent): Boolean = toolWindow(e)?.isVisible == true

  override fun setSelected(e: AnActionEvent, state: Boolean) {
    val window = toolWindow(e) ?: return
    if (state) window.show() else window.hide()
  }
}

internal class ToggleThreadsAction : ToggleSideAction("Threads", "Thread List", AllIcons.Actions.ListFiles)
internal class ToggleThreadPanelAction : ToggleSideAction("Thread", "Thread Panel", AllIcons.Actions.PreviewDetails)
internal class ToggleTerminalAction : ToggleSideAction("Terminal", "Terminal", AllIcons.Debugger.Console)
