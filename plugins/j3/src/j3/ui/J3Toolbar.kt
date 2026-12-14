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

/** The Plan window is on its stripe only while the thread in front has a plan: its key does nothing otherwise. */
internal class TogglePlanAction : ToggleSideAction(J3Window.PLAN)
internal class ToggleDetailsAction : ToggleSideAction(J3Window.DETAILS)
internal class ToggleUsagesAction : ToggleSideAction(J3Window.USAGES)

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
    val controller = project.service<ThreadsController>()
    e.presentation.text = barProjectText(controller.workspaceName(), controller.currentProjectName())
    e.presentation.description = "Show the threads of one project"
  }

  /** The app's mark, as a rounded square before the name. */
  private val mark by lazy { com.intellij.ui.AppUIUtil.loadSmallApplicationIcon(com.intellij.ui.scale.ScaleContext.create(), 20) }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    super.updateCustomComponent(component, presentation)
    (component as? com.intellij.openapi.wm.impl.ToolbarComboButton)?.leftIcons = listOf(mark)
  }

  /**
   * The menu of boards `ProjectMenuIcons` and `WorkspaceNew`, 2: the workspace with its submenu, the projects, Add
   * Project…, Remove from Workspace, Project Commands…, About j3; each row with its line icon.
   */
  override fun createPopup(event: AnActionEvent): com.intellij.openapi.ui.popup.JBPopup? {
    val project = event.project ?: return null
    val controller = project.service<ThreadsController>()
    val group = DefaultActionGroup()
    group.add(workspaceGroup(project, controller))
    group.addSeparator()
    group.addAll(projectFilterGroup(controller).getChildren(ActionManager.getInstance()).toList())
    group.addSeparator()
    group.add(addProjectGroup(controller))
    group.add(removeGroup(controller))
    group.add(removeFromJ3Group(controller))
    // For the project that is picked, or the one of the thread in front.
    ActionManager.getInstance().getAction("j3.ProjectCommands")?.let { group.add(it) }
    // The app's mark is part of this button: what a click on the mark showed before is here.
    ActionManager.getInstance().getAction("j3.About")?.let { about ->
      group.addSeparator()
      group.add(about)
    }
    return j3.ui.selectPopup(null, group, event.dataContext, icons = true)
  }

  /** The row of the window's workspace: its submenu lists the workspaces, Open in New Window, All Workspaces…, New Workspace…. */
  private fun workspaceGroup(project: com.intellij.openapi.project.Project, controller: ThreadsController): DefaultActionGroup {
    val workspaces = j3.workspaces.WorkspacesService.getInstance().all()
    val current = controller.workspaceId
    val sub = IconGroup(workspaces.firstOrNull { it.id == current }?.name ?: j3.workspaces.DEFAULT_NAME, MenuIcons.of("stackCurrent"), note = "workspace", bold = true)
    for (workspace in workspaces) sub.add(object : com.intellij.openapi.project.DumbAwareToggleAction(workspace.name), RowIcon {
      override val rowIcon: javax.swing.Icon = MenuIcons.of(if (workspace.id == current) "stackCurrent" else "stack")
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun isSelected(e: AnActionEvent) = workspace.id == current
      // Another workspace takes this window's place.
      override fun setSelected(e: AnActionEvent, state: Boolean) {
        if (workspace.id != current) j3.workspace.J3Workspace.openWorkspace(workspace.id, replacing = project)
      }
    })
    sub.addSeparator()
    val others = workspaces.filter { it.id != current }
    sub.add(IconGroup("Open in New Window", MenuIcons.of("window")).apply {
      for (workspace in others) add(lineAction(workspace.name, "stack") { j3.workspace.J3Workspace.openWorkspace(workspace.id) })
      templatePresentation.isEnabled = others.isNotEmpty()
    })
    sub.add(lineAction("All Workspaces…", "grid") { showWorkspacesWindow() })
    sub.add(lineAction("New Workspace…", "plus") {
      val made = j3.workspaces.ui.NewWorkspaceDialog(project).takeIf { it.showAndGet() }?.made ?: return@lineAction
      j3.workspace.J3Workspace.openWorkspace(made.id)
    })
    return sub
  }

  /** Add Project…: a folder, a clone, or a project of another workspace (`in Home`). */
  private fun addProjectGroup(controller: ThreadsController): DefaultActionGroup {
    val group = IconGroup("Add Project…", MenuIcons.of("plus"))
    group.add(lineAction("Open a Folder…", "folder") { controller.addProjectBy(j3.projects.ADD_PROJECT_WAYS[0]) })
    group.add(lineAction("Clone Repository…", "clone") { controller.addProjectBy(j3.projects.ADD_PROJECT_WAYS[1]) })
    val offered = controller.otherWorkspacesProjects()
    if (offered.isNotEmpty()) group.addSeparator()
    for ((path, workspace) in offered) {
      val name = path.substringAfterLast('/').ifEmpty { path }
      group.add(object : DumbAwareAction(name), RowIcon, RowNote {
        override val rowIcon: javax.swing.Icon = ProjectDotIcon(name)
        override val note: String = "in $workspace"
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun actionPerformed(e: AnActionEvent) = controller.addFolder(path)
      })
    }
    return group
  }

  /** Remove from Workspace: the projects of this workspace; the folders, their threads and `projects.json` stay. */
  private fun removeGroup(controller: ThreadsController): DefaultActionGroup {
    val group = IconGroup("Remove from Workspace", MenuIcons.of("minus"))
    val removable = controller.removableProjects()
    for (path in removable) {
      val name = path.substringAfterLast('/').ifEmpty { path }
      group.add(object : DumbAwareAction(name), RowIcon {
        override val rowIcon: javax.swing.Icon = ProjectDotIcon(name)
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun actionPerformed(e: AnActionEvent) = controller.removeFromWorkspace(path)
      })
    }
    group.templatePresentation.isEnabled = removable.isNotEmpty()
    return group
  }

  /**
   * Remove from j3 (issue #10): each project this window lists, Default's too. The folder, its files and its threads'
   * data stay; a press asks first. Read from what the window keeps: no file is read here.
   */
  private fun removeFromJ3Group(controller: ThreadsController): DefaultActionGroup {
    val group = IconGroup("Remove from j3", MenuIcons.of("removeProject"))
    val projects = controller.projectsOfWindow()
    for (path in projects) {
      val name = path.substringAfterLast('/').ifEmpty { path }
      group.add(object : DumbAwareAction(name), RowIcon {
        override val rowIcon: javax.swing.Icon = ProjectDotIcon(name)
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        // The path this row showed, whatever is in front when the press comes.
        override fun actionPerformed(e: AnActionEvent) = controller.askRemoveFromJ3(path)
      })
    }
    group.templatePresentation.isEnabled = projects.isNotEmpty()
    if (projects.isEmpty()) group.templatePresentation.description = "No project to remove"
    return group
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

/** What the project button of the title bar says: `Default · All projects`, `Work · sintick-platform`. */
internal fun barProjectText(workspace: String?, project: String): String = if (workspace == null) project else "$workspace · $project"

/** A submenu of a menu with icons: its line icon, a note after its words, and bold words for the window's workspace. */
internal class IconGroup(words: String, override val rowIcon: javax.swing.Icon?, override val note: String = "", override val bold: Boolean = false) :
  DefaultActionGroup(words, true), RowIcon, RowNote

/** A row of a menu with icons that runs [run]; its icon is the line icon [icon]. */
internal fun lineAction(words: String, icon: String, run: () -> Unit): DumbAwareAction = object : DumbAwareAction(words), RowIcon {
  override val rowIcon: javax.swing.Icon = MenuIcons.of(icon)
  override fun getActionUpdateThread() = ActionUpdateThread.EDT
  override fun actionPerformed(e: AnActionEvent) = run()
}

/** A project's dot in a menu with icons: 8 px in the project's colour, in the room of a 16 px icon, as on its thread rows. */
internal class ProjectDotIcon(name: String) : javax.swing.Icon {
  private val colour = J3Palette.projects[projectColor(name)].let { com.intellij.ui.JBColor(java.awt.Color(it.light), java.awt.Color(it.dark)) }

  override fun getIconWidth(): Int = com.intellij.util.ui.JBUI.scale(16)
  override fun getIconHeight(): Int = com.intellij.util.ui.JBUI.scale(16)

  override fun paintIcon(c: java.awt.Component?, g: java.awt.Graphics, x: Int, y: Int) {
    val g2 = g.create() as java.awt.Graphics2D
    g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
    val dot = com.intellij.util.ui.JBUI.scale(8)
    g2.color = colour
    g2.fillOval(x + (iconWidth - dot) / 2, y + (iconHeight - dot) / 2, dot, dot)
    g2.dispose()
  }
}

/** Shows the Workspaces window: brought to the front when it is open already, behind a window or made small. */
internal fun showWorkspacesWindow() {
  val open = com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame.getInstance() as? java.awt.Frame
  if (open == null) {
    com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame.showNow()
    return
  }
  if (open.extendedState and java.awt.Frame.ICONIFIED != 0) open.extendedState = open.extendedState and java.awt.Frame.ICONIFIED.inv()
  open.isVisible = true
  open.toFront()
  open.requestFocus()
}
