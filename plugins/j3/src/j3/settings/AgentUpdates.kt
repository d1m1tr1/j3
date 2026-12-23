package j3.settings

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.terminal.ui.TerminalWidget
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.agents.AGENT_GATE
import j3.agents.AgentDefinitions
import j3.agents.AgentGate
import j3.agents.Begun
import j3.agents.ProgramChange
import j3.agents.UpdatePhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

/** How long a terminal may take to show the process of its command. After that j3 says that it cannot see it. */
private const val NO_CONNECTOR_MS = 15_000L

/** Keep enough room for the CLI's prompts, in the user's UI scale. */
internal fun agentTerminalSize(): Dimension = Dimension(KitSwing.space(720), KitSwing.space(420))

internal fun JLabel.styleTerminalStrip(finished: Boolean = false) {
  font = KitSwingType().secondary
  foreground = KitSwing.color(if (finished) KitColor.Ink else KitColor.InkMuted)
  border = JBUI.Borders.empty(KitSpace.s2, KitSpace.s0_5, 0, KitSpace.s0_5)
}

private fun factLabel(value: String, muted: Boolean = false, mono: Boolean = false): JLabel = object : JLabel() {
  init {
    putClientProperty("html.disable", true)
    text = value
  }

  override fun updateUI() {
    super.updateUI()
    val type = KitSwingType()
    font = when {
      mono -> type.body.deriveFont(mapOf(java.awt.font.TextAttribute.FAMILY to java.awt.Font.MONOSPACED))
      muted -> type.secondary
      else -> type.body
    }
    foreground = KitSwing.color(if (muted) KitColor.InkMuted else KitColor.Ink)
  }
}

/** What the window of an update says under its terminal while the command runs. */
const val UPDATE_STRIP: String = "This is the agent's own update command. j3 types nothing after it and passes no flag, no key and no account: if it asks something, answer it here."

/** What the strip says while j3 reads the version after the command ended. */
const val CHECKING_VERSION: String = "Checking the version…"

/** The strip once the update ended: [outcome] in its colour over the line under it, as HTML for a label. */
internal fun outcomeHtml(outcome: j3.agents.Outcome, dark: Boolean): String {
  val shade = when (outcome.tone) {
    j3.agents.OutcomeTone.GOOD -> KitColor.Success
    j3.agents.OutcomeTone.BAD -> KitColor.Danger
    j3.agents.OutcomeTone.WARN -> KitColor.Warning
    j3.agents.OutcomeTone.PLAIN -> null
  }
  val line = com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(outcome.line)
  val more = com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(outcome.more)
  val colour = shade?.let { String.format("#%06X", it.of(dark)) }
  return "<html><b>" + (if (colour != null) "<font color='$colour'>$line</font>" else line) + "</b><br>$more</html>"
}

/**
 * The updates of the agents' CLIs (board `AgentUpdate`): each runs `<program> update` as the program of a terminal
 * `Update <agent>`, in a window over the window it was asked from, as a sign-in does ([SignInTerminal]). j3 types
 * nothing into it and reads nothing from it. The terminal outlives its window: closing the window does not stop an
 * update midway, and `Open terminal` shows it again. The gate of the agent is closed until its program has ended and
 * the version was read. When j3 cannot see the program, only the user can say so ([saidEnded]).
 */
@Service(Service.Level.APP)
class AgentUpdatesService(private val scope: CoroutineScope) : Disposable {
  private val _updates = MutableStateFlow<Map<String, UpdateRun>>(emptyMap())

  /** By agent id: where its update stands since the page last opened. */
  val updates: StateFlow<Map<String, UpdateRun>> = _updates

  /** The last update of an agent: its [terminal] and its [run]. Kept until the next one or until the app ends. On the UI thread. */
  private class Kept(val terminal: UpdateTerminal, val run: ProgramRun<String>)

  private val runs = HashMap<String, Kept>()

  init {
    // The row says what the gate knows: whether the process of the update is seen.
    scope.launch {
      AGENT_GATE.changing.collect { changing ->
        _updates.update { now -> now.mapValues { (id, run) -> if (run is UpdateRun.Running) run.copy(unseen = changing[id]?.phase == UpdatePhase.UNSEEN) else run } }
      }
    }
  }

