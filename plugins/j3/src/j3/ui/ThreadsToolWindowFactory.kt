package j3.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import j3.agents.AgentDefinitions
import j3.projects.J3Projects
import j3.projects.RootAttacher
import j3.sessions.ThreadSessions
import com.intellij.openapi.application.EDT
import j3.threads.Scratch
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.worktrees.WorktreeException
import j3.worktrees.WorktreeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import j3.ui.chat.ThreadFiles
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import j3.ui.panel.ThreadPanelController
import kotlinx.coroutines.delay
import org.jetbrains.jewel.bridge.addComposeTab

/** The thread list. Only the j3 workspace window has it; a folder opened on its own (dev runs) does not. */
internal class ThreadsToolWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadsController>()
    toolWindow.setTitleActions(listOf(object : DumbAwareAction("New Thread", "Start a new thread", AllIcons.General.Add) {
      override fun actionPerformed(e: AnActionEvent) = controller.actions.newThread()
    }))
    // The tool window is already titled "Threads"; an untitled single tab avoids showing the word twice.
    toolWindow.addComposeTab("") {
      val state by controller.state.collectAsState()
      val bar by controller.bar.collectAsState()
      ThreadsPanel(state, controller.actions, bar)
    }
  }
}

/** Keeps the thread list in step with the store and carries out what the list asks for. */
@OptIn(FlowPreview::class)
@Service(Service.Level.PROJECT)
internal class ThreadsController(private val project: Project, private val scope: CoroutineScope) {
  private val sessions get() = ThreadSessions.getInstance()
  /** The project picked in the top bar; null shows every project's threads. */
  val projectFilter = MutableStateFlow<String?>(null)

  private fun read(): ThreadsPanelState {
    val all = sessions.store.list()
    val selected = project.service<ThreadPanelController>().visible.value
    val shown = threadsPanelState(inProject(all, projectFilter.value), selectedId = selected)
    if (projectFilter.value == null) return shown
    // What needs the user is about every thread, whichever project is being looked at.
    val everything = threadsPanelState(all, selectedId = selected)
    return shown.copy(summary = everything.summary, needsYouId = everything.needsYouId)
  }

  private val _choices = MutableStateFlow(listOf(ProjectChoice(null, "All projects", 0)))

  /** The switcher's entries. Worked out off the UI thread (it asks the file system about every thread's folder) and kept. */
  fun projectChoices(): List<ProjectChoice> = _choices.value

  private fun readChoices() = projectChoices(sessions.store.list(), J3Projects().list())

  fun currentProjectName(): String {
    val picked = projectFilter.value ?: return "All projects"
    // A project picked a moment ago may not be in the kept list yet; its folder name will do until it is.
    return _choices.value.firstOrNull { it.path == picked }?.name ?: picked.substringAfterLast('/')
  }

  fun showProject(path: String?) {
    projectFilter.value = path?.trimEnd('/')
    refresh()
    scope.launch(Dispatchers.IO) { _choices.value = readChoices() }
  }

  /** A folder picked here becomes the project in front; its first thread is one click on New away. */
  fun addProject() {
    val folder = FileChooser.chooseFile(FileChooserDescriptorFactory.createSingleFolderDescriptor().withTitle("Add Project"), project, null) ?: return
    J3Projects().add(folder.path)
    project.service<RootAttacher>().sync()
    showProject(folder.path.trimEnd('/'))
  }

  /** Everything that can be done with a thread, at the pointer. */
  fun showRowMenu(threadId: String) {
    val thread = sessions.store.get(threadId) ?: return
    val group = DefaultActionGroup()
    fun item(text: String, run: () -> Unit) = group.add(object : DumbAwareAction(text) {
      override fun actionPerformed(e: AnActionEvent) = run()
    })
    item("Rename…") {
      val name = Messages.showInputDialog(project, "Name of the thread:", "Rename Thread", null, thread.title, null)?.trim()
      if (!name.isNullOrEmpty()) sessions.store.update(threadId) { it.copy(title = name) }
    }
    item("Mark Unread") { sessions.store.markUnread(threadId) }
    item("Copy Path") { j3.ui.chat.copyToClipboard(thread.workDir) }
    thread.branch?.let { branch -> item("Copy Branch Name") { j3.ui.chat.copyToClipboard(branch) } }
    group.addSeparator()
    if (thread.state == ThreadState.SETTLED) item("Reopen") { settle(threadId, false) }
    else if (thread.state == ThreadState.IDLE) item("Settle") { settle(threadId, true) }
    item("Delete…") { delete(threadId) }
    val component = com.intellij.openapi.wm.WindowManager.getInstance().getFrame(project)?.rootPane ?: return
    val popup = com.intellij.openapi.ui.popup.JBPopupFactory.getInstance().createActionGroupPopup(
      null, group, com.intellij.ide.DataManager.getInstance().getDataContext(component),
      com.intellij.openapi.ui.popup.JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, false,
    )
    java.awt.MouseInfo.getPointerInfo()?.location?.let { popup.show(com.intellij.ui.awt.RelativePoint(it)) } ?: popup.showCenteredInCurrentWindow(project)
  }
  private val _state = MutableStateFlow(read())

