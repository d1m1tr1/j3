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
import j3.projects.ADD_PROJECT_WAYS
import j3.projects.CloneNotice
import j3.projects.CloneTarget
import j3.projects.cloneProject
import j3.projects.cloneRoot
import j3.projects.cloneTarget
import j3.projects.J3Projects
import j3.projects.RootAttacher
import j3.sessions.ThreadSessions
import com.intellij.openapi.application.EDT
import j3.threads.J3Thread
import j3.threads.Scratch
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.worktrees.WorktreeManager
import j3.projects.busyWords
import j3.projects.historyAgents
import j3.projects.projectBusy
import j3.projects.removalQuestion
import j3.projects.RemovalQuestion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import j3.ui.chat.ThreadFiles
import j3.ui.chat.ThreadVirtualFile
import j3.ui.chat.checkedDefaults
import j3.ui.chat.newThreadStart
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import j3.ui.panel.ThreadPanelController
import kotlinx.coroutines.delay

/** The thread list. Only the j3 workspace window has it; a folder opened on its own (dev runs) does not. */
internal class ThreadsToolWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadsController>()
    toolWindow.setTitleActions(listOf(
      object : DumbAwareAction("New Thread", "Start a new thread", AllIcons.General.Add) {
        override fun actionPerformed(e: AnActionEvent) = controller.actions.newThread()
      },
    ))
    hideTitleRow(project, toolWindow)
    // The tool window is already titled "Threads"; an untitled single tab avoids showing the word twice.
    toolWindow.addJ3ComposeTab("") {
      val state by controller.state.collectAsState()
      val bar by controller.bar.collectAsState()
      val hits by controller.messageHits.collectAsState()
      val typeQuery by controller.typeQuery.collectAsState()
      val clone by controller.clone.collectAsState()
      val locate by controller.locate.collectAsState()
      val archived by controller.archived.collectAsState()
      val menuFor by controller.rowMenuFor.collectAsState()
      val renaming by controller.renames.now.collectAsState()
      ThreadsPanel(state, controller.actions, bar, hits, typeQuery, clone, locate, archived, menuFor, controller.collapsedSections, renaming?.takeIf { it.place == RenamePlace.ROW })
    }
  }
}

/**
 * Hides the title row of [toolWindow] while it is docked or sliding ([titleRowShown]). The decorator holds the row.
 * It exists once the content manager does, so call this after the title actions are set. The type is followed
 * until the window is disposed. The actions of the row stay in reach. New Thread is in the top bar.
 * The window's own items are in the menu of its stripe button and in the menu of the "Group and sort" button ([ThreadsController.showListMenu]).
 * Shift+Escape hides the window from the keyboard.
 */
private fun hideTitleRow(project: Project, toolWindow: ToolWindow) {
  fun apply() {
    if (toolWindow.contentManagerIfCreated == null) return
    (toolWindow as? com.intellij.openapi.wm.ex.ToolWindowEx)?.decorator?.setHeaderVisible(titleRowShown(toolWindow.type))
  }
  apply()
  project.messageBus.connect(toolWindow.disposable).subscribe(com.intellij.openapi.wm.ex.ToolWindowManagerListener.TOPIC, object : com.intellij.openapi.wm.ex.ToolWindowManagerListener {
    override fun stateChanged(toolWindowManager: com.intellij.openapi.wm.ToolWindowManager) = apply()
  })
}

/** One entry for each project of the switcher: picking it shows only that project's threads. For the top bar and for the list's header. */
internal fun projectFilterGroup(controller: ThreadsController): DefaultActionGroup {
  val group = DefaultActionGroup()
  for (choice in controller.projectChoices()) {
    group.add(object : com.intellij.openapi.project.DumbAwareToggleAction(choice.name), RowNote, RowIcon {
      // In a menu with icons: the grid for all projects, a project's own dot otherwise.
      override val rowIcon: javax.swing.Icon = when (choice.path) {
        null -> MenuIcons.of("grid")
        SCRATCH_PROJECT -> MenuIcons.of("folder")
        else -> ProjectDotIcon(choice.name)
      }
      // How many threads the project has, right after its name, dim.
      override val note: String get() = choice.threads.toString()
      override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
      override fun isSelected(e: AnActionEvent) = controller.projectFilter.value == choice.path
      override fun setSelected(e: AnActionEvent, state: Boolean) = controller.showProject(choice.path)
    })
  }
  return group
}

/** Whether the projects too large to be good ones were told about in this run of j3: in one window only. */
private val BROAD_TOLD = java.util.concurrent.atomic.AtomicBoolean()

/**
 * The builds of the thread list: [build] makes it, [publish] shows it. One build and its showing are one step, so an
 * older build is never shown over a newer one. [later] builds on [on], never on the calling thread.
 */
internal class ListBuilds<T>(private val scope: CoroutineScope, private val on: kotlinx.coroutines.CoroutineDispatcher, private val build: () -> T, private val publish: (T) -> Unit) {
  private val lock = Any()

  /** Builds and shows the list on the calling thread. */
  fun now() = synchronized(lock) { publish(build()) }

  /** Builds and shows the list on [on]. */
  fun later(): kotlinx.coroutines.Job = scope.launch(on) { now() }
}

/** Keeps the thread list in step with the store and carries out what the list asks for. */
@OptIn(FlowPreview::class)
@Service(Service.Level.PROJECT)
internal class ThreadsController(private val project: Project, private val scope: CoroutineScope) {
  private val sessions get() = ThreadSessions.getInstance()
  /** The chooser of the top bar: picks and moves that follow the front go through it, one at a time. */
  private val chooser = j3.repos.ProjectChooser()

  /** The project picked in the top bar; null shows every project's threads. */
  val projectFilter: StateFlow<String?> = chooser.filter

  // Declared before `_state`: reading the list fills it.
  private val _front = MutableStateFlow<FrontThread?>(null)

  /**
   * What each waiting thread waits for, as its row says it. Read from the transcripts off the UI thread when the
   * threads change, and kept: the list is also read on the UI thread. Declared before `_state`: reading the list uses it.
   */
  private val waiting = MutableStateFlow<Map<String, Waiting>>(emptyMap())

  private fun readWaiting(): Map<String, Waiting> {
    val nowMs = System.currentTimeMillis()
    // A transcript that cannot be read gives a row that says so, not a row with nothing asked.
    return sessions.store.list().filter { it.state == ThreadState.WAITING }
      .mapNotNull { thread -> waitingOf(thread, sessions.store.peekTranscriptOrNull(thread.id), nowMs)?.let { thread.id to it } }.toMap()
  }

  /**
   * What each thread that works or waits does at this moment, read from the transcripts with [waiting]: a command
   * that runs, a check, the user's answer. Declared before `_state`: reading the list uses it.
   */
  private val doing = MutableStateFlow<Map<String, ThreadNow>>(emptyMap())

  private fun readDoing(): Map<String, ThreadNow> = sessions.store.list().let { all ->
    // A thread that waits for the review that its agent asked for, with its own turn over.
    val asking = all.mapNotNullTo(HashSet()) { review -> review.reviewOf?.threadId?.takeIf { review.asked?.ended == false } }
    all.filter { it.state == ThreadState.WAITING || it.state == ThreadState.WORKING || it.id in asking }
  }
    .mapNotNull { thread -> sessions.store.peekTranscriptOrNull(thread.id)?.let { items -> threadNow(thread, j3.threads.visibleItems(items)) }?.let { thread.id to it } }.toMap()

  /** [doing] with what each working thread waits for of the things only one thread may hold: asked now, it is in no transcript. */
  private fun doingNow(threads: List<J3Thread>): Map<String, ThreadNow> {
    val holders = j3.actions.ResourceHolders.shared
    if (holders.isEmpty()) return doing.value
    val out = HashMap(doing.value)
    for (thread in threads) if (thread.state == ThreadState.WORKING || thread.state == ThreadState.IDLE) {
      withResource(out[thread.id], holders.view(thread.id)) { id -> sessions.store.get(id)?.title ?: id }?.let { out[thread.id] = it }
    }
    return out
  }

  /** The agents that each thread had before, for the card of its row. */
  private val before = AgentsBefore({ j3.agents.AgentDefinitions.byId(it)?.name }, sessions.store::loadedTranscript) { sessions.store.peekTranscriptOrNull(it).orEmpty() }

  /**
   * Why the clean-up keeps the worktree of a settled thread, by the id of the thread: the row says it under the
   * pointer. Read whole from one plan of the clean-up, off the UI thread: once after the start, and after each
   * settling. Declared before `_state`: reading the list uses it.
   */
  private val keptWhy = MutableStateFlow<Map<String, String>>(emptyMap())

  /** One reading of [keptWhy] at a time: the reading that starts last ends last, and it has looked at the folders last. */
  private val keptReads = kotlinx.coroutines.sync.Mutex()

