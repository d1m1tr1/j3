package j3.settings

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import j3.agents.AgentDefinitions
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner
import org.jetbrains.plugins.terminal.shellStartupOptions
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * Sign in in a terminal (board `SignIn`, states 1–3): the agent's own sign-in command runs as the program of a
 * terminal `Sign in · <agent>`, with the strip under it. The argv is started as it is, never typed into a shell.
 * j3 reads nothing from that terminal and logs nothing of it. When it is closed, its program ends with it and the
 * agent is asked again by its handshake; the row then says what that says ([afterSignIn]).
 *
 * The terminal stands in a window of its own over the window it was asked from: the settings, from where it is
 * asked, take every key while they are open, and a tab behind them could not be typed in.
 */
internal object SignInTerminal {
  /** Whether [agentId] has a sign-in command j3 can start: else there is no button. */
  fun offered(agentId: String): Boolean = signInArgv(agentId, null) != null

  /** Opens the sign-in of [agentId] and, once its window is closed, asks the agent again. On the UI thread. */
  fun open(project: Project?, parent: Component?, agentId: String, agentName: String) {
    val located = programOf(J3SettingsService.getInstance().values.value.agentPrograms, agentId)
    val argv = signInArgv(agentId, located) ?: return
    val start = signInStart(argv, AgentDefinitions.envFor(agentId), System.getProperty("user.home"))
    if (start == null) {
      Messages.showErrorDialog(parent, "${lineOfName(agentName)} is not found on PATH. Locate its program first.", signInTab(agentName))
      return
    }
    val states = AgentStatesService.getInstance()
    val before = signedIn((states.states.checks.value[agentId] as? AgentCheck.Known)?.state?.signedIn)
    quietTerminalStarts()
    val window = SignInWindow(project, parent, agentName, start, signInHint(agentKindOf(agentId)))
    window.show()
    states.signedInBefore(agentId, before)
    // The terminal's program ends with the window, a moment later: the agent is asked once it has.
    com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
      awaitEnd({ window.widget?.ttyConnector?.isConnected == true }, END_WAIT_MS, 100)
      states.states.refresh(agentId, anew = true, handshake = true)
    }
  }

  private const val END_WAIT_MS = 5_000L

  private fun lineOfName(name: String) = j3.git.lineOf(name.take(400), 80)

  private fun agentKindOf(agentId: String): j3.setup.AgentKind = when (agentId) {
    "claude" -> j3.setup.AgentKind.CLAUDE
    "codex" -> j3.setup.AgentKind.CODEX
    else -> j3.setup.AgentKind.OTHER
  }
}

/** The window of a sign-in: the terminal running the program, the strip, and `Close`. */
internal class SignInWindow(
  private val project: Project?, parent: Component?, agentName: String, private val start: SignInStart, private val hint: String?,
) : DialogWrapper(project, parent, true, IdeModalityType.IDE) {
  private val terminal: Disposable = Disposer.newDisposable(disposable, "j3 sign-in terminal")

  /** The terminal's widget, once the window was made. For the dev check. */
  var widget: com.intellij.terminal.ui.TerminalWidget? = null
    private set

  init {
    title = signInTab(agentName)
    setCancelButtonText("Close")
    init()
  }

  override fun createActions(): Array<Action> = arrayOf(cancelAction)

  override fun createCenterPanel(): JComponent {
    val runner = LocalTerminalDirectRunner.createTerminalRunner(project ?: ProjectManager.getInstance().defaultProject)
    val widget = runner.startShellTerminalWidget(terminal, shellStartupOptions(start.folder) { it.shellCommand(start.argv).envVariables(start.env) }, true)
    val strip = JLabel(listOfNotNull(hint, SIGN_IN_STRIP).joinToString(" ")).apply {
      foreground = NamedColorUtil.getInactiveTextColor()
      border = JBUI.Borders.empty(8, 2, 0, 2)
    }
    this.widget = widget
    return JPanel(BorderLayout()).apply {
      add(widget.component, BorderLayout.CENTER)
      add(strip, BorderLayout.SOUTH)
      preferredSize = Dimension(JBUI.scale(720), JBUI.scale(420))
    }
  }

  override fun getPreferredFocusedComponent(): JComponent? = null
}
