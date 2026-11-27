package j3.ui.right

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.terminal.JBTerminalWidget
import com.intellij.ui.JBColor
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.ui.chat.ComposerRequests
import j3.ui.panel.RunningTerminal
import j3.ui.panel.TerminalEntry
import j3.ui.panel.ThreadPanelState
import j3.ui.panel.ThreadTerminals
import j3.ui.panel.terminalExcerpt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The Terminal tab of the right panel: the terminals of the thread in front as chips, the one that is shown, a
 * button for a new one, and a button that puts the selected text into the draft of the thread's message. A terminal
 * is started only by a click. The terminals themselves belong to [terminals] and go on when the tab shows another
 * thread. Made and used on the UI thread.
 */
internal class TerminalTab(
  private val threadState: StateFlow<ThreadPanelState?>,
  private val terminals: ThreadTerminals,
  /** The thread whose conversation is in front, or null. */
  private val visibleThread: () -> String?,
  /** The thread the panel is about at this moment. What the tab shows follows it by a moment. */
  private val currentThread: () -> String?,
) : JPanel(BorderLayout()), Disposable {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val chips = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(2), 0)).apply { isOpaque = false }
  private val holder = JPanel(BorderLayout())
  private val message = plainText().apply { border = JBUI.Borders.empty(14); foreground = UIUtil.getContextHelpForeground() }
  private val status = plainText().apply { foreground = UIUtil.getContextHelpForeground() }
  private val addButton = JButton("Add selection to message").apply { addActionListener { addSelection() } }
  private val closeButton = JButton("Close terminal").apply { addActionListener { closeShown() } }
  private var thread: ThreadPanelState? = null
  private var chipsFor: List<Pair<Int, String>>? = null
  private var held: JComponent? = null

  init {
    add(JPanel(BorderLayout()).apply {
      border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(JBColor.border()), JBUI.Borders.empty(6, 8, 0, 8))
      add(chips, BorderLayout.CENTER)
    }, BorderLayout.NORTH)
    add(holder, BorderLayout.CENTER)
    add(JPanel(VerticalLayout(JBUI.scale(6))).apply {
      border = JBUI.Borders.compound(JBUI.Borders.customLineTop(JBColor.border()), JBUI.Borders.empty(8))
      add(status)
      add(JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
        add(addButton)
        add(closeButton)
      })
    }, BorderLayout.SOUTH)
    scope.launch {
      combine(threadState, terminals.revision, terminals.problem) { thread, _, _ -> thread }.collect { render(it) }
    }
  }

  override fun dispose() {
    scope.cancel()
    // The terminals are not the tab's: they are only taken out of it.
    removeAll()
    holder.removeAll()
    held = null
  }

  /** A line for whoever checks the tab without looking at it. */
  fun describe(): String = "chips=${chipsFor?.map { it.second }} shown=${thread?.threadId?.let { terminals.shown(it)?.name }} held=${held != null} message='${message.text}' status='${status.text}'"

  private fun render(state: ThreadPanelState?) {
    if (thread?.threadId != state?.threadId) status.text = ""
    thread = state
    val entries = state?.let { terminals.of(it.threadId) }.orEmpty()
    val shown = state?.let { terminals.shown(it.threadId) }
    val wanted = entries.map { it.id to it.name }
    if (wanted != chipsFor || chips.componentCount == 0) {
      chips.removeAll()
      for (entry in entries) chips.add(StripButton(entry.name).also { chip -> chip.addActionListener { pick(entry) } })
      if (state != null) chips.add(StripButton("+").also { chip ->
        chip.toolTipText = "New terminal in the thread's folder"
        chip.addActionListener { newTerminal() }
      })
      chipsFor = wanted
    }
    for ((index, entry) in entries.withIndex()) (chips.getComponent(index) as? StripButton)?.shown = entry.id == shown?.id
    val component = shown?.widget?.widget?.component
    if (component !== held || holder.componentCount == 0) {
      holder.removeAll()
      holder.add(component ?: message, BorderLayout.CENTER)
      held = component
    }
    val problem = terminals.problem.value?.takeIf { it.first == state?.threadId }?.second
    message.text = when {
      state == null -> "Open a thread to use a terminal in its folder."
      problem != null -> problem
      else -> "No terminal yet. Press + to start a shell in ${state.folder}."
    }
    addButton.isEnabled = shown != null
    closeButton.isEnabled = shown != null
    revalidate()
    repaint()
  }

  /** The thread the tab shows, when the panel is still about it: a click in the moment after a change of thread acts on nothing. */
  private fun shownThread(): String? = thread?.threadId?.takeIf { it == currentThread() }

  private fun pick(entry: TerminalEntry<RunningTerminal>) {
    val id = shownThread() ?: return
    terminals.select(id, entry.id)
    entry.widget.widget.requestFocus()
  }

  private fun newTerminal() {
    val id = shownThread() ?: return
    terminals.open(id) { it?.widget?.widget?.requestFocus() }
  }

  private fun closeShown() {
    val id = shownThread() ?: return
    terminals.shown(id)?.let { terminals.close(id, it.id) }
  }

  /** Puts the text selected in the terminal into the draft of the thread's message, as a block. Nothing is sent. */
  private fun addSelection() {
    val id = shownThread() ?: return
    val widget = terminals.shown(id)?.widget?.widget ?: return
    val excerpt = terminalExcerpt(JBTerminalWidget.asJediTermWidget(widget)?.selectedText.orEmpty())
    status.text = when {
      excerpt.isEmpty() -> "Select text in the terminal first."
      visibleThread() != id -> "Bring the thread's conversation to the front to add to its message."
      else -> {
        ComposerRequests.insert(id, excerpt)
        "Added to the message."
      }
    }
  }
}
