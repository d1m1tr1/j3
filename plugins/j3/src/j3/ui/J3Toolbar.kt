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
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import j3.ui.panel.ThreadPanelController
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

/** The j3 mark at the very left of the top bar. Clicking it shows About. */
internal class J3LogoAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.project?.let { J3Workspace.isWorkspace(it) } == true
    e.presentation.icon = icon
    e.presentation.text = "j3"
  }

  override fun actionPerformed(e: AnActionEvent) {
    ActionManager.getInstance().getAction("About")?.actionPerformed(e)
  }

  private val icon by lazy { com.intellij.ui.AppUIUtil.loadSmallApplicationIcon(com.intellij.ui.scale.ScaleContext.create(), 20) }
}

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
    return com.intellij.openapi.ui.popup.JBPopupFactory.getInstance()
      .createActionGroupPopup(null, group, event.dataContext, com.intellij.openapi.ui.popup.JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, false)
  }
}

/** Beside the switcher: the thread in front and its branch. */
internal class J3TitleAction : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun actionPerformed(e: AnActionEvent) {}

  override fun update(e: AnActionEvent) {
    val project = e.project?.takeIf { J3Workspace.isWorkspace(it) }
    e.presentation.isEnabledAndVisible = project != null
    if (project == null) return
    // Only read here: this runs on the UI thread, often.
    e.presentation.text = titleText(project.service<ThreadPanelController>().title.value)
  }

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent =
    JBLabel(presentation.text.orEmpty()).apply { border = JBUI.Borders.empty(0, 6) }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? JBLabel)?.text = presentation.text.orEmpty()
  }
}

/**
 * Takes the platform's own entries out of the top bar's left and middle, leaving j3's. Done once, before the window
 * is built. Search and Settings on the right stay.
 */
internal fun removePlatformToolbarEntries() {
  val actions = ActionManager.getInstance()
  for ((groupId, remove) in listOf(
    "MainToolbarLeft" to listOf("main.toolbar.Project", "MainToolbarVCSGroup", "MainToolbarGeneralActionsGroup"),
    "MainToolbarCenter" to listOf("main.toolbar.Filename"),
  )) {
    val group = actions.getAction(groupId) as? DefaultActionGroup ?: continue
    for (id in remove) actions.getAction(id)?.let { group.remove(it, actions) }
  }
  // j3 has one window and no projects to open, create or close: those entries of the File menu would open a second,
  // ordinary IDE window. Projects are picked with the switcher in the top bar.
  for (groupId in listOf("FileOpenGroup", "NewProjectOrModuleGroup")) (actions.getAction(groupId) as? DefaultActionGroup)?.removeAll()
}
