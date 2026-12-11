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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The Files window, on the left stripe: the files of the folder of the thread in front. */
internal class FilesWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadPanelController>()
    // Where the user is, as the Git log follows it: the tree follows the same place.
    val follow = project.service<GitLogFollow>().also { it.start() }
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    val files = FilesTab(
      project, controller.state, controller.right, { controller.visible.value },
      touchedOf = { threadId, folder ->
        j3.ui.right.threadFiles(j3.threads.visibleItems(j3.sessions.ThreadSessions.getInstance().store.peekTranscript(threadId)), folder)
      },
      place = follow.view.map { it?.place }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, follow.view.value?.place),
      projects = { j3.projects.J3Projects().list() },
      conversationOf = { threadId -> j3.sessions.ThreadSessions.getInstance().store.transcriptInMemory(threadId) },
      works = { folder ->
        val sessions = j3.sessions.ThreadSessions.getInstance()
        j3.changes.worksIn(folder, sessions.store.list(), sessions.followingIn(), project.service<j3.ui.panel.ThreadTerminals>().foldersOnScreen())
      },
    )
    com.intellij.openapi.util.Disposer.register(files) { scope.cancel() }
    // Beside the title, dim: where the user is, as the Git log says it.
    (toolWindow as? com.intellij.openapi.wm.ex.ToolWindowEx)?.setTabActions(DimTitleAction { follow.view.value?.title })
    val content = toolWindow.contentManager.factory.createContent(files, "", false)
    content.setDisposer(files)
    content.isCloseable = false
    toolWindow.contentManager.addContent(content)
    keepHeaderIcons(toolWindow)
    fun action(name: String, description: String, icon: javax.swing.Icon?, run: () -> Unit) = object : DumbAwareAction(name, description, icon) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = files.hasThread()
      }

      override fun actionPerformed(e: AnActionEvent) = run()
    }
    val locate = object : DumbAwareAction("Locate Open File", "Select the file of the editor tab in front", J3Icons.Locate) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT

      /** The file of the editor tab in front, when it is a file on disk. */
      private fun inFront() = FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.takeIf { it.isInLocalFileSystem && !it.isDirectory }

      override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = files.hasThread() && inFront() != null
      }

      override fun actionPerformed(e: AnActionEvent) {
        inFront()?.let { files.locate(it.path) }
      }
    }
    // As the boards draw the header: New file, Locate open file, Expand all, Collapse all; then the platform's own two.
    toolWindow.setTitleActions(listOf(
      action("New File", "Make an empty file in the folder of the selected row", com.intellij.icons.AllIcons.General.Add) { files.askNewFile() },
      locate,
      action("Expand All", "Open every folder of the tree", com.intellij.icons.AllIcons.Actions.Expandall) { files.expandAll() },
      action("Collapse All", "Close every folder of the tree", com.intellij.icons.AllIcons.Actions.Collapseall) { files.collapseAll() },
    ))
    toolWindow.setAdditionalGearActions(com.intellij.openapi.actionSystem.DefaultActionGroup(
      action("Go to File…", "Find a file of the tree by its name", null) { files.goToFile() },
    ))
  }
}
