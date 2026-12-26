package j3.ui.windows

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.terminal.JBTerminalWidget
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentManagerEvent
import com.intellij.ui.content.ContentManagerListener
import j3.repos.folderName
import j3.ui.ProjectDotIcon
import j3.ui.chat.ComposerRequests
import j3.ui.panel.ThreadPanelController
import j3.ui.panel.ThreadPanelState
import j3.ui.panel.ThreadTerminals
import j3.ui.panel.terminalExcerpt
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.swing.JComponent

/** The Terminal window, in the bottom group of the left stripe: the terminals of the thread in front, or of every thread. */
internal class TerminalWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadPanelController>()
    val threads = project.service<j3.ui.ThreadsController>()
    val window = TerminalWindow(project, toolWindow, controller.state, project.service<ThreadTerminals>(), { controller.visible.value }, controller::selectedThreadId,
                                filter = threads.projectFilter, projects = { threads.projectChoices().mapNotNull { it.path } })
    toolWindow.component.putClientProperty(WINDOW, window)
    Disposer.register(toolWindow.disposable, window)
  }
}

private const val WINDOW = "j3.terminal.window"

/** The id of the terminal that a tab of the window shows. */
private val TERMINAL_ID: Key<Int> = Key.create("j3.terminal.id")

/** The id of the terminal that [tab] shows; null for a tab that shows none. */
internal fun terminalIdOf(tab: Content): Int? = tab.getUserData(TERMINAL_ID)

/**
 * A tab for the terminal [id], drawn by [component] and named [name]. [make] makes the platform's tab. The terminal
 * is not the tab's: it goes on when the tab is taken away.
 */
internal fun terminalTab(make: (JComponent, String) -> Content, component: JComponent, name: String, id: Int): Content {
  val tab = make(component, name)
  tab.putUserData(TERMINAL_ID, id)
  tab.isCloseable = true
  // The platform ends a tab's component with the tab. The terminal is ended by the one who started it.
  tab.setShouldDisposeContent(false)
  return tab
}

/**
 * What the Terminal window holds: one tab for each terminal of the thread in front, a button for a new one, and a
 * header action that puts the selected text into the draft of the thread's message. A terminal is started only by a
 * click. The terminals themselves belong to [terminals]: they go on when the window is hidden or shows another
 * thread, and closing a tab ends its terminal. Made and used on the UI thread.
 */
