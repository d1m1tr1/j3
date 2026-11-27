package j3.ui.panel

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import j3.actions.ProjectActions
import j3.changes.ChangesReader
import j3.ui.chat.openChange
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.threads.Scratch
import j3.ui.chat.ThreadVirtualFile
import j3.workspace.J3Workspace
import j3.worktrees.WorktreeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import j3.usage.usageLines
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.bridge.JewelComposePanel
import j3.ui.right.RightPanel
import j3.ui.right.RightPanelController
import j3.ui.right.RightTab

/** The panel for the selected thread, docked on the right of the j3 window. */
internal class ThreadPanelToolWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadPanelController>()
    // Before Compose is attached, as a Compose tab of a tool window does it.
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    val details = JewelComposePanel {
      val state by controller.state.collectAsState()
      ThreadPanel(state, controller.actions)
    }
    val panel = RightPanel(controller.state, controller.right, mapOf(RightTab.DETAILS to details))
    val content = toolWindow.contentManager.factory.createContent(panel, "", false)
    // The panel ends with its content, also when the content goes before the tool window does.
    content.setDisposer(panel)
    content.isCloseable = false
    toolWindow.contentManager.addContent(content)
  }
}

/** Follows the selected thread tab and keeps the panel's facts about it (scripts, what is unsaved) up to date. */
@OptIn(FlowPreview::class)
@Service(Service.Level.PROJECT)
internal class ThreadPanelController(private val project: Project, scope: CoroutineScope) {
  private val sessions get() = ThreadSessions.getInstance()
  private val selected = MutableStateFlow<String?>(null)
  // Declared up here because the listeners started below use it straight away.
  private val _visible = MutableStateFlow<String?>(null)
  private val _title = MutableStateFlow(j3.ui.toolbarTitle(null))
  private val _state = MutableStateFlow<ThreadPanelState?>(null)
  val state: StateFlow<ThreadPanelState?> = _state

  /** The tab of the right panel that each thread shows. Declared before `init`, whose coroutines use it. */
  val right = RightPanelController()

  init {
    selected.value = (FileEditorManager.getInstance(project).selectedFiles.firstOrNull() as? ThreadVirtualFile)?.threadId
    _visible.value = selected.value
    selected.value?.let { sessions.store.markRead(it) }
    project.messageBus.connect(scope).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        // A diff or a file opened from a thread keeps that thread's panel; only another thread replaces it.
        // Leaving a thread's tab and arriving at one both count as having seen it up to now.
        // What is in front right now; null for any other kind of tab and when the last tab closes.
        // Set before the store hears that the old tab was left: whoever asks the store "is it in front" in one step
        // with a write gets the new answer from here on.
        _visible.value = (event.newFile as? ThreadVirtualFile)?.threadId
        // A thread that was marked unread while it was in front becomes unread here.
        (event.oldFile as? ThreadVirtualFile)?.let { sessions.store.markRead(it.threadId, leaving = true) }
        (event.newFile as? ThreadVirtualFile)?.let {
          sessions.store.markRead(it.threadId)
          selected.value = it.threadId
        }
      }
    })
    scope.launch {
      // Reading the scripts and asking git what is unsaved costs a few process starts, so not on every streamed chunk.
      // A change of thread shows at once. Store changes are sampled, not debounced: while an agent streams, the store
      // changes many times a second and a debounce would never fire, leaving the panel showing an old thread.
      combine(selected, sessions.store.revision.sample(REFRESH_EVERY_MS).onStart { emit(0L) }) { id, _ -> id }.collect { id -> _state.value = read(id) }
    }
    scope.launch(Dispatchers.IO) {
      combine(_visible, sessions.store.revision.sample(REFRESH_EVERY_MS).onStart { emit(0L) }) { id, _ -> id }
        .collect { id ->
          _title.value = j3.ui.toolbarTitle(id?.let { sessions.store.get(it) })
          // A thread that was deleted has no tab to remember.
          if (right.selection.value.isNotEmpty()) right.retain(sessions.store.list().mapTo(HashSet()) { it.id })
        }
    }
    scope.launch {
      // Limits count down and then expire with nothing changing in the store, so the usage lines alone are worked
      // out again now and then. Only those: the rest of the panel costs git calls and has not changed.
      while (true) {
        delay(USAGE_EVERY_MS)
        val current = _state.value ?: continue
        if (current.usage.isEmpty()) continue
        val lines = usageLines(sessions.store.get(current.threadId)?.usage, System.currentTimeMillis() / 1000)
        // Applied to whatever the panel shows at that instant, and only if it is still this thread.
        if (lines != current.usage) _state.update { now -> if (now?.threadId == current.threadId) now.copy(usage = lines) else now }
      }
    }
  }

  val actions = ThreadPanelActions(
    openTerminal = { shown()?.let { ThreadTerminals.open(project, it) } },
    runScript = { script -> shown()?.let { ThreadTerminals.open(project, it, script.command, "${script.name} · ${it.title}") } },
    openChange = { change -> shown()?.let { thread -> thread.baseCommit?.let { base -> openChange(project, thread.id, thread.workDir, base, change) } } },
    // Committing is the user's act, done in the platform's own commit window; j3 only brings it up.
    commit = { showToolWindow("Commit") },
    gitLog = { showToolWindow("Version Control") },
    askUsage = {
      shown()?.let { thread ->
        AgentDefinitions.byId(thread.agentId)?.usageCommand?.let { command -> ThreadSessions.getInstance().get(thread.id).submit(command) }
      }
    },
  )

  /**
   * The thread whose tab is in front at this moment, or null. Unlike [selectedThreadId] it does not remember a thread
   * after its tab is closed or another kind of tab is selected: this is "what the user can see", not "what the panel shows".
   */
  val visible: StateFlow<String?> = _visible

  /** What the window's title bar says. Worked out here, off the UI thread: it asks the file system about the thread's folder. */
  val title: StateFlow<j3.ui.ToolbarTitle> = _title

  /** The thread whose tab is selected, for actions elsewhere in the window that act "on the current thread". */
  fun selectedThreadId(): String? = selected.value

  private fun showToolWindow(id: String) {
    val manager = ToolWindowManager.getInstance(project)
    manager.invokeLater { manager.getToolWindow(id)?.show() }
  }

  /** The thread the panel is showing right now. Buttons act on this one, never on a selection the panel has not caught up with. */
  private fun shown() = _state.value?.threadId?.let { sessions.store.get(it) }

  private suspend fun read(threadId: String?): ThreadPanelState? {
    val thread = threadId?.let { sessions.store.get(it) } ?: return null
    return withContext(Dispatchers.IO) {
      if (Scratch.isScratch(thread.projectPath)) return@withContext threadPanelState(thread, null, null, null)
      val actions = ProjectActions.load(thread.projectPath)
      val status = thread.worktreePath?.let { path -> runCatching { WorktreeManager().status(path) }.getOrNull() }
      // A thread that has not had its first message yet has no starting point, and nothing to list.
      val changes = if (thread.baseCommit == null && thread.sessionId == null) null else runCatching { ChangesReader().read(thread.workDir, thread.baseCommit) }.getOrNull()
      threadPanelState(thread, actions, status, changes)
    }
  }

  private companion object {
    const val REFRESH_EVERY_MS = 500L
    const val USAGE_EVERY_MS = 30_000L
  }
}
