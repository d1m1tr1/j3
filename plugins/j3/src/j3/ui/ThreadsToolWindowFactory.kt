package j3.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import j3.agents.AgentDefinitions
import j3.projects.J3Projects
import j3.projects.RootAttacher
import j3.sessions.ThreadSessions
import j3.threads.ThreadState
import j3.ui.chat.ThreadFiles
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.jetbrains.jewel.bridge.addComposeTab

/** The thread list. Only the j3 workspace window has it; a folder opened on its own (dev runs) does not. */
internal class ThreadsToolWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadsController>()
    // The tool window is already titled "Threads"; an untitled single tab avoids showing the word twice.
    toolWindow.addComposeTab("") {
      val state by controller.state.collectAsState()
      ThreadsPanel(state, controller.actions)
    }
  }
}

/** Keeps the thread list in step with the store and carries out what the list asks for. */
@Service(Service.Level.PROJECT)
internal class ThreadsController(private val project: Project, private val scope: CoroutineScope) {
  private val sessions get() = ThreadSessions.getInstance()
  private val _state = MutableStateFlow(threadsPanelState(sessions.store.list()))
  val state: StateFlow<ThreadsPanelState> = _state

  init {
    scope.launch {
      sessions.store.revision.collect {
        _state.value = threadsPanelState(sessions.store.list())
        project.service<ThreadFiles>().refreshTitles()
      }
    }
  }

  val actions = ThreadsPanelActions(
    newThread = ::newThread,
    open = ::open,
    settle = { id, settled -> sessions.store.update(id) { it.copy(state = if (settled) ThreadState.SETTLED else ThreadState.IDLE) } },
    delete = ::delete,
  )

  private fun newThread() {
    val folder = FileChooser.chooseFile(FileChooserDescriptorFactory.createSingleFolderDescriptor().withTitle("Project Folder for the New Thread"), project, null)
                 ?: return
    val agents = AgentDefinitions.all()
    val names = agents.map { it.name }.toTypedArray()
    val picked = Messages.showDialog(project, "Which agent should work in ${folder.name}?", "New Thread", names + "Cancel", 0, null)
    if (picked !in agents.indices) return
    J3Projects().add(folder.path)
    project.service<RootAttacher>().sync()
    val thread = sessions.store.create(folder.path, agents[picked].id, null, "New thread")
    open(thread.id)
  }

  private fun open(threadId: String) {
    if (sessions.store.get(threadId) == null) return
    FileEditorManager.getInstance(project).openFile(project.service<ThreadFiles>().file(threadId), true)
  }

  private fun delete(threadId: String) {
    val thread = sessions.store.get(threadId) ?: return
    val answer = Messages.showYesNoDialog(project, "Delete the thread \"${thread.title}\" and its transcript? Files in the project are not touched.",
                                          "Delete Thread", "Delete", "Cancel", null)
    if (answer != Messages.YES) return
    project.service<ThreadFiles>().close(threadId)
    sessions.close(threadId)
    sessions.store.delete(threadId)
  }
}
