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

/** The Terminal window, in the bottom group of the left stripe: the terminals of the thread in front. */
internal class TerminalWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadPanelController>()
    val window = TerminalWindow(project, toolWindow, controller.state, project.service<ThreadTerminals>(), { controller.visible.value }, controller::selectedThreadId)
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
) : Disposable {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val manager = toolWindow.contentManager

  /** What the window says while it has no terminal. A window with a text of its own stays open when its last tab closes. */
  private var message = ""
  private var thread: ThreadPanelState? = null
  private var status = ""

  /** True while the tabs are made to follow the terminals: a tab that goes then is not closed by the user. */
  private var syncing = false

  init {
    toolWindow.setTitleActions(listOf(object : DumbAwareAction("Add Selection to Message", "Put the text selected in the terminal into the message of the thread", J3Icons.AddToMessage) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = shownThread()?.let { terminals.shown(it) } != null
      }

      override fun actionPerformed(e: AnActionEvent) = addSelection()
    }))
    (toolWindow as? ToolWindowEx)?.setTabActions(object : DumbAwareAction("New Terminal", "New terminal in the thread's folder", AllIcons.General.Add) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = shownThread() != null
      }

      override fun actionPerformed(e: AnActionEvent) = newTerminal()
    })
    manager.addContentManagerListener(object : ContentManagerListener {
      override fun contentRemoved(event: ContentManagerEvent) {
        if (syncing) return
        val id = event.content.getUserData(TERMINAL_ID) ?: return
        // The user closed the tab: its terminal ends, with its shell.
        thread?.threadId?.let { terminals.close(it, id) }
      }

      override fun selectionChanged(event: ContentManagerEvent) {
        if (syncing || event.operation != ContentManagerEvent.ContentOperation.add) return
        val id = event.content.getUserData(TERMINAL_ID) ?: return
        shownThread()?.let { terminals.select(it, id) }
      }
    })
    (toolWindow as? ToolWindowEx)?.emptyText?.text = "Open a thread to use a terminal in its folder."
    scope.launch {
      combine(threadState, terminals.revision, terminals.problem) { thread, _, _ -> thread }.collect { render(it) }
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
    "tabs=${tabs().map { it.displayName }} shown=${thread?.threadId?.let { terminals.shown(it)?.name }} selected=${manager.selectedContent?.displayName} " +
    "message='${if (tabs().isEmpty()) message else ""}' status='$status'"

  private fun tabs(): List<Content> = manager.contents.filter { it.getUserData(TERMINAL_ID) != null }

  private fun render(state: ThreadPanelState?) {
    if (thread?.threadId != state?.threadId) status = ""
    thread = state
    val entries = state?.let { terminals.of(it.threadId) }.orEmpty()
    val shown = state?.let { terminals.shown(it.threadId) }
    val problem = terminals.problem.value?.takeIf { it.first == state?.threadId }?.second
    message = when {
      state == null -> "Open a thread to use a terminal in its folder."
      problem != null -> problem
      else -> "No terminal yet. Press + to start a shell in ${state.folder}."
    }
    (toolWindow as? ToolWindowEx)?.emptyText?.text = message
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
      val wanted = tabs().firstOrNull { it.getUserData(TERMINAL_ID) == shown?.id }
      if (wanted != null && manager.selectedContent !== wanted) manager.setSelectedContent(wanted)
    }
    finally {
      syncing = false
    }
  }

  /** The thread the window shows, when the j3 window is still about it: a click in the moment after a change of thread acts on nothing. */
  private fun shownThread(): String? = thread?.threadId?.takeIf { it == currentThread() }

  private fun newTerminal() {
    val id = shownThread() ?: return
    terminals.open(id) { it?.widget?.widget?.requestFocus() }
  }

  private fun say(text: String) {
    status = text
    ToolWindowManager.getInstance(project).notifyByBalloon(toolWindow.id, MessageType.INFO, text)
  }

  /** Puts the text selected in the terminal into the draft of the thread's message, as a block. Nothing is sent. */
  private fun addSelection() {
    val id = shownThread() ?: return
    val widget = terminals.shown(id)?.widget?.widget ?: return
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
