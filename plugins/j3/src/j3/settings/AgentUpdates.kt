package j3.settings

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.terminal.ui.TerminalWidget
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import j3.agents.AGENT_UPDATES
import j3.agents.AgentDefinitions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner
import org.jetbrains.plugins.terminal.ShellTerminalWidget
import org.jetbrains.plugins.terminal.shellStartupOptions
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

private val LOG = com.intellij.openapi.diagnostic.logger<AgentUpdatesService>()

/** How long a terminal's program may take to start before its update counts as ended. */
private const val NO_CONNECTOR_MS = 15_000L

/** What the window of an update says under its terminal while the command runs. */
const val UPDATE_STRIP: String = "This is the agent's own update command. j3 types nothing after it and passes no flag, no key and no account: if it asks something, answer it here."

/** What the strip says while j3 reads the version after the command ended. */
const val CHECKING_VERSION: String = "Checking the version…"

/** The strip once the update ended: [outcome] in its colour over the line under it, as HTML for a label. */
internal fun outcomeHtml(outcome: j3.agents.Outcome, dark: Boolean): String {
  val shade = when (outcome.tone) {
    j3.agents.OutcomeTone.GOOD -> j3.ui.J3Palette.green
    j3.agents.OutcomeTone.BAD -> j3.ui.J3Palette.red
    j3.agents.OutcomeTone.WARN -> j3.ui.J3Palette.amber
    j3.agents.OutcomeTone.PLAIN -> null
  }
  val line = com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(outcome.line)
  val more = com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(outcome.more)
  val colour = shade?.let { String.format("#%06X", if (dark) it.dark else it.light) }
  return "<html><b>" + (if (colour != null) "<font color='$colour'>$line</font>" else line) + "</b><br>$more</html>"
}

/**
 * The updates of the agents' CLIs (board `AgentUpdate`): each runs `<program> update` as the program of a terminal
 * `Update <agent>`, in a window over the window it was asked from, as a sign-in does ([SignInTerminal]). j3 types
 * nothing into it and reads nothing from it. The terminal outlives its window: closing the window does not stop an
 * update midway, and `Open terminal` shows it again. When its program ends, the agent's row is checked again.
 */
@Service(Service.Level.APP)
class AgentUpdatesService : Disposable {
  private val _updates = MutableStateFlow<Map<String, UpdateRun>>(emptyMap())

  /** By agent id: where its update stands since the page last opened. */
  val updates: StateFlow<Map<String, UpdateRun>> = _updates

  /** The terminal of each agent's last update, kept until the next one or until the app ends. */
  private val runs = HashMap<String, UpdateTerminal>()

  /**
   * Starts the update of [agentId], whose CLI is [program] (as the row found it), at version [before]. Nothing
   * starts while its update runs, or while [working] threads of it are working. On the UI thread.
   */
  internal fun start(
    project: Project?, parent: Component?, agentId: String, agentName: String, program: String, before: String?,
    /** The rows of facts over the terminal ([j3.agents.updateFacts]); [wanted] is the version its place named, null: none known. */
    facts: List<Pair<String, String>> = emptyList(), wanted: String? = null, working: () -> Int,
  ) {
    val start = signInStart(j3.agents.updateArgv(program), AgentDefinitions.envFor(agentId), System.getProperty("user.home")) ?: return
    // Under the lock a thread's start is let through with: never while a thread of the agent works or starts it.
    if (!AGENT_UPDATES.tryBegin(agentId, working)) return
    runs.remove(agentId)?.let { Disposer.dispose(it) }
    quietTerminalStarts()
    val terminal = UpdateTerminal(project, agentName, start, facts) { exit ->
      // The version after the end is read off the UI thread, 5 s at most; the words say what it found.
      val after = if (exit == 0) kotlinx.coroutines.runBlocking { j3.agents.AgentProbe().version(agentId, AgentDefinitions.envFor(agentId), program) } else null
      j3.agents.updateOutcome(agentName, exit, before, after, wanted)
    }
    Disposer.register(this, terminal)
    runs[agentId] = terminal
    _updates.update { it + (agentId to UpdateRun.Running(terminalShown = true)) }
    terminal.ended = { exit ->
      ApplicationManager.getApplication().invokeLater({
        if (runs[agentId] === terminal) {
          _updates.update { it + (agentId to UpdateRun.Ended(before, exit)) }
          val states = AgentStatesService.getInstance().states
          states.refresh(agentId, anew = true, handshake = true)
          // The new program's place is asked anew: the row says what is true after the update.
          AgentVersionsService.getInstance().lookAfterUpdate(states, agentId)
        }
        AGENT_UPDATES.end(agentId)
      }, com.intellij.openapi.application.ModalityState.any())
    }
    terminal.shown = { open ->
      _updates.update { now -> (now[agentId] as? UpdateRun.Running)?.let { now + (agentId to UpdateRun.Running(open)) } ?: now }
    }
    try {
      terminal.show(parent)
    }
    catch (e: Exception) {
      // The terminal did not open: the row says the update did not finish, and nothing waits for it.
      Disposer.dispose(terminal)
      runs.remove(agentId)
      _updates.update { it + (agentId to UpdateRun.Ended(before, null)) }
      AGENT_UPDATES.end(agentId)
      LOG.warn("j3 agent update: the terminal did not open (${e.javaClass.simpleName})")
    }
  }