  /**
   * Starts the update of [agentId], whose CLI is [program] (as the row found it), at version [before]. Nothing
   * starts while its update runs, while a one-off request of it runs, or while [working] threads of it are working.
   */
  internal fun start(
    project: Project?, parent: Component?, agentId: String, agentName: String, program: String, before: String?,
    /** The rows of facts over the terminal ([j3.agents.updateFacts]); [wanted] is the version its place named, null: none known. */
    facts: List<Pair<String, String>> = emptyList(), wanted: String? = null, working: () -> Int,
  ) {
    val start = signInStart(j3.agents.updateArgv(program), AgentDefinitions.envFor(agentId), System.getProperty("user.home")) ?: return
    scope.launch {
      val hold = (AGENT_GATE.begin(ProgramChange.UPDATE, agentId, working) as? Begun.Yes)?.hold ?: return@launch
      withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { run(project, parent, agentId, agentName, program, before, start, facts, wanted, hold) }
    }
  }

  /** Runs the command of an update under its [hold]. On the UI thread. */
  private fun run(
    project: Project?, parent: Component?, agentId: String, agentName: String, program: String, before: String?, start: SignInStart, facts: List<Pair<String, String>>,
    wanted: String?, hold: AgentGate.UpdateHold,
  ) {
    runs.remove(agentId)?.let { Disposer.dispose(it.terminal) }
    quietTerminalStarts()
    lateinit var terminal: UpdateTerminal
    val run = ProgramRun(scope, hold, look = {
      // Also after one that failed: a script's file does not change with what it starts.
      j3.agents.AgentPrograms.versions.forget(agentId)
      val (found, version) = j3.agents.AgentPrograms.installed(agentId)
      if ((found as? j3.agents.ProgramFound.There)?.program?.path == program) version else j3.agents.AgentProbe().version(agentId, AgentDefinitions.envFor(agentId), program)
    }) { end, after ->
      val exit = end.exit(before, after)
      ApplicationManager.getApplication().invokeLater({
        // What the user said to have ended is said as that: j3 saw no failure.
        terminal.says(j3.agents.updateOutcome(agentName, if (end == CommandEnd.SaidEnded) 0 else exit, before, after, wanted))
        if (runs[agentId]?.terminal === terminal) {
          _updates.update { it + (agentId to UpdateRun.Ended(before, exit)) }
          val service = AgentStatesService.getInstance()
          service.askAnew(agentId)
          // The new program's place is asked anew: the row says what is true after the update.
          AgentVersionsService.getInstance().lookAfterUpdate(service.states, agentId)
        }
      }, ModalityState.any())
    }
    terminal = UpdateTerminal(project, agentName, start, facts, run)
    Disposer.register(this, terminal)
    runs[agentId] = Kept(terminal, run)
    _updates.update { it + (agentId to UpdateRun.Running(terminalShown = true)) }
    terminal.shown = { open ->
      _updates.update { now -> (now[agentId] as? UpdateRun.Running)?.let { now + (agentId to it.copy(terminalShown = open)) } ?: now }
    }
    terminal.opens(parent)
  }

  /** Shows the terminal of [agentId]'s last update again; nothing when there is none. On the UI thread. */
  internal fun open(parent: Component?, agentId: String) {
    runs[agentId]?.terminal?.show(parent)
  }

  /** `It has ended`: the user saw in the terminal that the command of [agentId]'s update is over. On the UI thread. */
  fun saidEnded(agentId: String) {
    runs[agentId]?.run?.ends(CommandEnd.SaidEnded)
  }

  /** The page opened: what an update that ended said is said no more. */
  fun forgetEnded() {
    _updates.update { now -> now.filterValues { it is UpdateRun.Running } }
  }

  /** For the dev check: the terminal of [agentId]'s last update. */
  internal fun terminalOf(agentId: String): UpdateTerminal? = runs[agentId]?.terminal

  override fun dispose() {
    runs.clear()
  }

  companion object {
    fun getInstance(): AgentUpdatesService = service()
  }
}

/**
 * The terminal of one update: its program started once, its window made each time it is shown. [run] is told the end of
 * the program, and whether j3 can see it; [shown] whether its window is open.
 */
