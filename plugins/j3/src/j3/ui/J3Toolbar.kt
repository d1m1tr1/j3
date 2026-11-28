package j3.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.wm.ToolWindowManager
import j3.workspace.J3Workspace
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import j3.ui.windows.J3Window
import javax.swing.JComponent

/** Shows and hides one tool window of the j3 window with a key. The window's button is on a stripe. */
internal abstract class ToggleSideAction(private val window: J3Window) : DumbAwareToggleAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  private fun toolWindow(e: AnActionEvent) = e.project?.takeIf { J3Workspace.isWorkspace(it) }?.let { ToolWindowManager.getInstance(it).getToolWindow(window.id) }

  override fun update(e: AnActionEvent) {
    super.update(e)
    // Only in the j3 window, and only for a window that can be shown now: the git log needs a repository.
    e.presentation.isEnabledAndVisible = toolWindow(e)?.isAvailable == true
  }

  override fun isSelected(e: AnActionEvent): Boolean = toolWindow(e)?.isVisible == true

  override fun setSelected(e: AnActionEvent, state: Boolean) {
    val window = toolWindow(e) ?: return
    if (state) window.activate(null) else window.hide()
  }
}

internal class ToggleThreadsAction : ToggleSideAction(J3Window.THREADS)
internal class ToggleFilesAction : ToggleSideAction(J3Window.FILES)
internal class ToggleChangesAction : ToggleSideAction(J3Window.CHANGES)
internal class ToggleTerminalAction : ToggleSideAction(J3Window.TERMINAL)
internal class ToggleGitLogAction : ToggleSideAction(J3Window.GIT_LOG)

/**
 * The project switcher in the top bar. A "project" in j3 is a folder threads work in, not something that is opened:
 * picking one shows only its threads in the list and makes New start there.
 */
internal class J3ProjectAction : com.intellij.openapi.wm.impl.ExpandableComboAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val project = e.project?.takeIf { J3Workspace.isWorkspace(it) }
    e.presentation.isEnabledAndVisible = project != null
    if (project == null) return
    e.presentation.text = project.service<ThreadsController>().currentProjectName()
    e.presentation.description = "Show the threads of one project"
  }

  /** The app's mark, as a rounded square before the name. */
  private val mark by lazy { com.intellij.ui.AppUIUtil.loadSmallApplicationIcon(com.intellij.ui.scale.ScaleContext.create(), 20) }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    super.updateCustomComponent(component, presentation)
    (component as? com.intellij.openapi.wm.impl.ToolbarComboButton)?.leftIcons = listOf(mark)
  }

  override fun createPopup(event: AnActionEvent): com.intellij.openapi.ui.popup.JBPopup? {
    val project = event.project ?: return null
    val controller = project.service<ThreadsController>()
    val group = DefaultActionGroup()
    for (choice in controller.projectChoices()) {
      group.add(object : DumbAwareToggleAction("${choice.name}   ${choice.threads}") {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun isSelected(e: AnActionEvent) = controller.projectFilter.value == choice.path
        override fun setSelected(e: AnActionEvent, state: Boolean) = controller.showProject(choice.path)
      })
    }
    group.addSeparator()
    group.add(object : DumbAwareAction("Add Project…") {
      override fun actionPerformed(e: AnActionEvent) = controller.addProject()
    })
    // The app's mark is part of this button: what a click on the mark showed before is here.
    ActionManager.getInstance().getAction("About")?.let { about ->
      group.addSeparator()
      group.add(object : DumbAwareAction("About j3") {
        override fun actionPerformed(e: AnActionEvent) = about.actionPerformed(e)
      })
    }
    return com.intellij.openapi.ui.popup.JBPopupFactory.getInstance()
      .createActionGroupPopup(null, group, event.dataContext, com.intellij.openapi.ui.popup.JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, false)
  }
}

/**
 * Takes the platform's own entries out of the top bar, leaving j3's. Done once, before the window is built. Of the
 * platform's entries only Settings stays, at the right. The platform's search keeps its key.
 */
internal fun removePlatformToolbarEntries() {
  val actions = ActionManager.getInstance()
  for ((groupId, remove) in listOf(
    "MainToolbarLeft" to listOf("main.toolbar.Project", "MainToolbarVCSGroup", "MainToolbarGeneralActionsGroup"),
    "MainToolbarCenter" to listOf("main.toolbar.Filename"),
    "MainToolbarRight" to listOf("NewUiRunWidget", "ExecutionTargetsToolbarGroup", "SearchEverywhere"),
  )) {
    val group = actions.getAction(groupId) as? DefaultActionGroup ?: continue
    for (id in remove) actions.getAction(id)?.let { group.remove(it, actions) }
  }
  // j3 has one window and no projects to open, create or close: those entries of the File menu would open a second,
  // ordinary IDE window. Projects are picked with the switcher in the top bar.
  for (groupId in listOf("FileOpenGroup", "NewProjectOrModuleGroup")) (actions.getAction(groupId) as? DefaultActionGroup)?.removeAll()
}