  /** Shows the terminal of [agentId]'s last update again; nothing when there is none. On the UI thread. */
  internal fun open(parent: Component?, agentId: String) {
    runs[agentId]?.show(parent)
  }

  /** The page opened: what an update that ended said is said no more. */
  fun forgetEnded() {
    _updates.update { now -> now.filterValues { it is UpdateRun.Running } }
  }

  /** For the dev check: the terminal of [agentId]'s last update. */
  internal fun terminalOf(agentId: String): UpdateTerminal? = runs[agentId]

  override fun dispose() {
    runs.clear()
  }

  companion object {
    fun getInstance(): AgentUpdatesService = service()
  }
}

/**
 * The terminal of one update: its program started once, its window made each time it is shown. [ended] is told
 * the exit code once, when the program has ended; [shown] whether its window is open.
 */
internal class UpdateTerminal(
  private val project: Project?, private val agentName: String, private val start: SignInStart,
  /** The rows of facts over the terminal, fixed when the window opens. */
  private val facts: List<Pair<String, String>> = emptyList(),
  /** The result in words once the program ended with its exit code. It reads the version: never on the UI thread. */
  private val outcome: (Int?) -> j3.agents.Outcome = { j3.agents.updateOutcome(agentName, it, null, null, null) },
) : Disposable {
  @Volatile var ended: (Int?) -> Unit = {}
  @Volatile var shown: (Boolean) -> Unit = {}

  /** The exit code once the program ended; null while it runs. */
  @Volatile var exit: Int? = null
    private set

  @Volatile var done: Boolean = false
    private set

  /** The result in words once it was said; null before. For the dev check. */
  @Volatile var result: j3.agents.Outcome? = null
    private set

  // The result is said again in the colours of a new theme.
  private val strip = object : JLabel(UPDATE_STRIP) {
    override fun updateUI() {
      super.updateUI()
      result?.let { text = outcomeHtml(it, !com.intellij.ui.JBColor.isBright()) }
    }
  }.apply {
    foreground = NamedColorUtil.getInactiveTextColor()
    border = JBUI.Borders.empty(8, 2, 0, 2)
  }

  /** The terminal's widget, made with the first window. */
  var widget: TerminalWidget? = null
    private set

  /** The window that shows it now; null while none does. */
  var window: UpdateWindow? = null
    private set

  private fun widget(): TerminalWidget = widget ?: run {
    val runner = LocalTerminalDirectRunner.createTerminalRunner(project ?: ProjectManager.getInstance().defaultProject)
    val made = runner.startShellTerminalWidget(this, shellStartupOptions(start.folder) { it.shellCommand(start.argv).envVariables(start.env) }, true)
    widget = made
    // A program that could not be started gives no connector, and says so only in the terminal: the end is said all the same.
    com.intellij.util.concurrency.AppExecutorUtil.getAppScheduledExecutorService().schedule({
      if (!done && made.ttyConnector == null) finish(null)
    }, NO_CONNECTOR_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    made.ttyConnectorAccessor.executeWithTtyConnector { connector ->
      val process = ShellTerminalWidget.getProcessTtyConnector(connector)?.process
      if (process == null) finish(null)
      else process.onExit().whenComplete { gone, _ -> finish(runCatching { gone?.exitValue() }.getOrNull()) }
    }
    made
  }

  @Synchronized
  private fun finish(code: Int?) {
    if (done) return
    exit = code
    done = true
    ApplicationManager.getApplication().invokeLater({ strip.text = CHECKING_VERSION }, com.intellij.openapi.application.ModalityState.any())
    ApplicationManager.getApplication().executeOnPooledThread {
      val said = runCatching { outcome(code) }.getOrElse { j3.agents.updateOutcome(agentName, code, null, null, null) }
      ApplicationManager.getApplication().invokeLater({
        strip.text = outcomeHtml(said, !com.intellij.ui.JBColor.isBright())
        strip.foreground = com.intellij.util.ui.UIUtil.getLabelForeground()
        said.let { result = it }
      }, com.intellij.openapi.application.ModalityState.any())
    }
    ended(code)
  }

  /** Opens the window over [parent], or brings it to the front when it is open. On the UI thread; returns at once. */
  fun show(parent: Component?) {
    window?.let { open ->
      open.window?.toFront()
      return
    }
    val made = UpdateWindow(project, parent, j3.agents.updateTab(agentName), widget().component, strip, facts)
    window = made
    shown(true)
    Disposer.register(made.disposable) {
      window = null
      shown(false)
    }
    // Shown after this returns: the row and the page go on behind it.
    ApplicationManager.getApplication().invokeLater({ made.show() }, com.intellij.openapi.application.ModalityState.any())
  }

  override fun dispose() {
    window?.close(DialogWrapper.CANCEL_EXIT_CODE)
  }
}

/** The window of an update: the terminal, the strip under it, and `Close`. Closing it leaves the program running. */
internal class UpdateWindow(
  project: Project?, parent: Component?, title: String, private val terminal: JComponent, private val strip: JLabel,
  private val facts: List<Pair<String, String>> = emptyList(),
) :
  DialogWrapper(project, parent, true, IdeModalityType.IDE) {
  init {
    this.title = title
    setCancelButtonText("Close")
    init()
  }

  override fun createActions(): Array<Action> = arrayOf(cancelAction)

  override fun createCenterPanel(): JComponent = JPanel(BorderLayout()).apply {
    if (facts.isNotEmpty()) add(factsPanel(facts), BorderLayout.NORTH)
    add(terminal, BorderLayout.CENTER)
    add(strip, BorderLayout.SOUTH)
    preferredSize = Dimension(JBUI.scale(720), JBUI.scale(420))
  }

  override fun getPreferredFocusedComponent(): JComponent? = null

  /** The facts over the terminal, label and value, as the board `Updates` draws them: the label dim, the address a link. */
  private fun factsPanel(facts: List<Pair<String, String>>): JComponent = JPanel(java.awt.GridBagLayout()).apply {
    border = JBUI.Borders.empty(0, 2, 8, 2)
    facts.forEachIndexed { row, (label, value) ->
      val at = java.awt.GridBagConstraints().apply { gridy = row; anchor = java.awt.GridBagConstraints.WEST; insets = JBUI.insets(1, 0, 1, 16) }
      add(JLabel(label).apply { foreground = NamedColorUtil.getInactiveTextColor() }, at.apply { gridx = 0 })
      val shown: JComponent = when {
        label == "Found at" -> com.intellij.ui.components.ActionLink(value.removePrefix("https://")) { com.intellij.ide.BrowserUtil.browse(value) }
          .apply { accessibleContext.accessibleDescription = "Open $value" }
        label == "Command" || label == "Program" -> JLabel(value).apply { font = com.intellij.util.ui.JBFont.create(java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, font.size)) }
        else -> JLabel(value)
      }
      add(shown, java.awt.GridBagConstraints().apply { gridy = row; gridx = 1; weightx = 1.0; anchor = java.awt.GridBagConstraints.WEST; insets = JBUI.insets(1, 0) })
    }
  }
}
