package j3.dev

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import j3.J3Paths
import j3.agents.AgentGate
import j3.agents.AgentProgramFinder
import j3.agents.MakerCommand
import j3.agents.MakerWay
import j3.agents.ReadinessBook
import j3.settings.AgentInstalls
import j3.settings.AgentInstallsService
import j3.settings.InstallOf
import j3.settings.InstallRun
import j3.settings.InstallWorld
import j3.settings.ProgramTerminal
import j3.settings.installArgv
import j3.settings.isOpen
import j3.settings.openInstall
import j3.settings.openInstallWindow
import j3.settings.quietTerminalStarts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Component
import java.awt.Container
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.KeyStroke

private const val AGENT = "claude"
private const val VERSION = "2.1.357"

/** The least height of the window with a terminal, when the words and the buttons under it are there. */
private const val WITH_FOOT = 430

/** What a fake installer leaves: the program, or nothing. */
private class FakeInstall(val name: String, val leaves: Boolean, val exit: Int, val seconds: Int)

/**
 * The computer of `versions-run`: a folder of the dev home with a home, a PATH and a login shell of its own. The only command
 * in it is a script of this folder. The makers' commands are not in it, and nothing outside [dir] is started.
 */
private class FakeComputer(val dir: Path, scope: CoroutineScope) {
  private val bin: Path = Files.createDirectories(dir.resolve("bin"))
  private val shell = script(dir.resolve("shell"), """
    printf '%s\n' "$@" > '$dir/shell.words'
    pwd > '$dir/shell.folder'
    /usr/bin/env > '$dir/shell.env'
    exec /bin/sh -c "$3"
  """)
  private val program = script(Files.createDirectories(dir.resolve("source")).resolve(AGENT), """
    echo "$*" >> '$dir/program.calls'
    case "$1" in
      --version) echo '$VERSION';;
      --help) echo 'Commands:';;
      *) exit 2;;
    esac
  """)
  @Volatile private var commands = emptyMap<String, List<MakerCommand>>()

  init {
    // Found, and never asked to install anything.
    script(bin.resolve("npm"), "exit 9")
    script(bin.resolve("node"), "echo v24.0.0")
  }

  private fun env() = mapOf("PATH" to "$bin", "SHELL" to "$shell", "HOME" to "$dir")
  private val gate = AgentGate()
  private val book = ReadinessBook()

  val installs = AgentInstalls(scope, InstallWorld(
    env = ::env, home = "$dir", finder = { AgentProgramFinder(::env, book = { book }, home = "$dir", gate = gate) }, askShell = {}, gate = gate, working = { 0 }, located = { null },
    dropLocated = { _, _ -> }, hidden = { false }, changed = {},
    launch = { project, start, watch ->
      // The last guard: only the script of this folder, by the shell of this folder.
      val allowed = commands.values.flatten().map { installArgv("$shell", it) }
      check(start.argv in allowed && start.folder == "$dir" && start.env == env()) { "not a fake" }
      quietTerminalStarts()
      ProgramTerminal(project, start, watch)
    },
    ui = ANY_EDT, commands = { commands },
  ))

  private fun script(file: Path, text: String): Path {
    Files.writeString(file, "#!/bin/sh\n" + text.trimIndent() + "\n")
    check(file.toFile().setExecutable(true))
    return file
  }

  /** The agent is not there, and its only way is [install]. */
  fun offers(install: FakeInstall) {
    Files.deleteIfExists(bin.resolve(AGENT))
    for (name in listOf("installer.calls", "shell.words", "shell.folder", "shell.env")) Files.deleteIfExists(dir.resolve(name))
    val file = script(dir.resolve("installer-${install.name}.sh"), """
      echo ran >> '$dir/installer.calls'
      echo 'This is a fake installer. It downloads nothing.'
      /bin/sleep ${install.seconds}
      ${if (install.leaves) "/bin/cp -p '$program' '$bin/' && echo 'Installed $VERSION.'" else "echo 'Nothing was installed.'"}
      exit ${install.exit}
    """)
    commands = mapOf(AGENT to listOf(MakerCommand(MakerWay.NPM, "/bin/sh '$file'", "https://example.invalid/")))
  }

