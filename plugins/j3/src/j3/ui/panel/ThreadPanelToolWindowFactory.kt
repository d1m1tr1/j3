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
import kotlinx.coroutines.flow.conflate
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
    val changes = j3.ui.right.ChangesTab(
      project, controller.state, controller.right, controller.refreshing,
      j3.ui.right.ChangesTabActions(
        commit = controller.actions.commit, gitLog = controller.actions.gitLog, refresh = controller::refresh,
        askPush = controller::askPush, confirmPush = controller::confirmPush, dismissPush = controller::dismissPush,
        browse = { com.intellij.ide.BrowserUtil.browse(it) },
      ),
      comments = { ThreadSessions.getInstance().comments },
      pushes = controller.pushes.states,
    )
    val files = j3.ui.right.FilesTab(project, controller.state, controller.right) { controller.visible.value }
    val terminal = j3.ui.right.TerminalTab(controller.state, project.service<ThreadTerminals>(), { controller.visible.value }, controller::selectedThreadId)
    val panel = RightPanel(controller.state, controller.right, mapOf(RightTab.CHANGES to changes, RightTab.FILES to files, RightTab.TERMINAL to terminal, RightTab.DETAILS to details))
    com.intellij.openapi.util.Disposer.register(panel, terminal)
    com.intellij.openapi.util.Disposer.register(panel, changes)
    com.intellij.openapi.util.Disposer.register(panel, files)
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
internal class ThreadPanelController(private val project: Project, private val scope: CoroutineScope) {
  private val sessions get() = ThreadSessions.getInstance()
  private val selected = MutableStateFlow<String?>(null)
  // Declared up here because the listeners started below use it straight away.
  private val _visible = MutableStateFlow<String?>(null)
  private val _title = MutableStateFlow(j3.ui.toolbarTitle(null))
  private val _state = MutableStateFlow<ThreadPanelState?>(null)
  val state: StateFlow<ThreadPanelState?> = _state

  /** The tab of the right panel that each thread shows. Declared before `init`, whose coroutines use it. */
  val right = RightPanelController()

  /** What git and the disk said about the folder of one thread. */
  private class FolderFacts(
    val threadId: String, val actions: ProjectActions?, val status: j3.worktrees.WorktreeStatus?,
    val changes: j3.changes.ThreadChanges?, val uncommitted: j3.changes.ThreadChanges?, val turns: Int, val reads: Long,
    val branch: j3.git.BranchState? = null,
  )

  /** The pushes of the threads. Declared before `init`, whose coroutines use it. */
  val pushes = j3.git.Pushes({ workDir, branch -> j3.git.pushPlan(workDir, branch) }, { workDir, branch, address -> j3.git.pushBranch(workDir, branch, address) })

  private val facts = MutableStateFlow<FolderFacts?>(null)
  private val refreshes = MutableStateFlow(0L)
  private val _refreshing = MutableStateFlow(false)