  /** Reads why the worktrees of the settled threads are kept, and shows it. It runs git: not for the UI thread. */
  private suspend fun readKept() {
    try {
      keptReads.withLock {
        keptWhy.value = j3.worktrees.keptReasons(j3.worktrees.WorktreeCleanupService.getInstance().plan())
      }
      rebuild()
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (_: Exception) {
      // The rows then say what they said before.
    }
  }

  /** Whether the done threads are shown under their projects. Kept between starts. Declared before `_state`: reading the list uses it. */
  val byProject = MutableStateFlow(com.intellij.ide.util.PropertiesComponent.getInstance().getBoolean(GROUP_BY_PROJECT_KEY))

  /** The filter popup's choices of labels and of `Unread only` ([MarksFilter]; its projects are the chooser's). Not kept between starts. Declared before `_state`: reading the list uses it. */
  val marks = MutableStateFlow(MarksFilter())

  /** Switches the label [label] of the filter on or off. The list is read again by the job given back. */
  fun filterLabel(label: String, on: Boolean): kotlinx.coroutines.Job {
    marks.update { it.withLabel(label, on) }
    // Reading the list asks the file system about the threads' folders: not in the click.
    return scope.launch(Dispatchers.IO) { rebuild() }
  }

  /** `Unread only` of the filter. The list is read again by the job given back. */
  fun filterUnread(on: Boolean): kotlinx.coroutines.Job {
    marks.update { it.copy(unreadOnly = on) }
    return scope.launch(Dispatchers.IO) { rebuild() }
  }

  /**
   * The list's filter (board `RowMenu`, 3): the projects, the one that is picked with a tick; the swatches of the
   * labels, several of which may be on; and `Unread only`. A project closes the list; a swatch and `Unread only` do not.
   */
  fun filterPopup(): com.intellij.openapi.ui.popup.JBPopup {
    var popup: com.intellij.openapi.ui.popup.JBPopup? = null
    val rows = ArrayList<javax.swing.JComponent>()
    rows += menuCaption("Filter threads")
    val projects = projectChoices().map { choice ->
      MenuRow(choice.name, if (projectFilter.value == choice.path) TICK else "") {
        popup?.cancel()
        showProject(choice.path)
      }
    }
    // Many projects scroll in a part of their own: the labels and `Unread only` under them stay in reach.
    if (projects.size <= FILTER_PROJECTS_SHOWN) rows += projects
    else {
      val list = javax.swing.JPanel().apply {
        layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
        isOpaque = false
        for (row in projects) add(row.apply { alignmentX = java.awt.Component.LEFT_ALIGNMENT })
      }
      rows += com.intellij.ui.components.JBScrollPane(list).apply {
        border = null
        isOpaque = false
        viewport.isOpaque = false
        horizontalScrollBarPolicy = javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        val high = projects.first().preferredSize.height * FILTER_PROJECTS_SHOWN
        preferredSize = java.awt.Dimension(list.preferredSize.width + j3.ui.kit.KitSwing.space(j3.ui.kit.KitSpace.s4), high)
        maximumSize = java.awt.Dimension(Int.MAX_VALUE, high)
      }
    }
    rows += MenuLine()
    rows += menuCaption("Label")
    lateinit var swatches: SwatchRow
    swatches = SwatchRow(marks.value.labels) { label ->
      filterLabel(label, label !in marks.value.labels).let {}
      swatches.on = marks.value.labels
    }
    rows += swatches
    lateinit var unread: MenuRow
    unread = MenuRow("Unread only", if (marks.value.unreadOnly) TICK else "") {
      filterUnread(!marks.value.unreadOnly).let {}
      unread.endText = if (marks.value.unreadOnly) TICK else ""
    }
    rows += unread
    return menuPopup(menuPanel(rows), swatches).also { popup = it }
  }

  /**
   * Opens the menu of the "Group and sort" button ([listMenu]) under the button at [bounds], in pixels of the Compose
   * root. [host] is the panel that holds the root. Without it the window's component is the anchor.
   * `Filter…` opens [filterPopup] at the same place. On the UI thread.
   */
  fun showListMenu(host: javax.swing.JComponent?, bounds: androidx.compose.ui.geometry.Rect?, filtersOnly: Boolean = false) {
    // The panel of the tab; the tool window's own component when the panel is not given.
    val anchor = host?.takeIf { it.isShowing } ?: com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow("Threads")?.component?.takeIf { it.isShowing } ?: return
    val at = com.intellij.ui.awt.RelativePoint(anchor, pointUnder(bounds.takeIf { anchor === host }, com.intellij.ui.scale.JBUIScale.sysScale(anchor)))
    if (filtersOnly) {
      filterPopup().show(at)
      return
    }
    val group = DefaultActionGroup()
    for (entry in listMenu(byProject.value)) {
      val choose: () -> Unit = when (entry.text) {
        "Filter…" -> { { filterPopup().show(at) } }
        "Locate open thread" -> ::locateOpen
        else -> { { groupByProject(!byProject.value) } }
      }
      val enabled = entry.text != "Locate open thread" || visibleId() != null
      val picture: javax.swing.Icon = when (entry.text) {
        "Filter…" -> j3.ui.windows.J3Icons.Filter
        "Locate open thread" -> j3.ui.windows.J3Icons.Locate
        else -> MenuIcons.of("stack")
      }
      group.add(
        if (entry.checked == null) object : DumbAwareAction(entry.text), RowIcon {
          override val rowIcon: javax.swing.Icon = picture
          override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
          override fun update(e: AnActionEvent) { e.presentation.isEnabled = enabled }
          override fun actionPerformed(e: AnActionEvent) = choose()
        }
        else object : com.intellij.openapi.project.DumbAwareToggleAction(entry.text), RowIcon {
          override val rowIcon: javax.swing.Icon = picture
          override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
          override fun isSelected(e: AnActionEvent) = entry.checked
          override fun setSelected(e: AnActionEvent, state: Boolean) = choose()
        },
      )
    }
    // The title row is hidden ([hideTitleRow]): what its menu held and the stripe button's menu lacks stays here.
    val manager = com.intellij.openapi.actionSystem.ActionManager.getInstance()
    val window = listOfNotNull(manager.getAction("TW.ViewModeGroup"), manager.getAction("ResizeToolWindowGroup"), manager.getAction("MaximizeToolWindow"))
    if (window.isNotEmpty()) {
      group.addSeparator()
      group.addAll(window)
    }
    selectPopup(null, group, com.intellij.ide.DataManager.getInstance().getDataContext(anchor), showDisabled = true, icons = true).show(at)
  }

  /** The thread whose row the list is asked to show; null when it has shown it. */
  val locate = MutableStateFlow<LocateRequest?>(null)
  private val locates = java.util.concurrent.atomic.AtomicLong()

  /**
   * Shows the row of the thread whose tab is in front: with another project picked the filter is taken off, and
   * the list opens the row's section and scrolls to it.
   */
  fun locateOpen() {
    val id = visibleId() ?: return
    if (locateTakesFiltersOff(_state.value, id)) {
      // Whatever hides the row is taken off: the project, the labels and `Unread only`.
      marks.value = MarksFilter()
      showProject(null)
    }
    locate.value = LocateRequest(id, locates.incrementAndGet())
  }

  /** For a dev run: the list scrolls to row [n] (the first is 1). It returns the thread of that row, or null. */
  fun scrollForDev(n: Int): String? {
    val id = _state.value.groups.flatMap { it.rows }.getOrNull(n - 1)?.threadId ?: return null
    locate.value = LocateRequest(id, locates.incrementAndGet())
    return id
  }

  fun groupByProject(on: Boolean) {
    byProject.value = on
    com.intellij.ide.util.PropertiesComponent.getInstance().setValue(GROUP_BY_PROJECT_KEY, on)
    refresh()
  }

  /** The thread whose tab is in front, for the actions with a key. Kept here so that they read nothing else. */
  val front: StateFlow<FrontThread?> = _front

  /** The id of the thread whose tab is in front at this moment. */
  fun visibleId(): String? = project.service<ThreadPanelController>().visible.value

  /** [front], unless the tab changed a moment ago and it is still about the tab before. */
  fun frontNow(): FrontThread? = currentFront(_front.value, visibleId())

  /** What the list's search field says, trimmed. Declared before `init`: the search started there reads it. */
  private val typed = MutableStateFlow("")
  val collapsedSections = androidx.compose.runtime.mutableStateOf(INITIALLY_COLLAPSED)
  private val _messageHits = MutableStateFlow(MessageHits())

  /** What the message index found for the list's search, with the query it was found for. */
  val messageHits: StateFlow<MessageHits> = _messageHits

  /** A query to put into the list's search field; null for none. */
  val typeQuery = MutableStateFlow<String?>(null)

  /** The list's search field changed. Messages are searched on the side; typing never waits for that. */
  fun searchMessages(query: String) {
    typed.value = query.trim()
  }

  /** The rows the list shows, as the list last said; null before it was drawn. */
  private val shown = MutableStateFlow<List<String>?>(null)

  /** The threads the list shows, in its order. Before the list was drawn: as it is drawn first, with Settled closed. */
  fun shownIds(): List<String> = shown.value ?: shownThreadIds(_state.value, collapsed = collapsedSections.value)

  /** Settles the thread if it is idle at this moment, as the thread's menu offers it. */
  fun settleIfIdle(threadId: String) {
    if (sessions.store.get(threadId)?.state == ThreadState.IDLE) settle(threadId, true)
  }

  /** The archived list is open in place of the thread list: true with `All projects`, false with `This project`; null while it is closed. Declared before `_state`: reading the list uses it. */
  private val archivedShown = ArchivedShown()

  /** The archived list while it is open; null while the thread list is shown. */
  val archived: StateFlow<ArchivedList?> = archivedShown.shown

  /** The project the archived list's `This project` is: the one picked in the switcher, else the one of the thread in front. */
  private fun archivedHere(threads: List<J3Thread>, selected: String?): String? =
    projectFilter.value ?: threads.firstOrNull { it.id == selected }?.let { if (Scratch.isScratch(it.projectPath)) SCRATCH_PROJECT else it.projectPath }

  /** Opens the archived list ([all]: of every project), or goes back to the thread list (null). Reading it asks the file system. */
  fun showArchived(all: Boolean?) {
    // Back is at once; a list still being read is not shown after it ([ArchivedShown]).
    archivedShown.ask(all)
  }

  /** Reads the archived list while it is open, off the UI thread: it asks the file system about the threads' folders. */
  private fun followArchived() = scope.launch {
    val front = project.service<ThreadPanelController>().visible
    // The store, the workspace (which threads this window has), the switcher and the thread in front. Only what the
    // list shows is compared, in memory: a thread that streams does not give up each reading of the list.
    // A deletion begins and ends with no revision of the store, and the ages move with the clock: looked at every few seconds too.
    val ticks = kotlinx.coroutines.flow.flow { while (true) { emit(Unit); delay(ARCHIVED_TICK_MS) } }
    val revisions = kotlinx.coroutines.flow.merge(sessions.store.revision, workspaces.changes, projectFilter, front, ticks).onStart { emit(null) }
    val changes = archivedChanges(revisions) {
      archivedFacts(threads(), sessions::isDeleting, projectFilter.value, front.value, System.currentTimeMillis())
    }.flowOn(Dispatchers.Default)
    archivedFeed(archivedShown.asks, changes, Dispatchers.IO) { all ->
      val everyone = threads().filter { !sessions.isDeleting(it.id) }
      archivedList(everyone, archivedHere(everyone, front.value), all, System.currentTimeMillis())
    }.collect { (ask, list) -> archivedShown.publish(ask, list) }
  }

  /**
   * Archives the settled thread [threadId], decided on the thread as it is at the write: its tab, its diffs and its
   * terminals close; no folder, worktree or branch is touched, and nothing of it is deleted. A thread that works
   * again since the click stays, and the list's bar says why.
   */
  fun archive(threadId: String) {
    scope.launch(settling) {
      val asked = sessions.store.get(threadId) ?: return@launch
      val done = j3.threads.archiveInStore(sessions.store, threadId, archive = true, now = System.currentTimeMillis())
      if (done == null) {
        // Gone meanwhile: nothing to say. Archived already: nothing to say either.
        val now = sessions.store.get(threadId) ?: return@launch
        if (now.archivedAt == null) bars.say(SettleBar(threadId, j3.threads.notArchivedNotice(asked.title), canUndo = false))
        return@launch
      }
      // The bar of its settling offers nothing now: Undo would bring back a thread that is not in the list.
      bars.takeAway(threadId)
      withContext(Dispatchers.EDT) {
        // Only while it is still archived: a link or a message may have brought it back meanwhile.
        if (sessions.store.get(threadId)?.archivedAt == null) return@withContext
        project.service<ThreadFiles>().close(threadId)
        project.service<j3.ui.diff.DiffTabs>().close(threadId)
        project.service<j3.ui.panel.ThreadTerminals>().closeThread(threadId)
      }
    }
  }

  /** Brings the archived thread [threadId] back to the list, as Settled. */
  fun restore(threadId: String) {
    scope.launch(settling) { j3.threads.archiveInStore(sessions.store, threadId, archive = false, now = System.currentTimeMillis()) }
  }

  private fun read(): ThreadsPanelState {
    // A thread that is being deleted is gone for the user, although its session is still being closed.
    val everyone = threads().filter { !sessions.isDeleting(it.id) }
    val selected = project.service<ThreadPanelController>().visible.value
    _front.value = frontThread(everyone.firstOrNull { it.id == selected })
    // An archived thread is in no section and counts for nothing of the list: it is only in the link under Settled.
    val archivedCount = j3.threads.archivedCount(inProject(everyone, projectFilter.value)) { it.archivedAt }
    val all = j3.threads.listed(everyone) { it.archivedAt }
    // The builder of the list reads no file: the threads with no project are found here, once per thread.
    val scratchIds = all.filter { Scratch.isScratch(it.projectPath) }.mapTo(HashSet()) { it.id }
    return threadListState(
      all, everyone, projectFilter.value, marks.value, selected, scratchIds, waiting = waiting.value, byProject = byProject.value, kept = keptWhy.value,
      doing = doingNow(all), archived = archivedCount, before = before::of,
    )
  }

  private val _choices = MutableStateFlow(listOf(ProjectChoice(null, "All projects", 0)))

  /** The switcher's entries. Worked out off the UI thread (it asks the file system about every thread's folder) and kept. */
  fun projectChoices(): List<ProjectChoice> = _choices.value

  // An archived thread is not counted: the switcher counts what the list shows.
  private fun readChoices() = projectChoices(j3.threads.listed(threads()) { it.archivedAt }, workspaces.projectsOf(workspaceId))

  private val workspaces get() = j3.workspaces.WorkspacesService.getInstance()

  /** The name of this window's workspace, for the title bar, with one workspace too: see [j3.workspaces.barWorkspaceName]. */
  fun workspaceName(): String? = j3.workspaces.barWorkspaceName(workspaces.changes.value, workspaceId)

  /** The projects of the other workspaces that this one has not, each with the name of a workspace that has it. As read last. */
  fun otherWorkspacesProjects(): List<Pair<String, String>> {
    val all = workspaces.changes.value ?: return emptyList()
    val mine = all.firstOrNull { it.id == workspaceId }?.projects.orEmpty().map { it.trimEnd('/') }.toSet()
    return all.filter { it.id != workspaceId }.flatMap { other -> other.projects.map { it.trimEnd('/') to other.name } }
      .filter { it.first !in mine }.distinctBy { it.first }
  }

  /**
   * The projects Remove from Workspace offers: the workspace's own. Default offers only those another workspace
   * has too: a project in no workspace is Default's anyway ([j3.workspaces.projectsOf]), and its threads must stay in reach.
   */
  /** The projects this window lists, as its switcher keeps them: no scratch folder. For the UI thread. */
  fun projectsOfWindow(): List<String> = _choices.value.mapNotNull { it.path }.filter { it != j3.repos.NO_PROJECT_FILTER && it != SCRATCH_PROJECT }

  /**
   * Asks before the project [path] is taken out of j3 (issue #10): the refusal while something works in it (frame 3),
   * else the question (frame 2), and after `Remove` the removal, with what works asked again inside it. The threads
   * and the setting are read off the UI thread, the terminals and commands of each window on it.
   */
  fun askRemoveFromJ3(path: String) {
    val name = samePlaceName(path)
    scope.launch {
      val asked = withContext(Dispatchers.IO) { removalFacts(path) }
      val atWork = withContext(Dispatchers.EDT) { foldersAtWorkEverywhere() }
      projectBusy(path, sessions.store.list(), atWork.first, atWork.second)?.let { busy -> return@launch withContext(Dispatchers.EDT) { showBusy(name, busy) } }
      val question = removalQuestion(name, path, System.getProperty("user.home"), asked.threads, asked.worktrees, asked.cleanSettled, asked.agents)
      val yes = withContext(Dispatchers.EDT) { !project.isDisposed && j3.projects.RemoveProjectDialog(project, question).showAndGet() }
      if (!yes) return@launch
      removeNow(path, name, showRefusal = true)
    }
  }

  /**
   * The removal after the user's yes: what works is read again, on the UI thread just before and the threads inside
   * the removal's own step; then what follows it. Gives what the removal gave.
   */
  private suspend fun removeNow(path: String, name: String, showRefusal: Boolean): j3.projects.RemovalResult {
    val now = withContext(Dispatchers.EDT) { foldersAtWorkEverywhere() }
    val result = withContext(Dispatchers.IO) { workspaces.remove(path, name) { folder -> projectBusy(folder, sessions.store.list(), now.first, now.second) } }
    when (result) {
      is j3.projects.RemovalResult.Busy -> if (showRefusal) withContext(Dispatchers.EDT) { showBusy(name, result.busy) }
      is j3.projects.RemovalResult.Failed -> bars.say(SettleBar(REMOVAL_BAR, result.words, canUndo = false))
      is j3.projects.RemovalResult.Removed -> afterRemoval(result.places, name, result.places.path)
    }
    return result
  }

  /** For a dev run: the removal of [path] as after the user's yes, with no question. */
  internal suspend fun removeForDev(path: String): j3.projects.RemovalResult = removeNow(path, samePlaceName(path), showRefusal = false)

  /** For a dev run: the bar on show. */
  internal fun barForDev(): SettleBar? = bars.bar.value

  /** For a dev run: a press of the word at the end of the bar on show. */
  internal fun pressBarForDev(): Boolean = bars.bar.value?.act?.let { barAct(it); true } ?: false

  /** For a dev run: Undo of the removal [result], as its line's Undo does. */
  internal fun undoForDev(result: j3.projects.RemovalResult) {
    val removed = result as? j3.projects.RemovalResult.Removed ?: return
    val bar = removalBar(removed.places, samePlaceName(removed.places.path))
    bars.say(bar, REMOVAL_BAR_MS)
    barAct(bar.act!!)
  }

  /** For a dev run: a link to the thread [threadId], as a click on it in a message gives. */
  internal fun openForDev(threadId: String) = open(threadId)

  /** For a dev run: the question and the refusal of [path] as the menu entry would show them, not shown. */
  internal fun removalDialogsForDev(path: String, cleanSettled: Boolean?, agents: List<String>?, commands: Set<String>): Pair<RemovalQuestion, Triple<String, String, String>?> {
    val name = samePlaceName(path)
    val facts = removalFacts(path)
    val question = removalQuestion(name, path, System.getProperty("user.home"), facts.threads, facts.worktrees, cleanSettled ?: facts.cleanSettled, agents ?: facts.agents)
    val atWork = foldersAtWorkEverywhere()
    val busy = projectBusy(path, sessions.store.list(), atWork.first + commands, atWork.second)
    return question to busy?.let { busyWords(name, it) }
  }

  /** What the question says of [path]: its threads (archived too), the worktrees of them, the setting, the agents with a history of their own. Off the UI thread. */
  private fun removalFacts(path: String): RemovalFacts {
    val own = sessions.store.list().filter { it.projectPath.trimEnd('/') == path.trimEnd('/') }
    return RemovalFacts(
      own.size, own.mapNotNull { it.worktreePath?.trimEnd('/') }.distinct().size,
      j3.settings.J3SettingsService.getInstance().values.value.worktrees.cleanSettled, historyAgents(own.map { it.agentId }),
    )
  }

  private data class RemovalFacts(val threads: Int, val worktrees: Int, val cleanSettled: Boolean, val agents: List<String>)

  /** The folders of the agents' background work, and of the commands and terminals of j3, in every open window. On the UI thread. */
  private fun foldersAtWorkEverywhere(): Pair<Set<String>, Set<String>> {
    val terminals = com.intellij.openapi.project.ProjectManager.getInstance().openProjects
      .filter { !it.isDisposed && j3.workspace.J3Workspace.isWorkspace(it) }
      .flatMapTo(HashSet()) { it.service<j3.ui.panel.ThreadTerminals>().foldersOpen() }
    return sessions.followingIn() to terminals
  }

  /** Frame 3: nothing is removed; the button shows the first thread at work, or the terminals. */
  private fun showBusy(name: String, busy: j3.projects.ProjectBusy) {
    if (project.isDisposed) return
    val words = busyWords(name, busy)
    val show = j3.projects.ProjectBusyDialog(project, words, busy.threads.firstOrNull()).showAndGet()
    if (!show) return
    val first = busy.firstThreadId
    if (first != null) open(first)
    else com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow(j3.ui.windows.J3Window.TERMINAL.id)?.show()
  }

  /**
   * After the project [folder] was taken out of j3: in every open window its tabs close, their text saved first, and
   * j3 lets go of its folder; the idle sessions of its threads end (their ids stay in the threads' files). This
   * window's bar says so, with Undo for 10 s.
   */
  private suspend fun afterRemoval(places: j3.projects.RemovedPlaces, name: String, folder: String) {
    val windows = withContext(Dispatchers.EDT) { openWindows() }
    val unsaved = withContext(Dispatchers.EDT) { windows.filter { !it.isDisposed }.sumOf { it.service<ThreadsController>().letGo(folder) } }
    withContext(Dispatchers.IO) {
      for (window in windows) if (!window.isDisposed) window.service<RootAttacher>().sync()
      // No agent stays for a thread nobody can reach. The busy check let none through that works.
      for (listed in sessions.store.list()) {
        if (listed.projectPath.trimEnd('/') != folder.trimEnd('/')) continue
        // Looked at again just before: no turn can begin in a hidden thread (no tab, no message of another agent, no
        // continue at a reset), so one that is idle now stays so.
        val thread = sessions.store.get(listed.id) ?: continue
        if (thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING || thread.liveWork > 0 || thread.turnStartedAt != null) continue
        runCatching { sessions.close(thread.id) }
      }
    }
    val bar = removalBar(places, name)
    bars.say(if (unsaved == 0) bar else bar.copy(text = removedUnsaved(name, unsaved), full = removedUnsaved(name, unsaved)), REMOVAL_BAR_MS)
  }

  /** The open windows of j3's workspaces. On the UI thread. */
  private fun openWindows(): List<com.intellij.openapi.project.Project> =
    com.intellij.openapi.project.ProjectManager.getInstance().openProjects.filter { !it.isDisposed && j3.workspace.J3Workspace.isWorkspace(it) }

  /**
   * Lets go of the project [folder] that was taken out of j3, in this window: the switcher leaves it, the tabs, diffs and
   * terminals of its threads close, and each editor tab of a file in it or in a worktree of its threads closes after its
   * text was saved. Gives how many could not be saved: those stay open. On the UI thread.
   */
  fun letGo(folder: String): Int {
    val place = folder.trimEnd('/')
    if (projectFilter.value?.trimEnd('/') == place) showProject(null, bring = false)
    val own = sessions.store.list().filter { it.projectPath.trimEnd('/') == place }
    for (thread in own) {
      project.service<ThreadFiles>().close(thread.id)
      project.service<j3.ui.diff.DiffTabs>().close(thread.id)
      project.service<j3.ui.panel.ThreadTerminals>().closeThread(thread.id)
    }
    val folders = listOf(place) + own.mapNotNull { it.worktreePath?.trimEnd('/') }
    val editors = FileEditorManager.getInstance(project)
    val documents = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance()
    var unsaved = 0
    for (file in editors.openFiles) {
      if (!file.isInLocalFileSystem || folders.none { file.path == it || file.path.startsWith("$it/") }) continue
      val document = documents.getCachedDocument(file)
      if (document != null && documents.isDocumentUnsaved(document)) {
        runCatching { documents.saveDocument(document) }
        if (documents.isDocumentUnsaved(document)) {
          unsaved++
          continue
        }
      }
      editors.closeFile(file)
    }
    _choices.value = _choices.value.filter { it.path?.trimEnd('/') != place }
    return unsaved
  }

  /** Undo of the line after a removal: the project back where it was, its roots and the switcher read again. Nothing reopens. */
  private fun undoRemoval(act: BarAct.UndoRemoval) {
    if (!bars.take(act)) return
    scope.launch(Dispatchers.IO) {
      val problem = workspaces.undo(act.places, act.name)
      for (window in withContext(Dispatchers.EDT) { openWindows() }) if (!window.isDisposed) window.service<RootAttacher>().sync()
      choicesChanged()
      if (problem != null) bars.say(SettleBar(REMOVAL_BAR, problem, canUndo = false))
    }
  }

  fun removableProjects(): List<String> {
    val all = workspaces.changes.value ?: return emptyList()
    val mine = all.firstOrNull { it.id == workspaceId }?.projects.orEmpty()
    if (workspaceId != j3.workspaces.DEFAULT_ID) return mine
    val elsewhere = all.filter { it.id != workspaceId }.flatMap { it.projects }.map { it.trimEnd('/') }.toSet()
    return mine.filter { it.trimEnd('/') in elsewhere }
  }

  /** Takes [path] out of this window's workspace; the folder, its threads and `projects.json` stay. */
  fun removeFromWorkspace(path: String) {
    if (projectFilter.value?.trimEnd('/') == path.trimEnd('/')) showProject(null, bring = false)
    scope.launch(Dispatchers.IO) {
      workspaces.removeProject(workspaceId, path)
      project.service<RootAttacher>().sync()
    }
  }

  /** The workspace whose window this is. */
  val workspaceId: String get() = j3.workspace.J3Workspace.workspaceIdOf(project) ?: j3.workspaces.DEFAULT_ID

  /** The threads this window shows ([j3.workspaces.threadsIn]): of its workspace's projects, and those with no project. */
  private fun threads(): List<j3.threads.J3Thread> = workspaces.threadsOf(workspaceId, sessions.store.list())

  /** Makes [folder] a project of j3 and of this window's workspace. Off the UI thread. True when it was new to j3. */
  private fun addToWorkspace(folder: String): Boolean {
    // A folder taken out of j3 before leaves the list of removed ones first: its threads are back (issue #10).
    return workspaces.addAsProject(workspaceId, folder)
  }

  fun currentProjectName(): String {
    val picked = projectFilter.value ?: return "All projects"
    // A project picked a moment ago may not be in the kept list yet; its folder name will do until it is.
    return _choices.value.firstOrNull { it.path == picked }?.name ?: picked.substringAfterLast('/')
  }

  /**
   * Sets the chooser to the project [path]; null for all projects. With [bring], as for a choice of the user, the
   * most recently used open thread of that project comes to the front ([j3.repos.afterFilterChange]): the windows
   * are then about that thread. A project with no open thread leaves the front tab where it is.
   */
  fun showProject(path: String?, bring: Boolean = true) {
    val chosen = path?.trimEnd('/')?.ifEmpty { "/" }
    // The thread in sight at the choice: news of it that comes late does not take the choice back ([j3.repos.chooserFollows]).
    val front = visibleId()
    // The pick as it left the chooser, and the tab in front at it: a later pick or another tab makes this bring nothing.
    val tabs = project.service<ThreadPanelController>().tabChanges()
    val seen = chooser.pick(chosen, front = front)
    refresh()
    scope.launch(Dispatchers.IO) { _choices.value = readChoices() }
    if (bring && chosen != null) scope.launch(Dispatchers.IO) {
      // A project that has had no thread opens its new-thread tab; any other brings its thread forward.
      if (chosen != j3.repos.NO_PROJECT_FILTER && firstSteps.hasNoThreadYet(chosen, threads())) {
        // Asked again on the UI thread just before the tab opens: a newer pick wins.
        // Still the newest pick, and no tab came to the front since: asked again in the step that opens the tab.
        val panel = project.service<ThreadPanelController>()
        val still = { chooser.seen().revision == seen.revision && panel.tabChanges() == tabs }
        if (still()) firstTab.show(chosen, still)
      }
      else bringForward(chosen, seen, front, tabs)
    }
  }

  /** Whether the thread with this folder as its project has no project, as the file system said once. */
  private val scratchOf = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

  /** [thread] as the rule of the place needs it. Asks the file system once for each project folder: not on the UI thread. */
  private fun refOf(thread: j3.threads.J3Thread) =
    j3.repos.ThreadRef(thread.id, j3.repos.projectKeyOf(thread.projectPath, scratchOf.computeIfAbsent(thread.projectPath) { Scratch.isScratch(it) }))

  /**
   * Brings the thread of [chosen] that [j3.repos.afterFilterChange] names to the front, while the pick [seen] is still
   * the newest and no tab came to the front since ([tabsBefore], [j3.repos.ProjectChooser.bring]). [frontBefore] is
   * the thread that was in front at the pick, for [j3.repos.afterFilterChange].
   */
  private suspend fun bringForward(chosen: String, seen: j3.repos.ProjectChooser.Seen, frontBefore: String?, tabsBefore: Long) {
    val open = withContext(Dispatchers.EDT) {
      if (project.isDisposed) emptyList()
      else com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFiles.mapNotNull { (it as? ThreadVirtualFile)?.threadId }
    }
    // The most recently used first: by when each was last looked at.
    val refs = open.mapNotNull { sessions.store.get(it) }.filter { !sessions.isDeleting(it.id) }.sortedByDescending { it.readAt }.map(::refOf)
    val next = j3.repos.afterFilterChange(chosen, refs, frontBefore) ?: return
    withContext(Dispatchers.EDT) {
      if (project.isDisposed) return@withContext
      // A newer pick, another tab in front, or the thread gone: that choice is not this one's to carry out.
      chooser.bring(seen, tabsBefore, { project.service<ThreadPanelController>().tabChanges() }) {
        // Still of the chosen project: it may have been moved to another one while this was decided. Its folder was
        // asked about off the UI thread above; one that was not is not brought.
        val thread = sessions.store.get(next)
        if (thread != null && !sessions.isDeleting(next) && j3.repos.stillOfChoice(thread.projectPath, scratchOf[thread.projectPath], chosen)) {
          com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFile(project.service<ThreadFiles>().file(next), true)
        }
      }
    }
  }

  /**
   * Keeps the chooser where the user is: when the tab of a thread comes to the front, and when the thread in front
   * gets another project, the chooser moves to that project ([j3.repos.filterAfterFront]). On `All projects` it
   * stays. A choice of the user is never taken back here: only a change of the front moves the chooser.
   */
  private suspend fun followFront() {
    val visible = project.service<ThreadPanelController>().visible
    var last: j3.repos.ThreadRef? = null
    combine(visible, sessions.store.revision.sample(FRONT_EVERY_MS).onStart { emit(0L) }) { id, _ -> id }.collect { id ->
      val ref = id?.let { sessions.store.get(it) }?.let(::refOf)
      val before = last
      last = ref
      // Only while that thread is still in front, and the chooser is as this look saw it ([j3.repos.ProjectChooser.look]).
      if (chooser.look(ref, before) { visible.value }) {
        rebuild()
        _choices.value = readChoices()
      }
    }
  }

  private val cloner = j3.projects.ProjectCloner(scope)

  /** The clone a new-thread tab is about: drawn in that tab while it runs. */
  val cloneTabs = j3.projects.CloneTabs()

  /** When each project was added and which have had their first thread. */
  val firstSteps = j3.projects.FirstSteps()

  /** The command a clone of the dev command ran with, for Try again. */
  @Volatile private var cloneCommandUsed: List<String>? = null

  /** The new-thread tab of a project: brought forward when one is open, made otherwise; one at a time. */
  private val firstTab = j3.projects.FirstTab(
    openTabs = {
      withContext(Dispatchers.EDT) {
        if (project.isDisposed) emptyList()
        else FileEditorManager.getInstance(project).let { manager -> (manager.selectedFiles.toList() + manager.openFiles).distinct() }.mapNotNull { (it as? ThreadVirtualFile)?.threadId }
      }
    },
    threadOf = { sessions.store.get(it) },
    isEmpty = { id -> sessions.store.get(id)?.let { !j3.projects.threadStarted(it) } == true && sessions.store.peekTranscript(id).none { it is j3.threads.TranscriptItem.UserMessage } },
    create = { folder -> createThreadIn(folder).id },
    open = { id, wanted ->
      val opened = withContext(Dispatchers.EDT) {
        if (project.isDisposed || !wanted()) false else { open(id); true }
      }
      // The caret in the prompt, also when the box is drawn only after this.
      if (opened) j3.ui.chat.ComposerRequests.insertWhenShown(id, "")
      opened
    },
  )

  /**
   * A project added or cloned: its tab opens and the chooser moves in one step, only while both are as they were
   * when the user asked ([j3.projects.FirstOpener]).
   */
  private val firstOpener = j3.projects.FirstOpener(
    chooser, { project.service<ThreadPanelController>().tabChanges() }, firstTab, front = { visibleId() },
    picked = { choicesChanged() },
  )

  /** The thread list and the chooser's entries are read again; the entries off the UI thread. */
  private fun choicesChanged() {
    // Both read the store, the list under its lock: not in the step on the UI thread that asks for this.
    scope.launch(Dispatchers.IO) {
      rebuild()
      _choices.value = readChoices()
    }
  }

  /** An empty thread in [folder] with what a new thread starts with; in this checkout. Not on the UI thread. */
  private suspend fun createThreadIn(folder: String): j3.threads.J3Thread {
    val defaults = newThreadStart(threads(), folder)
    return sessions.store.create(folder, defaults.agentId, defaults.modelId, "New thread", effortId = defaults.effortId, permissionMode = defaults.permissionMode, modeBeforePlan = defaults.modeBeforePlan, agentStandIn = !defaults.agentChosen)
  }

  /** Opens the new-thread tab of the project [folder], or brings it forward. Off the UI thread. */
  fun showFirstTab(folder: String) {
    scope.launch(Dispatchers.IO) { firstTab.show(folder) }
  }

  /** `Start after clone`, pressed or released in the tab of the clone into [folder]. */
  fun setStartAfterClone(folder: String, on: Boolean, by: String? = null) = cloneTabs.setStartAfter(folder, on, by)

  /** Try again, in the tab of a clone into [folder] that failed or was cancelled. */
  fun retryClone(folder: String) {
    val url = cloneTabs.of(folder)?.url ?: return
    startClone(CloneTarget.Ok(url, java.nio.file.Path.of(folder)), cloneCommandUsed)
  }

  /** The clone that is running, or the one that failed last; shown at the foot of the list. */
  val clone: StateFlow<CloneNotice?> = cloner.notice

  /** The three ways to a project: a folder that is there, a repository to clone, or none. Shown at the pointer. */
  fun addProject() {
    val group = DefaultActionGroup()
    val ways = listOf<() -> Unit>({ chooseFolder() }, ::askForClone, { actions.startWithoutProject() })
    for ((name, way) in ADD_PROJECT_WAYS.zip(ways)) group.add(object : DumbAwareAction(name) {
      override fun actionPerformed(e: AnActionEvent) = way()
    })
    val component = com.intellij.openapi.wm.WindowManager.getInstance().getFrame(project)?.rootPane ?: return
    val popup = j3.ui.selectPopup("Add Project", group, com.intellij.ide.DataManager.getInstance().getDataContext(component))
    java.awt.MouseInfo.getPointerInfo()?.location?.let { popup.show(com.intellij.ui.awt.RelativePoint(it)) } ?: popup.showCenteredInCurrentWindow(project)
  }

  /** Adds a project in the [way] of [ADD_PROJECT_WAYS] that the form of a new thread offers: a folder, or a clone. On the UI thread. */
  fun addProjectBy(way: String) {
    when (ADD_PROJECT_WAYS.indexOf(way)) {
      0 -> chooseFolder()
      1 -> askForClone()
    }
  }

  /** Asks for a repository's address, says which folder it becomes, and clones it when the user agrees. */
  private fun askForClone() {
    if (cloner.notice.value?.let { it.problem == null } == true) {
      Messages.showInfoMessage(project, "A repository is being cloned. Wait for it, or cancel it at the foot of the thread list.", "Clone a Project")
      return
    }
    val url = Messages.showInputDialog(
      project, "Address of the repository: https://…, ssh://…, git@host:path or file://…\nIt is cloned into a new folder in ${cloneRoot()}.", "Clone a Project", null,
    ) ?: return
    // Which folder it becomes asks the file system.
    scope.launch(Dispatchers.IO) {
      when (val target = cloneTarget(url)) {
        is CloneTarget.Refused -> withContext(Dispatchers.EDT) { Messages.showErrorDialog(project, target.reason, "Clone a Project") }
        is CloneTarget.Ok -> {
          // The chooser and the tab in front as they are when the user says Clone, in that same step.
          val agreed = withContext(Dispatchers.EDT) {
            if (Messages.showOkCancelDialog(
              project, "Clone ${target.url}\ninto ${target.folder}?\n\nNothing from the repository is run: no hooks, no setup scripts, no submodules.",
              "Clone a Project", "Clone", "Cancel", null,
            ) == Messages.OK) firstOpener.asked() else null
          }
          if (agreed != null) startClone(target, askedAt = agreed)
        }
      }
    }
  }

  /**
   * Clones [target] on the side, with a line at the foot of the list while it runs. When it is done the folder is a
   * project and the one in front. One clone at a time: false when one is running. [command] is for the dev command.
   */
  fun startClone(target: CloneTarget.Ok, command: List<String>? = null, askedAt: j3.projects.FirstOpener.Asked? = null): Boolean {
    // One clone at a time: the tab of the one that runs is not taken over.
    if (cloner.notice.value?.let { it.problem == null } == true) return false
    val folder = target.folder.toString()
    // The chooser and the tab in front as they are at the ask: a pick or a tab change made meanwhile wins over this tab.
    // [askedAt] is that moment when the caller had to leave the UI thread after it: the user's Clone, not this call.
    val asked = askedAt ?: firstOpener.asked()
    cloneCommandUsed = command
    // Said before the clone can say anything; taken back when it does not start.
    cloneTabs.begin(folder, target.url)
    val started = cloner.start(
      target, clone = { cloneProject(target, command = command, progress = { cloneTabs.progress(folder, it) }) },
      onFailed = { cloneTabs.failed(folder, it) },
    ) { done ->
      addToWorkspace(done.toString())
      project.service<RootAttacher>().sync()
      cloneTabs.done(folder)
      // The chooser went to the folder when the tab opened, if the user was still there; it is not moved again now.
      // The list and the chooser's entries know the project from here on.
      choicesChanged()
    }
    if (!started) {
      cloneTabs.failed(folder, "Another repository is being cloned.")
      return false
    }
    // The tab opens at once: the prompt can be written while the clone runs.
    scope.launch(Dispatchers.IO) {
      firstSteps.added(folder)
      firstOpener.show(folder, asked)
    }
    return true
  }

  /** Stops the clone that is running, or takes away the line about one that failed. */
  fun cancelClone() = cloner.cancel()

  /**
   * A folder picked here becomes the project in front; its first thread is one click on New away. The chooser opens
   * in [start] when it is given. A folder too large to be a good project ([j3.projects.broadFolder]) is asked about
   * first (board `HomeProject`): Choose a Folder Inside opens the chooser in it, Add Anyway adds it, Cancel adds nothing.
   */
  private fun chooseFolder(start: com.intellij.openapi.vfs.VirtualFile? = null) {
    val folder = FileChooser.chooseFile(FileChooserDescriptorFactory.createSingleFolderDescriptor().withTitle("Add Project"), project, start) ?: return
    takeFolder(folder)
  }

  /** [chooseFolder] for a [folder] that was picked or dropped. */
  private fun takeFolder(folder: com.intellij.openapi.vfs.VirtualFile) {
    // By the path alone: nothing is read here.
    val broad = j3.projects.broadFolder(folder.path)
    if (broad != null) {
      val dialog = j3.projects.BroadFolderDialog(project, folder.path, broad, existing = false)
      dialog.show()
      when (dialog.answer) {
        j3.projects.BroadAnswer.CHOOSE_INSIDE -> return chooseFolder(folder)
        j3.projects.BroadAnswer.KEEP -> return
        // The user insisted: the project is not asked about again at the next start. A small file: off the UI thread.
        j3.projects.BroadAnswer.ADD_ANYWAY -> scope.launch(Dispatchers.IO) { j3.projects.BroadToldStore().markTold(folder.path) }
      }
    }
    addFolder(folder.path)
  }

  /**
   * Once per run of j3: each project too large to be a good project ([j3.projects.broadFolder]) that was not told yet
   * is told once (board `HomeProject`, 3). Choose a Folder Inside opens the chooser in it. The list and the file of
   * what was told are read off the UI thread; a file that cannot be read tells nothing.
   */
  private suspend fun tellBroadProjectsOnce() {
    if (!BROAD_TOLD.compareAndSet(false, true)) return
    val store = j3.projects.BroadToldStore()
    val untold = try { store.untold(J3Projects().list()) } catch (_: Exception) { null } ?: return
    for (path in untold) {
      val broad = j3.projects.broadFolder(path) ?: continue
      try { store.markTold(path) } catch (_: Exception) { return }
      val inside = withContext(Dispatchers.EDT) {
        val dialog = j3.projects.BroadFolderDialog(project, path, broad, existing = true)
        dialog.show()
        dialog.answer == j3.projects.BroadAnswer.CHOOSE_INSIDE
      }
      if (!inside) continue
      // The folder is found off the UI thread; the chooser opens in it.
      val start = com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByPath(path)
      withContext(Dispatchers.EDT) { chooseFolder(start) }
    }
  }

  /**
   * Files of another app were dropped on the list, beside its rows. Folders become projects, each as one that is
   * picked in the chooser. With a file among them nothing is added, and the bar says where files go.
   */
  private fun dropProjects(files: List<java.nio.file.Path>) {
    scope.launch(Dispatchers.IO) {
      val folders = files.filter { java.nio.file.Files.isDirectory(it) }.mapNotNull { com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it) }
      // Not inside the drop: a question about a large folder would hold the other app.
      withContext(Dispatchers.EDT) {
        if (project.isDisposed) return@withContext
        if (folders.size == files.size) folders.forEach(::takeFolder)
        else bars.say(SettleBar(DROP_BAR, dropWord("project.files"), canUndo = false))
      }
    }
  }