  private fun lines(name: String) = dir.resolve(name).let { if (Files.exists(it)) Files.readAllLines(it) else emptyList() }

  fun ran(): Int = lines("installer.calls").size

  /** What was not right with the start of the command; empty when all was. */
  fun wrongStart(): List<String> = listOfNotNull(
    "words=${lines("shell.words")}".takeIf { lines("shell.words") != listOf("-l", "-c", commands.getValue(AGENT).single().command) },
    "folder=${lines("shell.folder")}".takeIf { lines("shell.folder").singleOrNull()?.let { Path.of(it).toRealPath() } != dir.toRealPath() },
    lines("shell.env").associate { it.substringBefore('=') to it.substringAfter('=', "") }.let { env ->
      val missing = env().filter { (name, value) -> env[name] != value }.keys
      // Names only: a value can be the user's.
      "env missing=$missing term=${env["TERM"]} all=${env.keys.sorted()}".takeIf { missing.isNotEmpty() || env["TERM"] != "xterm-256color" }
    },
  )

  /** Whether the program was only asked what it is. */
  fun onlyAsked(): Boolean = lines("program.calls").all { it.startsWith("--") }

  fun install(): InstallOf? = installs.runs.value[AGENT]
}

/** A key was about to go to a window that is not of the stand-in: the whole run stops. */
internal class NotTheStandIn : IllegalStateException("the window Install is not of the stand-in: nothing was pressed")

/** Does [press] when the installs behind the window, [owner], are those of the run, [mine]. Else nothing is pressed. */
internal fun <T : Any> onlyIn(mine: T, owner: T?, press: () -> Unit) {
  if (owner !== mine) throw NotTheStandIn()
  press()
}

private suspend fun waitFor(what: String, seconds: Int = 20, done: suspend () -> Boolean) {
  check(withTimeoutOrNull(seconds * 1000L) { while (!done()) delay(50); true } == true) { "waited in vain: $what" }
}

/**
 * `versions-run` (#90, dev home only): the window Install and its terminal together, with fake installers. Run by the keyboard and
 * the agent is there; an installer that ends with 1; one that ends with 0 and leaves nothing; a window closed while the command
 * runs, and `Open terminal`; Esc right after Run. One line for each step says `ok` or what was wrong. The windows are drawn in j3
 * Light and j3 Dark (`dev-frame-versions-run-<step>-<light|dark>.png`). No maker's command is in it, nothing is installed, and no
 * agent gets a message.
 *
 * It does not start while a window Install, an install or an update is there. Before each key it is proved that the window is of the
 * fake installs; when it is not, nothing is pressed and the run stops.
 */