  /** True while a read of the folder of the thread in front has been going on for a while: what is shown is the last known state. */
  val refreshing: StateFlow<Boolean> = _refreshing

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
      // Reading the scripts and asking git what changed costs several process starts. While an agent streams, the
      // store changes many times a second: the folder is read again every few seconds at most, one read at a time,
      // and what piles up while a read runs becomes one more read. Sampled, not debounced: a debounce would never
      // fire during a stream. A change of thread, of tab or of scope is read at once.
      var reads = 0L
      combine(selected, sessions.store.revision.sample(FOLDER_EVERY_MS).onStart { emit(0L) }, refreshes) { id, _, _ -> id }.conflate().collect { id ->
        kotlinx.coroutines.coroutineScope {
          val slow = launch {
            delay(SLOW_READ_MS)
            _refreshing.value = true
          }
          try {
            facts.value = readFolder(id, ++reads)
          }
          finally {
            slow.cancel()
            _refreshing.value = false
          }
        }
      }
    }
    scope.launch {
      // The thread's own record is cheap and is followed closely. A change of thread shows at once, with the folder's
      // facts following when they are read: facts of another thread are never shown for this one.
      combine(selected, sessions.store.revision.sample(REFRESH_EVERY_MS).onStart { emit(0L) }, facts) { id, _, read -> id to read }
        .collect { (id, read) -> _state.value = state(id, read?.takeIf { it.threadId == id }) }
    }
    // A tab that comes to the front shows the folder as it is now.
    scope.launch { right.selection.collect { refresh() } }
    scope.launch(Dispatchers.IO) {
      combine(_visible, sessions.store.revision.sample(REFRESH_EVERY_MS).onStart { emit(0L) }) { id, _ -> id }
        .collect { id ->
          _title.value = j3.ui.toolbarTitle(id?.let { sessions.store.get(it) })
          // A thread that was deleted has no tab to remember.
          if (right.selection.value.isNotEmpty() || pushes.states.value.isNotEmpty()) {
            val ids = sessions.store.list().mapTo(HashSet()) { it.id }
            right.retain(ids)
            pushes.retain { it in ids }
          }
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
    openTerminal = { shown()?.let { openTerminal(it.id) } },
    // A script runs in a new terminal of the thread, named after it.
    runScript = { script -> shown()?.let { openTerminal(it.id, script.name, script.command) } },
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

  /** Starts a terminal of the thread [threadId] and brings the Terminal tab up, so the terminal is seen and its shell starts. */
  fun openTerminal(threadId: String, name: String? = null, command: String? = null) {
    right.select(threadId, RightTab.TERMINAL)
    showToolWindow("Thread")
    project.service<ThreadTerminals>().open(threadId, name, command)
  }

  /**
   * The user pressed Push for the thread [threadId]: works out what a push of the thread's branch would do, for
   * the user to see. Nothing is pushed. Only a thread with a branch of its own has a push.
   */
  fun askPush(threadId: String) {
    val thread = sessions.store.get(threadId) ?: return
    val branch = thread.branch ?: return
    scope.launch(Dispatchers.IO) { pushes.ask(thread.id, thread.workDir, branch, thread.baseBranch) }
  }

  /** The user confirmed the push that is shown for [threadId]: runs exactly that push, then reads the folder again. */
  fun confirmPush(threadId: String) {
    scope.launch(Dispatchers.IO) {
      pushes.confirm(threadId)
      refresh()
    }
  }

  fun dismissPush(threadId: String) = pushes.dismiss(threadId)

  /** Asks for the folder of the thread in front to be read again now. */
  fun refresh() = refreshes.update { it + 1 }

  /**
   * Shows the file [path] of the thread [threadId], or of the thread in front, in the Changes tab, and brings the
   * panel up. [path] may come from an agent: it is resolved inside the thread's folder, off the UI thread, and a
   * path that leaves the folder is refused with a line in the tab. For a thread with no project [otherwise] runs.
   */
  fun showChange(threadId: String?, path: String, otherwise: () -> Unit) {
    scope.launch(Dispatchers.IO) {
      val thread = (threadId ?: selected.value)?.let { sessions.store.get(it) } ?: return@launch
      if (Scratch.isScratch(thread.projectPath)) {
        otherwise()
        return@launch
      }
      val inside = j3.ui.right.insideFolder(java.nio.file.Path.of(thread.workDir), path)
      right.showFile(thread.id, inside?.relative, if (inside == null) "$path is not inside the thread's folder, so it is not shown." else null)
      refresh()
      showToolWindow("Thread")
    }
  }

  private suspend fun readFolder(threadId: String?, reads: Long): FolderFacts? {
    val thread = threadId?.let { sessions.store.get(it) } ?: return null
    return withContext(Dispatchers.IO) {
      val turns = j3.threads.visibleItems(sessions.store.peekTranscript(thread.id)).count { it is j3.threads.TranscriptItem.UserMessage && !it.steer }
      if (Scratch.isScratch(thread.projectPath)) return@withContext FolderFacts(thread.id, null, null, null, null, turns, reads)
      val actions = ProjectActions.load(thread.projectPath)
      val status = thread.worktreePath?.let { path -> runCatching { WorktreeManager().status(path) }.getOrNull() }
      // A thread that has not had its first message yet has no starting point, and nothing to list.
      val reader = ChangesReader()
      val changes = if (thread.baseCommit == null && thread.sessionId == null) null else runCatching { reader.read(thread.workDir, thread.baseCommit) }.getOrNull()
      // The second list costs as much as the first: it is read only while the thread's Changes tab asks for it.
      val uncommitted = if (right.choiceOf(thread.id).scope != j3.ui.right.ChangeScope.UNCOMMITTED) null else runCatching { reader.readUncommitted(thread.workDir) }.getOrNull()
      val branch = if (thread.baseCommit == null) null else runCatching { j3.git.readBranchState(thread.workDir, thread.baseBranch, thread.baseCommit) }.getOrNull()
      FolderFacts(thread.id, actions, status, changes, uncommitted, turns, reads, branch)
    }
  }

  private suspend fun state(threadId: String?, read: FolderFacts?): ThreadPanelState? {
    val thread = threadId?.let { sessions.store.get(it) } ?: return null
    // Whether a thread has a project is asked of the file system.
    return withContext(Dispatchers.IO) {
      threadPanelState(thread, read?.actions, read?.status, read?.changes, uncommitted = read?.uncommitted, turns = read?.turns ?: 0, folderReads = read?.reads ?: 0, branchState = read?.branch)
    }
  }

  private companion object {
    const val REFRESH_EVERY_MS = 500L
    const val FOLDER_EVERY_MS = 2_000L
    const val SLOW_READ_MS = 1_000L
    const val USAGE_EVERY_MS = 30_000L
  }
}