internal class UpdateTerminal(
  private val project: Project?, private val agentName: String, private val start: SignInStart,
  /** The rows of facts over the terminal, fixed when the window opens. */
  private val facts: List<Pair<String, String>> = emptyList(),
  private val run: ProgramRun<*>,
) : Disposable {
  @Volatile var shown: (Boolean) -> Unit = {}

  /** The exit code once the program ended; null while it runs. */
  @Volatile var exit: Int? = null
    private set

  /** The result in words once it was said; null before. For the dev check. */
  @Volatile var result: j3.agents.Outcome? = null
    private set

  private val watch = CommandWatch(sees = run::sees) { end ->
    exit = (end as? CommandEnd.Exit)?.code
    if (run.ends(end) != null) ApplicationManager.getApplication().invokeLater({ if (result == null) strip.text = CHECKING_VERSION }, ModalityState.any())
  }

  // The result is said again in the colours of a new theme.
  private val strip: JLabel = object : JLabel(UPDATE_STRIP) {
    override fun updateUI() {
      super.updateUI()
      styleTerminalStrip(finished = result != null)
      result?.let { text = outcomeHtml(it, !com.intellij.ui.JBColor.isBright()) }
    }
  }

  /** The terminal's widget, made with the first window. */
  var widget: TerminalWidget? = null
    private set

  /** The window that shows it now; null while none does. */
  var window: UpdateWindow? = null
    private set

  private fun widget(): TerminalWidget? = widget ?: run {
    // The runner had the command and gave no terminal: it does not get it a second time.
    if (watch.isGiven) return null
    val runner = LocalTerminalDirectRunner.createTerminalRunner(project ?: ProjectManager.getInstance().defaultProject)
    val options = shellStartupOptions(start.folder) { it.shellCommand(start.argv).envVariables(start.env) }
    // From here the command can run, whatever fails: also a program that could not be started gives no connector, and says so only in the terminal.
    watch.given()
    com.intellij.util.concurrency.AppExecutorUtil.getAppScheduledExecutorService().schedule(watch::late, NO_CONNECTOR_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    val made = runner.startShellTerminalWidget(this, options, true)
    widget = made
    made.ttyConnectorAccessor.executeWithTtyConnector { connector -> watch.connected(ShellTerminalWidget.getProcessTtyConnector(connector)?.process) }
    made
  }

  /** The [outcome] of the update, under the terminal. On the UI thread. */
  fun says(outcome: j3.agents.Outcome) {
    result = outcome
    strip.text = outcomeHtml(outcome, !com.intellij.ui.JBColor.isBright())
    strip.styleTerminalStrip(finished = true)
  }

  /** Starts the command in a window over [parent]. On the UI thread. */
  fun opens(parent: Component?) {
    watch.opens { show(parent) }?.let { LOG.warn("j3 agent update: the terminal did not open (${it.javaClass.simpleName})") }
  }

  /** Opens the window over [parent], or brings it to the front when it is open. On the UI thread; returns at once. */
  fun show(parent: Component?) {
    window?.let { open ->
      open.window?.toFront()
      return
    }
    val made = UpdateWindow(project, parent, j3.agents.updateTab(agentName), widget()?.component ?: JPanel(), strip, facts)
    window = made
    shown(true)
    Disposer.register(made.disposable) {
      window = null
      shown(false)
    }
    // Shown after this returns: the row and the page go on behind it.
    ApplicationManager.getApplication().invokeLater({ made.show() }, ModalityState.any())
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
    preferredSize = agentTerminalSize()
  }

  override fun getPreferredFocusedComponent(): JComponent? = null

  /** The facts over the terminal, label and value, as the board `Updates` draws them: the label dim, the address a link. */
  private fun factsPanel(facts: List<Pair<String, String>>): JComponent = JPanel(java.awt.GridBagLayout()).apply {
    val side = KitSwing.space(KitSpace.s0_5)
    border = javax.swing.BorderFactory.createEmptyBorder(0, side, KitSwing.space(KitSpace.s2), side)
    val stroke = KitSpace.stroke.value.toInt()
    facts.forEachIndexed { row, (label, value) ->
      val at = java.awt.GridBagConstraints().apply {
        gridy = row
        anchor = java.awt.GridBagConstraints.WEST
        insets = JBUI.insets(stroke, 0, stroke, KitSpace.s4)
      }
      add(factLabel(label, muted = true), at.apply { gridx = 0 })
      val shown: JComponent = when {
        label == "Found at" -> com.intellij.ui.components.ActionLink(value.removePrefix("https://")) { com.intellij.ide.BrowserUtil.browse(value) }
          .apply { accessibleContext.accessibleDescription = "Open $value" }
        else -> factLabel(value, mono = label == "Command" || label == "Program")
      }
      add(shown, java.awt.GridBagConstraints().apply {
        gridy = row
        gridx = 1
        weightx = 1.0
        anchor = java.awt.GridBagConstraints.WEST
        insets = JBUI.insets(stroke, 0)
      })
    }
  }
}