  /** Files were dropped on the row of [threadId]: its conversation comes to the front, and they go into its message box. */
  private fun dropOnThread(threadId: String, files: List<java.nio.file.Path>) {
    // After the drop is over: to open a tab takes a moment, and the source of the drag waits for the end of the drop.
    com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater {
      if (project.isDisposed || !opens(threadId)) return@invokeLater
      j3.ui.chat.ComposerRequests.dropWhenShown(threadId, files)
      open(threadId)
    }
  }

  /**
   * Makes [folder] a project and opens its new-thread tab, the chooser and every window on it. The chooser is the
   * UI's; the project list is a file, and the roots ask the file system: this is done off the UI thread.
   */
  fun addFolder(folder: String) {
    // The chooser and the tab in front as they are at the ask: a pick or a tab change made meanwhile wins over this tab.
    val asked = firstOpener.asked()
    scope.launch(Dispatchers.IO) {
      val new = addToWorkspace(folder)
      project.service<RootAttacher>().sync()
      val path = J3Projects.normalise(folder)
      // The time of this add. A folder that was a project already is not added again, and keeps its time.
      if (new) firstSteps.added(path)
      // The new-thread tab of the project, with the caret in the prompt, and the chooser on it: one step, or neither.
      if (firstOpener.show(path, asked) == null) choicesChanged()
    }
  }