internal class TerminalWindow(
  private val project: Project,
  private val toolWindow: ToolWindow,
  private val threadState: StateFlow<ThreadPanelState?>,
  private val terminals: ThreadTerminals,
  /** The thread whose conversation is in front, or null. */
  private val visibleThread: () -> String?,
  /** The thread the window is about at this moment. What it shows follows that thread by a moment. */
  private val currentThread: () -> String?,
  /** The project of the filter of the thread list; null for all projects. */
  private val filter: StateFlow<String?> = kotlinx.coroutines.flow.MutableStateFlow(null),
  /** The project folders, as they are kept in memory. */
  private val projects: () -> List<String> = { emptyList() },
) : Disposable {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val manager = toolWindow.contentManager

  /** What the window says while it has no terminal. A window with a text of its own stays open when its last tab closes. */
  private var message = ""
  private var thread: ThreadPanelState? = null
  private var status = ""

  /** True while the tabs are made to follow the terminals: a tab that goes then is not closed by the user. */
  private var syncing = false

  /** The switch All threads: every open terminal is listed, by project and thread. Off: those of the thread in front. */
  private val allThreads = kotlinx.coroutines.flow.MutableStateFlow(false)
  private val sessions get() = j3.sessions.ThreadSessions.getInstance()

  /** Whose terminals the window lists with the switch off: the thread in front, else the project of the filter. */
  private fun frontOwner(): String? = thread?.threadId ?: filter.value?.takeIf { it in projects() }?.let { projectOwner(it) }

  /** The project folder of an owner: its own for a project, and that of its thread. From memory. */
  private fun projectOf(owner: String): String? = ownerProject(owner) ?: sessions.store.get(owner)?.projectPath

  /** Whose terminal the tab in front shows. */
  private fun selectedOwner(): String? = manager.selectedContent?.getUserData(TERMINAL_ID)?.let { terminals.ownerOf(it) }

  /** Where `+` can start a terminal now ([newTerminals]). */
  private fun choices(): List<NewTerminal> {
    val now = shownThread()?.let { sessions.store.get(it) }
    // The thread in front and the thread the window shows are not the same one yet, either way round: a press then starts nothing.
    if (currentThread() != thread?.threadId) return emptyList()
    val front = now?.let { TerminalFront(it.id, it.workDir, it.projectPath, it.worktreePath != null) }
    return newTerminals(front, filter.value, projects(), j3.repos.RepoService.getInstance().lists())
  }

  init {
    val addSelectionAction = object : DumbAwareAction(
      bottomWords("terminal.add"), bottomWords("terminal.add.description"), J3Icons.AddToMessage,
    ) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = selectionGoesTo(selectedOwner(), shownThread())
      }

      override fun actionPerformed(e: AnActionEvent) = addSelection()
    }
    (toolWindow as? ToolWindowEx)?.setTabActions(object : DumbAwareAction(
      bottomWords("terminal.new"), bottomWords("terminal.new.description"), AllIcons.General.Add,
    ) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun update(e: AnActionEvent) {
        val offered = choices()
        e.presentation.isEnabled = offered.isNotEmpty()
        e.presentation.description = when {
          offered.isEmpty() -> "New terminal: open a thread or add a project first"
          offered.size == 1 -> offered.single().folder.let { newTerminalTip(it, (writtenIn(it, j3.J3Paths.workspace().toString()) || writtenIn(it, j3.J3Paths.home().resolve("workspaces").toString()))) }
          else -> "New terminal: choose the folder"
        }
      }

      override fun actionPerformed(e: AnActionEvent) = newTerminal(e.inputEvent?.component as? JComponent)
    })
    // Cmd+T / Ctrl+T in j3.Terminal opens a new terminal tab rather than a browser tab (#124).
    val terminalNewTabKey = object : j3.ui.right.WindowKeyAction() {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = choices().isNotEmpty()
      }
      override fun actionPerformed(e: AnActionEvent) = newTerminal(null)
    }
    val mod = if (com.intellij.openapi.util.SystemInfoRt.isMac) java.awt.event.InputEvent.META_DOWN_MASK else java.awt.event.InputEvent.CTRL_DOWN_MASK
    terminalNewTabKey.registerCustomShortcutSet(
      com.intellij.openapi.actionSystem.CustomShortcutSet(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_T, mod)),
      toolWindow.component,
    )
    toolWindow.setTitleActions(listOf(
      object : com.intellij.openapi.project.DumbAwareToggleAction(
        bottomWords("terminal.all"), bottomWords("terminal.all.description"), AllIcons.Actions.ShowAsTree,
      ) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun isSelected(e: AnActionEvent) = allThreads.value
        override fun setSelected(e: AnActionEvent, state: Boolean) {
          allThreads.value = state
        }
      },
      addSelectionAction,
    ))
    manager.addContentManagerListener(object : ContentManagerListener {
      override fun contentRemoved(event: ContentManagerEvent) {
        if (syncing) return
        val id = event.content.getUserData(TERMINAL_ID) ?: return
        // The user closed the tab: its terminal ends, with its shell.
        terminals.ownerOf(id)?.let { terminals.close(it, id) }
      }

      override fun selectionChanged(event: ContentManagerEvent) {
        if (syncing || event.operation != ContentManagerEvent.ContentOperation.add) return
        val id = event.content.getUserData(TERMINAL_ID) ?: return
        terminals.ownerOf(id)?.let { terminals.select(it, id) }
      }
    })
    (toolWindow as? ToolWindowEx)?.emptyText?.text = "Open a thread to use a terminal in its folder."
    scope.launch {
      combine(threadState, terminals.revision, terminals.problem, filter, allThreads) { thread, _, _, _, _ -> thread }.collect { render(it) }
    }
  }

  override fun dispose() {
    // The terminals are not the window's: they go on without it.
    scope.cancel()
  }

  companion object {
    /** What [toolWindow] holds, for the dev command that checks it. */
    fun of(toolWindow: ToolWindow): TerminalWindow? = toolWindow.component.getClientProperty(WINDOW) as? TerminalWindow
  }

  /** A line for whoever checks the window without looking at it. */
  fun describe(): String =
    "tabs=${tabs().map { (if (it.icon != null) "● " else "") + it.displayName }} shown=${frontOwner()?.let { terminals.shown(it)?.name }} selected=${manager.selectedContent?.displayName} " +
    "all=${allThreads.value} new=${choices().map { it.label }} " +
    "message='${if (tabs().isEmpty()) message else ""}' status='$status'"

  private fun tabs(): List<Content> = manager.contents.filter { it.getUserData(TERMINAL_ID) != null }

  private fun render(state: ThreadPanelState?) {
    if (thread?.threadId != state?.threadId) status = ""
    thread = state
    val front = frontOwner()
    val owners = shownOwners(terminals.owners(), front, allThreads.value, ::projectOf)
    val entries = owners.flatMap { terminals.of(it) }
    val shown = front?.let { terminals.shown(it) }
    val problem = terminals.problem.value?.takeIf { it.first == front }?.second
    message = when {
      problem != null -> problem
      state != null -> noTerminalText(state.folder, state.ownFolder)
      front != null -> ownerProject(front).let { noTerminalText(it, it != null && (writtenIn(it, j3.J3Paths.workspace().toString()) || writtenIn(it, j3.J3Paths.home().resolve("workspaces").toString()))) }
      else -> "Open a thread to use a terminal in its folder, or press + to start one in a project."
    }
    // The colour dot of the project, when the terminals that are open are of more than one.
    val dots = terminalDots(terminals.owners().map(::projectOf))
    (toolWindow as? ToolWindowEx)?.emptyText?.text = message
    // The tab in front before any tab is taken away: the window puts another one in front by itself when that one goes.
    val chosen = j3.ui.panel.selectedBefore(manager.selectedContent?.getUserData(TERMINAL_ID), entries.map { it.id })
    syncing = true
    try {
      for (tab in tabs()) {
        val entry = entries.firstOrNull { it.id == tab.getUserData(TERMINAL_ID) }
        // Another thread's terminal, or one that ended. A terminal under the same id is never another one.
        if (entry == null || tab.component !== entry.widget.widget.component) manager.removeContent(tab, true)
      }
      for (entry in entries) {
        if (tabs().any { it.getUserData(TERMINAL_ID) == entry.id }) continue
        manager.addContent(terminalTab({ component, name -> manager.factory.createContent(component, name, false) }, entry.widget.widget.component, entry.name, entry.id))
      }
      for (tab in tabs()) {
        val id = tab.getUserData(TERMINAL_ID)
        val project = id?.let { terminals.ownerOf(it) }?.let(::projectOf)
        val dot = terminalTabIcon(tab.icon, project.takeIf { dots }, entries.firstOrNull { it.id == id }?.widget?.agentId)
        // First that the icon is drawn, then the icon: the tab is drawn again when its icon changes.
        tab.putUserData(ToolWindow.SHOW_CONTENT_ICON, dot != null)
        if (tab.icon !== dot) tab.icon = dot
      }
      // The tabs stand in the order of the list: those of a project together. Tabs that stand otherwise are put in again.
      val order = entries.map { it.id }
      if (tabs().mapNotNull { it.getUserData(TERMINAL_ID) } != order) {
        val standing = manager.selectedContent?.getUserData(TERMINAL_ID)
        val byId = tabs().associateBy { it.getUserData(TERMINAL_ID) }
        for (tab in byId.values) manager.removeContent(tab, false)
        for (id in order) byId[id]?.let { manager.addContent(it) }
        byId[standing]?.let { manager.setSelectedContent(it) }
      }
      val toFront = terminalToFront(allThreads.value, chosen, shown?.id, order, terminals.takeAsked(order))
      tabs().firstOrNull { toFront != null && it.getUserData(TERMINAL_ID) == toFront }?.let { manager.setSelectedContent(it) }
    }
    finally {
      syncing = false
    }
  }

  /** The thread the window shows, when the j3 window is still about it: a click in the moment after a change of thread acts on nothing. */
  private fun shownThread(): String? = thread?.threadId?.takeIf { it == currentThread() }

  /** Starts a terminal where `+` says: at once in the one folder there is, and after a pick when there are several. */
  private fun newTerminal(under: JComponent?) {
    val offered = choices()
    if (offered.size <= 1) {
      offered.singleOrNull()?.let { start(it) }
      return
    }
    val group = com.intellij.openapi.actionSystem.DefaultActionGroup()
    for (choice in offered) group.add(object : DumbAwareAction(choice.label, choice.folder, null) {
      override fun actionPerformed(e: AnActionEvent) = start(choice)
    })
    val context = com.intellij.ide.DataManager.getInstance().getDataContext(under ?: toolWindow.component)
    val popup = j3.ui.selectPopup(bottomWords("terminal.folder"), group, context)
    if (under != null) popup.showUnderneathOf(under) else popup.showInCenterOf(toolWindow.component)
  }

  /** Starts the terminal of [choice]. For the dev commands too. */
  fun start(choice: NewTerminal) {
    val thread = sessions.store.get(choice.owner)
    // Always in the folder that the menu named, also when the thread has got another folder since. The folder of the
    // thread itself is named after the thread, and a repository of its project folder after the repository.
    val name = if (thread != null && choice.folder == thread.workDir) terminalTabName(terminals.shell(), thread.title, null) else terminalTabName(terminals.shell(), null, choice.folder)
    terminals.openIn(choice.owner, choice.folder, name) { it?.widget?.widget?.requestFocus() }
  }

  /** Where `+` can start a terminal now, and the switch All threads, for the dev commands. */
  fun newChoices(): List<NewTerminal> = choices()
  fun listAll(on: Boolean) {
    allThreads.value = on
  }

  private fun say(text: String) {
    status = text
    ToolWindowManager.getInstance(project).notifyByBalloon(toolWindow.id, MessageType.INFO, text)
  }

  /** Puts the text selected in the terminal into the draft of the thread's message, as a block. Nothing is sent. */
  private fun addSelection() {
    // The terminal of the tab in front, and only when it is a terminal of the thread in front.
    val id = shownThread() ?: return
    val tab = manager.selectedContent?.getUserData(TERMINAL_ID) ?: return
    if (!selectionGoesTo(terminals.ownerOf(tab), id)) return
    val widget = terminals.of(id).firstOrNull { it.id == tab }?.widget?.widget ?: return
    val excerpt = terminalExcerpt(JBTerminalWidget.asJediTermWidget(widget)?.selectedText.orEmpty())
    when {
      excerpt.isEmpty() -> say("Select text in the terminal first.")
      visibleThread() != id -> say("Bring the thread's conversation to the front to add to its message.")
      else -> {
        ComposerRequests.insert(id, excerpt)
        say("Added to the message.")
      }
    }
  }
}

/** Keep the tab icon while the project stays the same. */
internal class TerminalProjectDot(val project: String) : javax.swing.Icon by ProjectDotIcon(folderName(project))

internal fun terminalProjectDot(current: javax.swing.Icon?, project: String?): TerminalProjectDot? = when {
  project == null -> null
  current is TerminalProjectDot && current.project == project -> current
  else -> TerminalProjectDot(project)
}

/** The icon of a terminal's tab: the badge of the agent [agentId] whose own program runs there (#30), else the dot of its [project]. */
internal fun terminalTabIcon(current: javax.swing.Icon?, project: String?, agentId: String?): javax.swing.Icon? {
  if (agentId == null) return terminalProjectDot(current, project)
  // No dot of a state: the tab says whose program it is, and its thread how that stands.
  val badge = j3.ui.chat.threadTabMark(agentId, j3.agents.AgentDefinitions.byId(agentId)?.name ?: agentId, j3.ui.ThreadStatus.IDLE)?.let { j3.ui.chat.ThreadTabIcon(it) }
  return if (badge == current) current else badge
}