  // The store, the clock and the tab selection all ask for a refresh, on different threads. Reading and publishing is
  // one step, so an older reading is never published over a newer one.
  private val refreshLock = Any()
  private fun refresh() = synchronized(refreshLock) { _state.value = read() }
  val state: StateFlow<ThreadsPanelState> = _state

  init {
    scope.launch {
      sessions.store.revision.collect {
        refresh()
        project.service<ThreadFiles>().refreshTitles()
      }
    }
    scope.launch {
      // Running times count up with nothing changing in the store. Only while one is on show.
      // Ages ("7m") move too, only slower: those are brought up to date twice a minute.
      var seconds = 0
      while (true) {
        delay(1000)
        seconds++
        if (_state.value.ticking || seconds % 30 == 0) refresh()
      }
    }
    scope.launch(Dispatchers.IO) { sessions.store.revision.sample(1000).onStart { emit(0L) }.collect { _choices.value = readChoices() } }
    // Which thread is in front decides what counts as seen.
    scope.launch { project.service<ThreadPanelController>().visible.collect { refresh() } }
  }

  val actions = ThreadsPanelActions(
    newThread = ::newThread,
    open = ::open,
    settle = ::settle,
    delete = ::delete,
    menu = ::showRowMenu,
    undoSettle = { id -> settle(id, false) },
  )

  private val _bar = MutableStateFlow<SettleBar?>(null)

  /** Shown for a few seconds after settling. */
  val bar: StateFlow<SettleBar?> = _bar

  /** Shows [bar] and takes it away again after a while, unless a newer one has replaced it by then. */
  private fun showBar(bar: SettleBar) {
    // The earlier bar's timer is stopped: two bars can be equal, and an old timer would take the new one away early.
    // Each showing has its own number, and a timer only takes away the bar it was started for: two bars can be
    // equal, and an earlier timer that has already woken up must not remove a later one.
    val mine = synchronized(barLock) {
      _bar.value = bar
      ++barShown
    }
    scope.launch {
      delay(BAR_MS)
      synchronized(barLock) { if (barShown == mine) _bar.value = null }
    }
  }

  private val barLock = Any()
  private var barShown = 0L

  private fun newThread() {
    // With a project picked in the top bar, a new thread starts there without asking where.
    val inFront = projectFilter.value
    val kind = if (inFront == SCRATCH_PROJECT) 1 else if (inFront != null) 0 else Messages.showDialog(
      project, "Start the thread in a project folder, or with no project? Without a project the agent works in an empty folder of its own.",
      "New Thread", arrayOf("Choose Folder…", "No Project", "Cancel"), 0, null,
    )
    if (kind != 0 && kind != 1) return
    val folderPath: String?
    val folderName: String
    if (kind == 0 && inFront != null) {
      folderPath = inFront
      folderName = inFront.substringAfterLast('/')
    }
    else if (kind == 0) {
      val folder = FileChooser.chooseFile(FileChooserDescriptorFactory.createSingleFolderDescriptor().withTitle("Project Folder for the New Thread"), project, null)
                   ?: return
      folderPath = folder.path
      folderName = folder.name
    }
    else {
      folderPath = null
      folderName = "a scratch folder"
    }
    val agents = AgentDefinitions.all()
    val names = agents.map { it.name }.toTypedArray()
    val picked = Messages.showDialog(project, "Which agent should work in $folderName?", "New Thread", names + "Cancel", 0, null)
    if (picked !in agents.indices) return
    if (folderPath == null) {
      // Made only now, so cancelling the dialogs leaves no empty folder behind.
      val scratch = Scratch.newFolder(id = java.util.UUID.randomUUID().toString())
      open(sessions.store.create(scratch.toString(), agents[picked].id, null, "New thread").id)
      return
    }
    // A worktree is only on offer when the folder is the top of a git checkout.
    var inWorktree = false
    // Someone can pick one of j3's own scratch folders here; that stays a thread without a project.
    val pickedScratch = Scratch.isScratch(folderPath)
    if (pickedScratch) {
      open(sessions.store.create(folderPath, agents[picked].id, null, "New thread").id)
      return
    }
    if (WorktreeManager().isRepository(folderPath)) {
      val where = Messages.showDialog(
        project,
        "Work directly in $folderName, or in a separate worktree on a new branch? A worktree keeps this thread's changes apart from your checkout and from other threads.",
        "New Thread", arrayOf("Project Folder", "New Worktree", "Cancel"), 0, null,
      )
      if (where != 0 && where != 1) return
      inWorktree = where == 1
    }
    J3Projects().add(folderPath)
    project.service<RootAttacher>().sync()
    val thread = sessions.store.create(folderPath, agents[picked].id, null, "New thread", wantsWorktree = inWorktree)
    open(thread.id)
  }