  /** Pins the thread, or takes its pin off. The store writes a small file: not on the UI thread. */
  fun togglePin(threadId: String) {
    scope.launch(Dispatchers.IO) { sessions.store.togglePin(threadId) }
  }

  /** Pins the thread ([on]) or takes its pin off, as its row's Pin and Unpin say. The store writes a small file: not on the UI thread. */
  fun setPinned(threadId: String, on: Boolean) {
    scope.launch(Dispatchers.IO) { sessions.store.setPinned(threadId, on) }
  }

  /** The name that is edited now, in the list or on a tab. */
  internal val renames = ThreadRenaming(sessions.store::get, sessions.nameSaves) { words -> sayBar(words) }

  /** Says [words] in the bar of the list for a few seconds. */
  internal fun sayBar(words: String) = bars.say(SettleBar(RENAME_BAR, words, canUndo = false))

  /** The thread whose row has the focus of the list, as the list says it. On the UI thread. */
  internal var focusedRow: String? = null
    private set

  /** Edits the name of the thread [threadId] on its tab, in [window] when it has one there. */
  internal fun renameOnTab(threadId: String, window: com.intellij.openapi.fileEditor.impl.EditorWindow?) {
    val of = renames.begin(threadId, RenamePlace.TAB) ?: return
    val field = openTabName(project, of, window, keep = { name -> renames.keep(of, name) }, leave = { renames.leave(of) })
    if (field == null) renames.leave(of) else renames.closeTab = field::end
  }