internal suspend fun versionsRun(project: Project, say: (String) -> Unit): String {
  val home = J3Paths.home()
  val dir = withContext(Dispatchers.IO) { Files.createTempDirectory(home, "versions-run").toRealPath() }
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  val service = AgentInstallsService.getInstance()
  val computer = withContext(Dispatchers.IO) { FakeComputer(dir, scope) }
  var wrong = 0

  /** The window of the run. One of the user's installs is never it. */
  suspend fun window(): JDialog? = withContext(ANY_EDT) { openInstallWindow(AGENT)?.takeIf { (_, installs) -> installs === computer.installs }?.first?.takeIf { it.isShowing } as? JDialog }
  suspend fun close() {
    withContext(ANY_EDT) { DialogWrapper.findInstance((window() ?: return@withContext).rootPane)?.close(DialogWrapper.CANCEL_EXIT_CODE) }
    waitFor("the window is closed") { window() == null }
  }
  fun listening(at: Component): Component? = at.takeIf { it.keyListeners.isNotEmpty() } ?: (at as? Container)?.components?.firstNotNullOfOrNull(::listening)
  fun press(window: JDialog, code: Int) {
    val target = listening(window.contentPane) ?: error("nothing in the window takes keys")
    for (type in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
      val event = KeyEvent(target, type, System.currentTimeMillis(), 0, code, if (code == KeyEvent.VK_TAB) '\t' else '\n')
      for (listener in target.keyListeners) {
        // Looked at for each key, in the same event as the key.
        val owner = openInstallWindow(AGENT)?.takeIf { (shown, _) -> shown === window }?.second
        // Enter closes nothing, so the window is the same one until the key is up again.
        onlyIn(computer.installs, owner) { if (type == KeyEvent.KEY_PRESSED) listener.keyPressed(event) else listener.keyReleased(event) }
      }
    }
  }
  suspend fun opened(): JDialog {
    withContext(ANY_EDT) {
      openInstall(project, null, AGENT)
      onlyIn(computer.installs, j3.settings.installsOfWindow(AGENT)) {}
    }
    waitFor("the window is open") { window() != null }
    // The tools are looked for, and the parts of the window take their heights.
    delay(1_800)
    return window() ?: error("the window went away")
  }
  /** Tab from Cancel to Run, then Enter. With [esc] the window is closed in the same event as the press. */
  suspend fun run(window: JDialog, esc: Boolean = false) {
    withContext(ANY_EDT) { press(window, KeyEvent.VK_TAB) }
    delay(400)
    withContext(ANY_EDT) {
      press(window, KeyEvent.VK_ENTER)
      if (esc) (window.rootPane.getActionForKeyStroke(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0)) ?: error("Esc does nothing")).actionPerformed(java.awt.event.ActionEvent(window.rootPane, 0, "esc"))
    }
  }
  suspend fun picture(name: String): String = window()?.let {
    draw(it.rootPane, home.resolve("dev-frame-versions-run-$name.png"))
    delay(400)
    draw(it.rootPane, home.resolve("dev-frame-versions-run-$name.png"))
  } ?: "$name: no window"
  suspend fun pictures(name: String): List<String> = ArrayList<String>().also { made -> themesAnyModality { theme -> made += picture("$name-$theme") } }
  suspend fun words(): String = withContext(ANY_EDT) { (computer.installs.terminal(AGENT) as? ProgramTerminal)?.widget?.getText()?.toString().orEmpty() }
  suspend fun ended() = waitFor("the install has an end") { computer.install()?.run?.isOpen == false }
  /** The terminal of the install is in the window that is open. */
  suspend fun holdsTerminal(): Boolean = withContext(ANY_EDT) {
    val shown: JComponent? = (computer.installs.terminal(AGENT) as? ProgramTerminal)?.widget?.component
    shown != null && shown.isShowing && window()?.let { javax.swing.SwingUtilities.isDescendingFrom(shown, it) } == true
  }

  /** What of the window cannot be seen: a part lower than it wants to be, or a whole window lower than [least]. */
  suspend fun cut(least: Int): String? = withContext(ANY_EDT) {
    val window = window() ?: return@withContext "no window"
    val low = com.intellij.util.ui.UIUtil.uiTraverser(window.contentPane).filter(JComponent::class.java)
      .filter { it.isShowing && it.isPreferredSizeSet && it.height < it.preferredSize.height }.map { "${it.height} of ${it.preferredSize.height}" }.toList()
    "the window is cut: ${window.contentPane.height} high, parts $low".takeIf { low.isNotEmpty() || window.contentPane.height < least }
  }

  suspend fun step(name: String, install: FakeInstall, end: InstallRun, body: suspend () -> List<String>) {
    val problems = ArrayList<String>()
    try {
      withContext(Dispatchers.IO) { computer.offers(install) }
      problems += body()
      ended()
      val run = computer.install()?.run
      if (run != end) problems += "end=$run"
      if (computer.ran() != 1) problems += "ran ${computer.ran()} times"
      problems += withContext(Dispatchers.IO) { computer.wrongStart() }
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: NotTheStandIn) {
      throw e
    }
    catch (e: Exception) {
      problems += "${e.javaClass.simpleName}: ${e.message}"
    }
    finally {
      withContext(NonCancellable) { close() }
    }
    if (problems.isNotEmpty()) wrong++
    say("$name: " + if (problems.isEmpty()) "ok" else problems.joinToString("; "))
  }

  suspend fun cleared() {
    withContext(ANY_EDT) { Disposer.dispose(computer.installs) }
    scope.cancel()
    withContext(Dispatchers.IO) { dir.toFile().deleteRecursively() }
  }

  val installed = InstallRun.Installed(VERSION, tooOld = false, on = true, exit = 0)
  val refused = withContext(ANY_EDT) { service.standIn(computer.installs) }
  if (refused != null) {
    withContext(NonCancellable) { cleared() }
    return "refused, nothing was opened or pressed: $refused"
  }
  try {
    step("run by the keyboard", FakeInstall("succeeds", leaves = true, exit = 0, seconds = 12), installed) {
      val window = opened()
      val before = picture("ways")
      // Six rows and the buttons.
      val cutBefore = cut(180)
      run(window)
      waitFor("the terminal is in the window") { holdsTerminal() }
      waitFor("the words of the command are in the terminal") { "This is a fake installer" in words() }
      val running = pictures("runs")
      val cutRunning = cut(WITH_FOOT)
      ended()
      delay(700)
      say("pictures: $before $running ${pictures("installed")}")
      listOfNotNull(cutBefore, cutRunning, cut(WITH_FOOT), "no last words in the terminal".takeIf { "Installed $VERSION" !in words() }, "the program was started".takeIf { !computer.onlyAsked() })
    }
    step("ends with 1", FakeInstall("fails", leaves = false, exit = 1, seconds = 1), InstallRun.NotThere(1)) {
      run(opened())
      ended()
      delay(700)
      say("pictures: ${pictures("failed")}")
      listOfNotNull(cut(WITH_FOOT))
    }
    step("ends with 0 and leaves nothing", FakeInstall("leaves-nothing", leaves = false, exit = 0, seconds = 1), InstallRun.NotThere(0)) {
      run(opened())
      ended()
      delay(700)
      say("pictures: ${pictures("notfound")}")
      listOfNotNull(cut(WITH_FOOT))
    }
    step("closed while it runs, then Open terminal", FakeInstall("closed", leaves = true, exit = 0, seconds = 8), installed) {
      run(opened())
      waitFor("the terminal is in the window") { holdsTerminal() }
      delay(800)
      close()
      delay(500)
      val hidden = computer.install()?.run
      withContext(ANY_EDT) { openInstall(project, null, AGENT, last = true) }
      waitFor("the terminal is in the new window") { holdsTerminal() }
      delay(800)
      val again = computer.install()?.run
      listOfNotNull(
        "after the close: $hidden".takeIf { hidden != InstallRun.Running(terminalShown = false) }, "after Open terminal: $again".takeIf { again != InstallRun.Running(terminalShown = true) },
        "the words are gone".takeIf { "This is a fake installer" !in words() },
      )
    }
    step("Esc right after Run", FakeInstall("esc", leaves = true, exit = 0, seconds = 3), installed) {
      val first = opened()
      run(first, esc = true)
      waitFor("a window with the terminal is there") { holdsTerminal() }
      listOfNotNull("the first window stayed".takeIf { window() === first })
    }
  }
  catch (e: NotTheStandIn) {
    return "stopped: ${e.message}"
  }
  finally {
    withContext(NonCancellable) {
      // First the window, then the stand-in: a window that opens again on the way is of the stand-in too.
      try {
        close()
      }
      finally {
        withContext(ANY_EDT) { service.standInEnds() }
        cleared()
      }
    }
  }
  return "wrong=$wrong steps=5 folderGone=${!Files.exists(dir)}; fake installers only, no maker's command, no agent got a message"
}
