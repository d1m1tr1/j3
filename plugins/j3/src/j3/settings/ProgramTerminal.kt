package j3.settings

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.terminal.ui.TerminalWidget
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.ShellTerminalWidget
import org.jetbrains.plugins.terminal.shellStartupOptions
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import javax.swing.JComponent

private val LOG = com.intellij.openapi.diagnostic.logger<ProgramTerminal>()

/** How long a terminal may take to show the process of its command. After that j3 says that it cannot see it. */
private const val NO_CONNECTOR_MS = 15_000L

/** The terminal of one command that changes the program of an agent. The command is started once, whatever window shows it. */
internal interface CommandTerminal : Disposable {
  /** What a window shows. The first call starts the command. Null when that failed. On the UI thread. */
  val component: JComponent?

  /** Runs [show], which opens the first window with [component] in it. On the UI thread. */
  fun begin(show: () -> Unit)
}

/** The variables that a terminal gives its program, whatever the environment says. */
private val OF_THE_TERMINAL = setOf("TERM", "COLORTERM", "TERMINAL_EMULATOR", "TERM_SESSION_ID")

/** The encoding that a terminal gives its program when the environment names none. */
private val ENCODING = setOf("LANG", "LC_ALL", "LC_CTYPE")

/**
 * The environment of a command in a terminal: [env] as it is, and of what the platform made of it ([configured]) only what a
 * terminal has to say. The platform lets the variables that a project sets for its terminals win.
 */
internal fun terminalEnvironment(env: Map<String, String>, configured: Map<String, String>): Map<String, String> {
  val encoding = if (ENCODING.any { it in env }) emptyMap() else configured.filterKeys { it in ENCODING }
  return env + encoding + configured.filterKeys { it in OF_THE_TERMINAL }
}

/** Runs [start] in a terminal of the platform. j3 types nothing into it, and reads and keeps nothing of it. [watch] follows its process. */
internal class ProgramTerminal(private val project: Project?, private val start: SignInStart, private val watch: CommandWatch) : CommandTerminal {
  /** The terminal's widget, made with the first window. */
  var widget: TerminalWidget? = null
    private set

  /** The terminal was asked for: once, whatever came of it. A window that is opened later never starts the command. */
  private var tried = false

  override val component: JComponent?
    get() {
      widget?.let { return it.component }
      if (tried) return null
      tried = true
      val runner = object : LocalTerminalDirectRunner(project ?: ProjectManager.getInstance().defaultProject) {
        override fun configureStartupOptions(baseOptions: ShellStartupOptions): ShellStartupOptions =
          super.configureStartupOptions(baseOptions).let { made ->
            // Put back last: the platform can also change the words of a shell.
            made.builder().shellCommand(start.argv).envVariables(terminalEnvironment(start.env, made.envVariables)).build()
          }
      }
      val options = shellStartupOptions(start.folder) { it.shellCommand(start.argv).envVariables(start.env).processType(TerminalProcessType.NON_SHELL) }
      // From here the command can run, whatever fails: also a program that could not be started gives no connector, and says so only in the terminal.
      watch.given()
      com.intellij.util.concurrency.AppExecutorUtil.getAppScheduledExecutorService().schedule(watch::late, NO_CONNECTOR_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
      val made = runner.startShellTerminalWidget(this, options, true)
      widget = made
      made.ttyConnectorAccessor.executeWithTtyConnector { connector -> watch.connected(ShellTerminalWidget.getProcessTtyConnector(connector)?.process) }
      return made.component
    }

  override fun begin(show: () -> Unit) {
    watch.opens(show)?.let { LOG.warn("j3: the terminal of a command did not open (${it.javaClass.simpleName})") }
  }

  override fun dispose() {}
}