  /** The thread whose row menu is open, while it is: its row keeps its place in the list. Null for none. */
  val rowMenuFor = MutableStateFlow<String?>(null)

  /** Everything that can be done with a thread (board `RowMenu`), at the pointer. */
  fun showRowMenu(threadId: String) {
    val at = java.awt.MouseInfo.getPointerInfo()?.location
    scope.launch(Dispatchers.IO) {
      // The session says whether the thread can go on in the terminal: it looks at the disk, so not on the UI thread.
      val entry = visitEntryOf(threadId)
      withContext(Dispatchers.EDT) { showRowMenu(threadId, entry, at) }
    }
  }

  /** `Continue in Terminal` for the thread [threadId] as it is now; null when it can never go. Not for the UI thread. */
  internal fun visitEntryOf(threadId: String): j3.ui.chat.VisitEntry? {
    val thread = sessions.store.get(threadId)?.takeIf { j3.agents.goesOnInTerminal(it.agentId) } ?: return null
    // As j3 last found the program: a menu does not look for it. The start does.
    val ready = service<j3.settings.AgentStatesService>().book.all.value[thread.agentId]?.state
    val installed = ready != j3.agents.ReadyState.NOT_INSTALLED && ready != j3.agents.ReadyState.LOCATED_GONE
    return j3.ui.chat.visitEntry(sessions.visitRefusal(threadId), j3.agents.AgentDefinitions.byId(thread.agentId)?.name ?: thread.agentId, installed)
  }