  /**
   * Settling takes the thread's worktree out of the window and leaves it on disk. If nothing in it would be lost, the
   * user is asked whether to remove the folder as well; a worktree that holds unsaved work is never offered for removal.
   */
  private fun settle(threadId: String, settled: Boolean) {
    val thread = sessions.store.update(threadId) { it.copy(state = if (settled) ThreadState.SETTLED else ThreadState.IDLE) }
    if (!settled) {
      // Brought back, by Undo or by Reopen: the bar has nothing left to offer.
      _bar.update { if (it?.threadId == threadId) null else it }
      return
    }
    showBar(settleBar(threadId, thread.title, worktreeRemoved = false))
    val worktree = thread.worktreePath ?: return
    scope.launch(Dispatchers.IO) {
      val manager = WorktreeManager()
      val status = runCatching { manager.status(worktree) }.getOrNull() ?: return@launch
      if (!status.exists || !status.safeToRemove) return@launch
      val remove = withContext(Dispatchers.EDT) {
        Messages.showYesNoDialog(
          project,
          "The worktree of \"${thread.title}\" has nothing uncommitted and no commits that exist only there. Remove its folder? The branch ${thread.branch} is kept." +
          (if (status.ignoredEntries > 0) "\n\n${status.ignoredEntries} ignored ${if (status.ignoredEntries == 1) "file or folder" else "files or folders"} in it (build output, or local files such as .env) will be deleted with it." else ""),
          "Settle Thread", "Remove Folder", "Keep", null,
        ) == Messages.YES
      }
      if (!remove) return@launch
      // The dialog can stay open for any length of time. If the thread was brought back meanwhile, by Undo or
      // Reopen, the answer was about a settling that no longer holds.
      if (!mayRemoveWorktree(thread, sessions.store.get(threadId))) return@launch
      try {
        manager.remove(thread.projectPath, worktree)
        sessions.close(threadId)
        sessions.store.update(threadId) { it.copy(worktreePath = null, wantsWorktree = false) }
        sessions.store.append(threadId, TranscriptItem.Notice("worktree-removed-${System.nanoTime()}", "The worktree folder was removed. Branch ${thread.branch} is kept. If this thread is continued, it works in ${thread.projectPath}, not on that branch.", false))
        sessions.store.flush(threadId)
        // Only if the thread is still settled: an Undo pressed while the question was open has already brought it back.
        if (sessions.store.get(threadId)?.state == ThreadState.SETTLED) showBar(settleBar(threadId, thread.title, worktreeRemoved = true))
      }
      catch (e: WorktreeException) {
        withContext(Dispatchers.EDT) { Messages.showErrorDialog(project, e.message ?: "The worktree could not be removed.", "Settle Thread") }
      }
    }
  }

  private fun open(threadId: String) {
    if (sessions.store.get(threadId) == null) return
    FileEditorManager.getInstance(project).openFile(project.service<ThreadFiles>().file(threadId), true)
  }

  private fun delete(threadId: String) {
    val thread = sessions.store.get(threadId) ?: return
    val answer = Messages.showYesNoDialog(project, "Delete the thread \"${thread.title}\" and its transcript? " + when {
      Scratch.isScratch(thread.projectPath) -> "Its scratch folder ${thread.projectPath} stays on disk."
      thread.worktreePath != null -> "Its worktree ${thread.worktreePath} and branch ${thread.branch} stay as they are."
      else -> "Files in the project are not touched."
    },
                                          "Delete Thread", "Delete", "Cancel", null)
    if (answer != Messages.YES) return
    project.service<ThreadFiles>().close(threadId)
    sessions.close(threadId)
    sessions.store.delete(threadId)
  }
}

private const val BAR_MS = 8_000L