  private fun showRowMenu(threadId: String, terminal: j3.ui.chat.VisitEntry?, at: java.awt.Point?) {
    val popup = rowMenuPopup(threadId, terminal) ?: return
    rowMenuFor.value = threadId
    popup.addListener(object : com.intellij.openapi.ui.popup.JBPopupListener {
      override fun onClosed(event: com.intellij.openapi.ui.popup.LightweightWindowEvent) {
        rowMenuFor.compareAndSet(threadId, null)
      }
    })
    at?.let { popup.show(com.intellij.ui.awt.RelativePoint(it)) } ?: popup.showCenteredInCurrentWindow(project)
  }

  /** The menu of the row of the thread [threadId], as [rowMenu] lists it; null for a thread that is gone. On the UI thread. */
  fun rowMenuPopup(threadId: String, terminal: j3.ui.chat.VisitEntry? = null): com.intellij.openapi.ui.popup.ListPopup? {
    val thread = sessions.store.get(threadId) ?: return null
    // By the path alone: no file system here.
    val scratch = java.nio.file.Path.of(thread.projectPath).startsWith(j3.J3Paths.scratch())
    val browser = com.intellij.openapi.util.SystemInfo.isMac && j3.ui.web.browserEnabled()
    val entries = rowMenu(thread, isUnread(thread, inFront = visibleId() == threadId), scratch, browser, com.intellij.openapi.util.SystemInfo.isMac, terminal)
    fun run(act: RowAct) {
      when (act) {
        RowAct.RENAME -> renames.begin(threadId, RenamePlace.ROW)
        // What the menu said is what is done, off the UI thread: the store writes a file.
        RowAct.PIN, RowAct.UNPIN -> scope.launch(Dispatchers.IO) { sessions.store.setPinned(threadId, act == RowAct.PIN) }
        // The thread in front is seen while it is in front: it becomes unread when its tab is left.
        // Asked when the store writes, not now: the tab may be left between this click and the write.
        RowAct.MARK_UNREAD -> project.service<ThreadPanelController>().markUnread(threadId)
        RowAct.MARK_READ -> project.service<ThreadPanelController>().markRead(threadId)
        RowAct.COPY_LINK, RowAct.COPY_FOLDER, RowAct.COPY_BRANCH, RowAct.COPY_SESSION -> copyValue(thread, act)?.let { j3.ui.chat.copyToClipboard(it) }
        RowAct.SETTLE -> settle(threadId, true)
        RowAct.REOPEN -> settle(threadId, false)
        RowAct.ARCHIVE -> archive(threadId)
        RowAct.NEW_ON_BRANCH -> newFrom(threadId, continues = false)
        RowAct.CONTINUE -> newFrom(threadId, continues = true)
        RowAct.TERMINAL -> project.service<j3.ui.panel.TerminalVisitStarter>().go(threadId)
        RowAct.BROWSER -> if (sessions.store.get(threadId) != null) j3.ui.web.openBrowserTab(project, threadId, takenOver = true, userOnly = true)
        RowAct.PREVIEW -> j3.ui.web.openPreviewPopup(project, threadId)
        RowAct.DELETE -> delete(threadId)
        RowAct.LABEL -> pickLabel(threadId)
        RowAct.REVIEWER -> project.service<j3.ui.panel.ReviewerPicks>().pickForThread(threadId, null, null) { true }
        RowAct.COPY -> {}
      }
    }
    // The key of an entry is the key of the action that does the same for the thread in front.
    val keys = mapOf(RowAct.RENAME to "j3.RenameThread", RowAct.MARK_UNREAD to "j3.MarkUnread", RowAct.MARK_READ to "j3.MarkUnread", RowAct.SETTLE to "j3.SettleThread")
    fun fill(group: DefaultActionGroup, list: List<RowMenuEntry>) {
      for (entry in list) {
        if (entry.lineAbove) group.addSeparator()
        if (entry.sub.isNotEmpty()) group.add(DefaultActionGroup(entry.text, true).also { fill(it, entry.sub) })
        else if (entry.opens) group.add(object : DumbAwareAction(entry.text), OpensList {
          override fun actionPerformed(e: AnActionEvent) = run(entry.act)
        })
        else group.add(object : DumbAwareAction(entry.text), RowIcon, RowWhy {
          override val why: String? = entry.why
          override val rowIcon: javax.swing.Icon? = when (entry.act) {
            RowAct.BROWSER -> com.intellij.icons.AllIcons.General.Web
            RowAct.PREVIEW -> j3.ui.MenuIcons.of("terminal")
            else -> null
          }
          init {
            keys[entry.act]?.let { id -> com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction(id)?.let { copyShortcutFrom(it) } }
          }
          override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.BGT
          override fun update(e: AnActionEvent) { e.presentation.isEnabled = entry.why == null }
          override fun actionPerformed(e: AnActionEvent) = run(entry.act)
        })
      }
    }
    val group = DefaultActionGroup().also { fill(it, entries) }
    val component = com.intellij.openapi.wm.WindowManager.getInstance().getFrame(project)?.rootPane ?: return null
    return j3.ui.selectPopup(null, group, com.intellij.ide.DataManager.getInstance().getDataContext(component), showDisabled = true, icons = true)
  }

  /** The swatches of the colour labels for the thread [threadId], at the pointer: a pick is kept with the thread. On the UI thread. */
  fun pickLabel(threadId: String) {
    val thread = sessions.store.get(threadId) ?: return
    val popup = labelPopup(thread.label) { label -> setLabel(threadId, label) }
    java.awt.MouseInfo.getPointerInfo()?.location?.let { popup.show(com.intellij.ui.awt.RelativePoint(it)) } ?: popup.showCenteredInCurrentWindow(project)
  }

  /** Gives the thread a colour label, or takes it off (null). The store writes a small file: not on the UI thread. */
  fun setLabel(threadId: String, label: String?) {
    scope.launch(Dispatchers.IO) { sessions.store.setLabel(threadId, label) }
  }

  /** Marks the thread unread, or read when its row is drawn unread: what the key of the menu's entry does for the thread in front. */
  fun toggleUnread(threadId: String) {
    val thread = sessions.store.get(threadId) ?: return
    val panel = project.service<ThreadPanelController>()
    if (isUnread(thread, inFront = visibleId() == threadId)) panel.markRead(threadId) else panel.markUnread(threadId)
  }

  // The service is made on the UI thread: the first list is built off it, in `init`.
  private val _state = MutableStateFlow(ThreadsPanelState(emptyList(), built = false))

  // The store, the clock and the tab selection all ask for a refresh, on different threads. Reading and publishing is
  // one step, so an older reading is never published over a newer one.
  private val builds = ListBuilds(scope, Dispatchers.IO, ::read) { _state.value = it }

  /** Builds the list here and shows it. Only for a caller that is not on the UI thread: the build asks the file system. */
  private fun rebuild() = builds.now()

  /** Builds the list off the calling thread and shows it: for a caller on the UI thread. */
  private fun refresh(): kotlinx.coroutines.Job = builds.later()
  val state: StateFlow<ThreadsPanelState> = _state

  init {
    refresh()
    // Once after the start, in one window: a project too large to be a good one is told so, once.
    if (!com.intellij.openapi.application.ApplicationManager.getApplication().isUnitTestMode) scope.launch(Dispatchers.IO) {
      delay(KEPT_READ_AFTER_MS)
      tellBroadProjectsOnce()
    }
    // Once after the start: the settled threads of earlier runs say why their worktrees are still there. It runs git.
    scope.launch(Dispatchers.IO) {
      delay(KEPT_READ_AFTER_MS)
      readKept()
    }
    scope.launch(Dispatchers.IO) { followFront() }
    followArchived()
    // A workspace changed, in this window or another: the list and the chooser's entries are read again.
    scope.launch(Dispatchers.IO) { workspaces.changes.collect { if (it != null) { rebuild(); _choices.value = readChoices() } } }
    // A project taken out of j3 or brought back, in this window or another: its threads go or come back (issue #10).
    scope.launch(Dispatchers.IO) { workspaces.removed.drop(1).collect { rebuild(); _choices.value = readChoices() } }
    scope.launch(Dispatchers.IO) {
      sessions.store.revision.threadListLooks { sessions.store.list() }.collect {
        // Before the list is read: a thread that began to wait is shown with what it waits for.
        waiting.value = readWaiting()
        doing.value = readDoing()
        rebuild()
        project.service<ThreadFiles>().refreshTitles()
      }
    }
    scope.launch(Dispatchers.IO) {
      // Running times count up with nothing changing in the store. Only while one is on show.
      // Ages ("7m") move too, only slower: those are brought up to date twice a minute.
      var seconds = 0
      while (true) {
        delay(1000)
        seconds++
        if (_state.value.ticking || seconds % 30 == 0) {
          rebuild()
          // A limit that runs out changes the row with no change of the store: the tab's dot follows.
          project.service<ThreadFiles>().refreshMarks()
        }
      }
    }
    scope.launch(Dispatchers.IO) { sessions.store.revision.sample(1000).onStart { emit(0L) }.collect { _choices.value = readChoices() } }
    scope.launch(Dispatchers.IO) {
      // A new query ends the search for the one before it. Nothing is searched, and no index is built, until the
      // query has two characters.
      // Also when the threads on show change: another project picked, a thread added or gone.
      combine(typed, _state.map { it.threadIds }.distinctUntilChanged()) { query, ids -> query to ids }.collectLatest { (query, ids) ->
        if (query.length < 2) {
          _messageHits.value = MessageHits()
          return@collectLatest
        }
        _messageHits.value = MessageHits(query, pending = true)
        // The user is still typing: wait for a pause.
        delay(SEARCH_PAUSE_MS)
        val palette = project.service<j3.palette.PaletteService>()
        palette.ensureIndex()
        // Again when the messages that can be found change: the index is filled on the side, and threads go on.
        combine(palette.revision, palette.indexing) { _, indexing -> indexing }.collectLatest { indexing ->
          val job = currentCoroutineContext()[kotlinx.coroutines.Job]
          val found = palette.searchMessages(query, MESSAGE_HITS, ids) { job?.isActive != false }
          job?.ensureActive()
          _messageHits.value = MessageHits(query, found, pending = indexing)
        }
      }
    }
    // A click on a thread link in a message: that thread's tab, in this window, and nothing else.
    // A link opens its thread in the window that was in front, not in every window.
    scope.launch(Dispatchers.EDT) {
      ThreadLinks.asked.collect { id ->
        val front = com.intellij.openapi.wm.IdeFocusManager.getGlobalInstance().lastFocusedFrame?.project
        if (!project.isDisposed && (front == null || front == project || !j3.workspace.J3Workspace.isWorkspace(front))) open(id)
      }
    }
    // Which thread is in front decides what counts as seen.
    scope.launch(Dispatchers.IO) { project.service<ThreadPanelController>().visible.collect { rebuild() } }
  }

  val actions = ThreadsPanelActions(
    newThread = ::newThread,
    open = ::open,
    openAt = { threadId, itemKey ->
      open(threadId)
      j3.ui.chat.FindRequests.show(threadId, itemKey)
    },
    settle = ::settle,
    pin = ::setPinned,
    // The same answer as Details: the session refuses a request that changed or was answered.
    answer = { threadId, key, choice, revision -> project.service<ThreadPanelController>().answer(threadId, key, choice, revision) },
    delete = ::delete,
    menu = ::showRowMenu,
    undoSettle = { id -> settle(id, false) },
    barAct = ::barAct,
    // The list opens on what the link counted: the project picked in the switcher, or every project.
    openArchived = { showArchived(projectFilter.value == null) },
    archivedScope = { all -> showArchived(all) },
    closeArchived = { showArchived(null) },
    restore = ::restore,
    listMenu = { host, bounds -> showListMenu(host, bounds) },
    filters = { host, bounds -> showListMenu(host, bounds, filtersOnly = true) },
    shown = { ids -> shown.value = ids },
    search = ::searchMessages,
    located = { done -> locate.update { afterLocated(it, done) } },
    addProject = ::addProject,
    cancelClone = ::cancelClone,
    newThreadKey = { runCatching { com.intellij.openapi.keymap.KeymapUtil.getFirstKeyboardShortcutText("j3.NewThread") }.getOrNull().orEmpty() },
    drop = ::dropOnThread,
    dropProjects = ::dropProjects,
    keepName = { of, name -> renames.keep(of, name) },
    leaveName = { of -> renames.leave(of) },
    focusedRow = { focusedRow = it },
    startWithoutProject = {
      // With a project picked the new thread would not be on show.
      if (projectFilter.value != null && projectFilter.value != SCRATCH_PROJECT) showProject(null)
      newThreadIn(SCRATCH_PROJECT)
    },
  )

  private val bars = SettleBars(scope, BAR_MS)

  /** Where a thread is settled and brought back: one at a time, off the UI thread. */
  private val settling = Dispatchers.IO.limitedParallelism(1)

  /** Shown for a few seconds after settling. */
  val bar: StateFlow<SettleBar?> = bars.bar

  /** In All projects, use the thread visible when the user pressed New. */
  private fun newThread() = newThreadIn(projectFilter.value, visibleThreadId = visibleId())

  /** A turn of the thread is stopped as the Stop button stops it: with the question first while a subagent runs. */
  fun stop(threadId: String) {
    scope.launch { if (sessions.store.get(threadId) != null) sessions.get(threadId).stopAsUser { question -> j3.sessions.askToStop(project, question) } }
  }

  /**
   * A new thread in the project of the thread [sourceId]. Its worktree starts from that thread's branch while the
   * repository has it. With [continues] it is set to start from that thread's conversation: its card is chosen in
   * the form. Nothing is sent to an agent: the user writes the first message and presses Start.
   */
  fun newFrom(sourceId: String, continues: Boolean) {
    scope.launch(Dispatchers.IO) {
      val source = sessions.store.get(sourceId) ?: return@launch
      val folder = source.projectPath.trimEnd('/').ifEmpty { "/" }
      if (Scratch.isScratch(folder) || !java.nio.file.Files.isDirectory(java.nio.file.Path.of(folder))) return@launch
      val defaults = newThreadStart(sessions.store.list(), folder)
      // Whether the branch is there; null when git could not be asked: the folder is no repository now, or the look failed.
      val exists = source.branch?.let { name ->
        runCatching { WorktreeManager().branchThere(folder, name) }.getOrNull()
      }
      val branch = source.branch?.takeIf { exists == true }
      // On this branch, and the branch is gone or not known: no thread is made on another one in its name, and the list's bar says why.
      if (!continues && branch == null) {
        source.branch?.let { name -> branchBar(source.id, name, exists)?.let { bars.say(it) } }
        return@launch
      }
      val created = sessions.store.create(
        folder, defaults.agentId, defaults.modelId, "New thread", wantsWorktree = branch != null,
        effortId = defaults.effortId, permissionMode = defaults.permissionMode, modeBeforePlan = defaults.modeBeforePlan, agentStandIn = !defaults.agentChosen, baseBranch = branch,
      )
      if (continues) sessions.store.update(created.id) { it.copy(continues = source.id, continuesTitle = source.title) }
      withContext(Dispatchers.EDT) { open(created.id) }
    }
  }

  /** [newFrom] with the conversation: `Continue in New Thread`. */
  fun continueInNew(sourceId: String) = newFrom(sourceId, continues = true)

  /** Call [made] off the UI thread before [then] and before the tab opens. */
  fun newThreadIn(
    inFront: String?, visibleThreadId: String? = null, made: (String) -> Unit = {}, then: (String) -> Unit = {},
  ) {
    scope.launch(Dispatchers.IO) {
      val available = threads()
      val target = j3.ui.chat.newThreadProject(inFront, visibleThreadId, available)
      val defaults = newThreadStart(available, target)
      // A project whose folder is gone cannot hold a new thread; such a thread starts with no project.
      val folder = defaults.project?.takeIf { java.nio.file.Files.isDirectory(java.nio.file.Path.of(it)) && !Scratch.isScratch(it) }
      val created = if (folder == null) {
        sessions.store.create(
          Scratch.newFolder(id = java.util.UUID.randomUUID().toString()).toString(), defaults.agentId, defaults.modelId, "New thread",
          effortId = defaults.effortId, permissionMode = defaults.permissionMode, modeBeforePlan = defaults.modeBeforePlan, agentStandIn = !defaults.agentChosen,
        )
      }
      else {
        addToWorkspace(folder)
        project.service<RootAttacher>().sync()
        // What is carried over from the last thread is checked against the folder as it is now.
        val manager = WorktreeManager()
        val repository = defaults.wantsWorktree && runCatching { manager.isRepository(folder) }.getOrDefault(false)
        val checked = checkedDefaults(defaults, repository, if (repository) runCatching { manager.branches(folder) }.getOrDefault(emptyList()) else emptyList())
        sessions.store.create(
          folder, checked.agentId, checked.modelId, "New thread", wantsWorktree = checked.wantsWorktree,
          effortId = checked.effortId, permissionMode = checked.permissionMode, baseBranch = checked.baseBranch, modeBeforePlan = checked.modeBeforePlan, agentStandIn = !checked.agentChosen,
        )
      }
      try { made(created.id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
      withContext(Dispatchers.EDT) {
        // What is to be done with the new thread is done before its tab is drawn.
        then(created.id)
        open(created.id)
      }
    }
  }

  /**
   * Settling takes the thread's worktree out of the window and leaves it on disk. If the rule of the clean-up lets
   * the worktree go, the user is asked whether to remove the folder as well. A worktree the rule keeps is never
   * offered for removal: the bar says why it stays.
   */
  private fun settle(threadId: String, settled: Boolean) {
    // The store writes the thread's file: all of it off the UI thread, the clicks of one thread in their order.
    scope.launch(settling) {
      // A thread that was deleted meanwhile is not settled.
      // Decided on the thread as it is at the write: one that works since the click is left as it is.
      val thread = settleInStore(sessions.store, threadId, settled) ?: return@launch
      if (!settled) {
        // Brought back, by Undo or by Reopen: the bar has nothing left to offer.
        bars.takeAway(threadId)
        return@launch
      }
      sessions.settled(threadId)
      val settlement = bars.show(settleBar(threadId, thread.title, worktreeRemoved = false))
      if (thread.worktreePath == null) return@launch
      afterSettle(threadId, thread, settlement)
    }
  }

  /** What follows the settling [settlement] of [thread], which has a worktree: its clean-up, or the question whether to remove it. */
  private fun afterSettle(threadId: String, thread: j3.threads.J3Thread, settlement: Long) {
    scope.launch(Dispatchers.IO) {
      // The settings say that such a worktree is removed without a question: by the same rule as any clean-up.
      if (j3.worktrees.CleanupCause.SETTLED in j3.worktrees.cleanupCauses(j3.settings.J3SettingsService.getInstance().loadedValues().worktrees)) {
        val results = j3.worktrees.WorktreeCleanupService.getInstance().clean(setOf(j3.worktrees.CleanupCause.SETTLED))
        val removed = results.any { it.removed && it.item.worktree.threadId == threadId }
        cleanedAfterSettle(bars, settlement, threadId, thread.title, removed, sessions.store.get(threadId)?.state == ThreadState.SETTLED)
        // A worktree that the clean-up kept says why in its row.
        readKept()
        return@launch
      }
      try {
        offerWorktreeRemoval(thread, settlement)
      }
      catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      }
      catch (e: Exception) {
        withContext(Dispatchers.EDT) {
          Messages.showErrorDialog(project, "The worktree of \"${thread.title}\" could not be looked at or removed: ${e.message ?: e.javaClass.simpleName}", "Settle Thread")
        }
      }
      // After the question, whatever the answer: the row says why a worktree that is still there is kept.
      readKept()
    }
  }

  /**
   * Asks whether the worktree of [thread], settled a moment ago, is removed as well, by the rule of the clean-up:
   * the one the Worktrees page goes by. A worktree the rule keeps is never offered. Runs git: off the UI thread.
   */
  private suspend fun offerWorktreeRemoval(thread: j3.threads.J3Thread, settlement: Long) {
    val threadId = thread.id
    val cleanup = j3.worktrees.WorktreeCleanupService.getInstance()
    val item = when (val offer = j3.worktrees.settleOffer(cleanup.plan(), threadId)) {
      j3.worktrees.SettleOffer.None -> return
      is j3.worktrees.SettleOffer.Kept -> {
        if (mayRemoveWorktree(thread, sessions.store.get(threadId))) bars.showLater(settleBar(threadId, thread.title, worktreeRemoved = false, kept = offer.reason), settlement)
        return
      }
      is j3.worktrees.SettleOffer.Ask -> offer.item
    }
    val remove = withContext(Dispatchers.EDT) {
      // The look took its time: a thread that was brought back meanwhile is not asked about.
      mayRemoveWorktree(thread, sessions.store.get(threadId)) &&
      Messages.showYesNoDialog(project, j3.worktrees.settleQuestion(item), "Settle Thread", "Remove Folder", "Keep", null) == Messages.YES
    }
    if (!remove) return
    // The dialog can stay open for any length of time. If the thread was brought back meanwhile, by Undo or
    // Reopen, the answer was about a settling that no longer holds.
    if (!mayRemoveWorktree(thread, sessions.store.get(threadId))) return
    // Removed by the clean-up, which asks the rule once more: the answer is not what lets the worktree go.
    val result = cleanup.clean(setOf(j3.worktrees.CleanupCause.SETTLED), only = setOf(item.worktree.path)).firstOrNull { it.item.worktree.threadId == threadId } ?: return
    // Only if the thread is still settled: an Undo pressed while the question was open has already brought it back.
    if (result.removed && sessions.store.get(threadId)?.state == ThreadState.SETTLED) bars.showLater(settleBar(threadId, thread.title, worktreeRemoved = true), settlement)
    val problem = if (result.removed) result.problem else "The worktree was not removed: ${result.problem ?: result.item.keep ?: "its folder is gone."}"
    if (problem != null) withContext(Dispatchers.EDT) { Messages.showErrorDialog(project, problem, "Settle Thread") }
  }

  private fun open(threadId: String) {
    if (opens(threadId)) FileEditorManager.getInstance(project).openFile(project.service<ThreadFiles>().file(threadId), true)
  }

  /** Whether the thread has a tab. For one that has none the bar says why. */
  private fun opens(threadId: String): Boolean {
    val thread = sessions.store.get(threadId) ?: return false
    if (sessions.isDeleting(threadId)) return false
    // A thread of a project taken out of j3 has no tab: the bar says where it went, and offers to bring it back.
    if (j3.projects.hiddenByRemoval(thread.projectPath, workspaces.removed.value)) {
      bars.say(hiddenLinkBar(threadId, thread.projectPath))
      return false
    }
    // An archived thread has no tab: it is restored from the archived list first. A link may name one.
    if (thread.archivedAt != null) {
      bars.say(SettleBar(threadId, j3.threads.archivedOpenNotice(thread.title), canUndo = false))
      return false
    }
    return true
  }

  /** The word at the end of a bar: Add project of a link to a hidden thread, the Undo of a removal. */
  private fun barAct(act: BarAct) {
    when (act) {
      is BarAct.AddProject -> {
        bars.takeAway(act.threadId)
        scope.launch(Dispatchers.IO) {
          addToWorkspace(act.folder)
          project.service<RootAttacher>().sync()
          choicesChanged()
          withContext(Dispatchers.EDT) { if (!project.isDisposed) open(act.threadId) }
        }
      }
      is BarAct.UndoRemoval -> undoRemoval(act)
    }
  }

  private fun delete(threadId: String) {
    val thread = sessions.store.get(threadId) ?: return
    val scratch = Scratch.isScratch(thread.projectPath)
    val question = deleteQuestion(thread.title, thread.projectPath, thread.worktreePath, thread.branch, j3.settings.J3SettingsService.getInstance().values.value.worktrees.cleanDeleted,
                                  scratch = scratch, ownFolder = scratch && Scratch.isOwnFolder(thread.projectPath))
    val answer = Messages.showYesNoDialog(project, question, "Delete Thread", "Delete", "Cancel", null)
    if (answer != Messages.YES) return
    // It may have gone to the terminal while the question stood.
    if (sessions.store.get(threadId)?.let(::inTerminal) == true) return
    project.service<ThreadFiles>().close(threadId)
    project.service<j3.ui.diff.DiffTabs>().close(threadId)
    // Not here: this is the UI thread, and closing a session can wait.
    // Once the thread is gone, its worktree is cleaned up when the settings say so.
    sessions.closeAndDelete(threadId)?.invokeOnCompletion { j3.worktrees.WorktreeCleanupService.getInstance().auto(j3.worktrees.CleanupCause.DELETED) }
    refresh()
  }
}

/** The thread links that were clicked ([linkAct]): the window opens the tab of each thread that is there. */
internal object ThreadLinks {
  private val _asked = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
  val asked: kotlinx.coroutines.flow.SharedFlow<String> = _asked

  fun open(threadId: String) {
    _asked.tryEmit(threadId)
  }
}

/** The tick of a row of the filter that is on. */
private const val TICK = "✓"

/** The filter shows this many projects at once; more of them scroll. */
private const val FILTER_PROJECTS_SHOWN = 10

private const val GROUP_BY_PROJECT_KEY = "j3.threads.groupByProject"
private const val BAR_MS = 8_000L

/** How often the project of the thread in front is looked at again, at most. */
private const val FRONT_EVERY_MS = 500L

/** How long after the start the worktrees of the settled threads are looked at: the start itself is not slowed by it. */
private const val KEPT_READ_AFTER_MS = 10_000L
private const val SEARCH_PAUSE_MS = 150L

/** How often the facts of the archived list are compared while nothing else says they changed. */
private const val ARCHIVED_TICK_MS = 2_000L

/** However many messages hold the query, the list takes this many threads at most, of the ones it shows. */
private const val MESSAGE_HITS = 50

/** The groups the list shows closed until the user opens them. */
internal val INITIALLY_COLLAPSED = setOf(SETTLED_ID)
