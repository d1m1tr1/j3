package j3.settings

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import j3.agents.AGENT_GATE
import j3.agents.AgentGate
import j3.agents.AgentProgramFinder
import j3.agents.AgentPrograms
import j3.agents.Begun
import j3.agents.InstallOffer
import j3.agents.InstalledProgram
import j3.agents.LoginPath
import j3.agents.MAKER_COMMANDS
import j3.agents.MakerCommand
import j3.agents.ProgramChange
import j3.agents.UpdatePhase
import j3.agents.accepted
import j3.agents.agentEnv
import j3.agents.gateId
import j3.agents.installOffer
import j3.agents.minimumOf
import j3.agents.toolsHere
import j3.agents.waysFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext

/*
 * The installs of agents by their makers' commands (spec 2026-12-23, "Install"). j3 runs the command that was shown, once,
 * in a terminal that the user sees. Whether the agent is there afterwards is judged by its program, never by the exit code.
 */

private val LOG = com.intellij.openapi.diagnostic.logger<AgentInstallsService>()

/** Where an install stands. */
sealed interface InstallRun {
  data class Running(val terminalShown: Boolean) : InstallRun

  /** j3 cannot see its process. */
  data class Unseen(val terminalShown: Boolean) : InstallRun

  /**
   * The program is there. [exit] null: not known. [tookPlaceOf]: a path that the user had located and that was gone.
   * [ran] false: it was there already, and nothing was run.
   */
  data class Installed(val version: String?, val tooOld: Boolean, val on: Boolean, val exit: Int?, val tookPlaceOf: String? = null, val ran: Boolean = true) : InstallRun

  data class NotThere(val exit: Int?) : InstallRun
}

/** Whether the command of [run] can still run. */
val InstallRun.isOpen: Boolean get() = this is InstallRun.Running || this is InstallRun.Unseen

/**
 * An install of an agent with its [number]: each is another one, also with the same end. [command]: what ran; null when nothing
 * did. [program]: what was there after it.
 */
data class InstallOf(val number: Long, val run: InstallRun, val command: MakerCommand? = null, val program: InstalledProgram? = null)

/** What the window showed when `Run` could be pressed. It is made for one press and is used up by it. Another way picked makes a new one, and [void]s the old one. */
class ShownCommand(val agentId: String, val command: MakerCommand) {
  private val used = AtomicBoolean()

  /** True once. */
  internal fun use(): Boolean = used.compareAndSet(false, true)

  fun void() { used.set(true) }
}

enum class InstallStart {
  STARTED, THERE_ALREADY,

  /** A thread or a request uses the agent, or a check of it did not end. */
  IN_USE,

  /** An update or an install of it runs. */
  CHANGING,

  NOT_OFFERED,

  /** The terminal could not be made. Nothing ran. */
  NO_TERMINAL,
}

/** `<the user's login shell> -l -c <command>`: the command is one argument, unchanged. */
fun installArgv(shell: String, command: MakerCommand): List<String> = listOf(shell, "-l", "-c", command.command)

/** The shell of an install: `SHELL` of [env] when it is a whole path of a program, else zsh on a Mac and sh elsewhere. */
internal fun installShell(env: Map<String, String>, mac: Boolean = System.getProperty("os.name").orEmpty().startsWith("Mac", ignoreCase = true)): String {
  fun runs(path: String) = path.startsWith("/") && try { Path.of(path).let { Files.isRegularFile(it) && Files.isExecutable(it) } } catch (_: java.nio.file.InvalidPathException) { false }
  return env["SHELL"]?.takeIf(::runs) ?: if (mac) "/bin/zsh" else "/bin/sh"
}

/** What a terminal starts for [command]: the user's shell with it, and on [windows] what the maker wrote it for. */
internal fun installStart(env: Map<String, String>, command: MakerCommand, windows: Boolean = j3.agents.ON_WINDOWS): List<String> =
  if (windows) j3.agents.windowsInstallArgv(command, env) else installArgv(installShell(env), command)

/** What an install asks of j3 and of this computer. A test gives its own of each: then nothing of the user's is looked at or run. */
internal class InstallWorld(
  val env: () -> Map<String, String>, val home: String, val finder: () -> AgentProgramFinder,
  /** Asks the login shell for its PATH once more. */
  val askShell: suspend () -> Unit,
  val gate: AgentGate,
  /** How many threads of an agent work. */
  val working: (String) -> Int,
  val located: (String) -> String?,
  /** Takes the located path of an agent out of the settings, when it is still that one. */
  val dropLocated: (String, String) -> Unit,
  /** The user turned the agent off. */
  val hidden: (String) -> Boolean,
  /** The agent can be another one now: rows, lines and newest versions are looked at again. */
  val changed: (String) -> Unit,
  val launch: (Project?, SignInStart, CommandWatch) -> CommandTerminal,
  /** Where windows and terminals live. */
  val ui: CoroutineContext,
  val commands: () -> Map<String, List<MakerCommand>> = { MAKER_COMMANDS },
)

/** The installs of the app, by agent. */
internal class AgentInstalls(private val scope: CoroutineScope, private val world: InstallWorld) : Disposable {
  private val _runs = MutableStateFlow<Map<String, InstallOf>>(emptyMap())

  /** By agent id: its last install in this run of j3. */
  val runs: StateFlow<Map<String, InstallOf>> = _runs

  private class Kept(val number: Long, val terminal: CommandTerminal, val run: ProgramRun<Looked>)

  private val kept = java.util.concurrent.ConcurrentHashMap<String, Kept>()
  private val numbers = AtomicLong()

  /** What a look at an agent's program found. */
  private data class Looked(val program: InstalledProgram?, val version: String?, val tookPlaceOf: String?)

  init {
    scope.launch {
      // What the gate knows: whether the process of the install is seen.
      world.gate.changing.collect { changing ->
        _runs.update { now ->
          now.mapValues { (id, each) ->
            val unseen = changing[gateId(id)]?.takeIf { it.change == ProgramChange.INSTALL }?.phase == UpdatePhase.UNSEEN
            when (val run = each.run) {
              is InstallRun.Running -> if (unseen) each.copy(run = InstallRun.Unseen(run.terminalShown)) else each
              is InstallRun.Unseen -> if (unseen) each else each.copy(run = InstallRun.Running(run.terminalShown))
              is InstallRun.Installed, is InstallRun.NotThere -> each
            }
          }
        }
      }
    }
  }

  /**
   * What can be offered for [agentId] on this computer now. Starts nothing but `node --version`. The login shell is asked for its
   * PATH once more [again], and before it is said that no way can be run: a tool can have been installed since j3 started.
   */
  suspend fun offer(agentId: String, again: Boolean = false): InstallOffer {
    if (again) world.askShell()
    val offer = installOffer(agentId, toolsHere(world.env()), world.commands())
    if (again || offer !is InstallOffer.ToolsMissing) return offer
    world.askShell()
    return installOffer(agentId, toolsHere(world.env()), world.commands())
  }

  /**
   * Runs the command of [shown] and no other, once, when this computer can still run it. [show] opens the window with the
   * terminal. With the gate of the agent closed j3 looks for the program once more: when it is there by now, nothing runs.
   * A press that was taken goes on when whoever asked goes away.
   */
  suspend fun start(project: Project?, shown: ShownCommand, show: (CommandTerminal) -> Unit): InstallStart {
    if (!shown.use()) return InstallStart.NOT_OFFERED
    return scope.async { startNow(project, shown, show) }.await()
  }

  private suspend fun startNow(project: Project?, shown: ShownCommand, show: (CommandTerminal) -> Unit): InstallStart {
    val id = shown.agentId
    val hold = when (val begun = world.gate.begin(ProgramChange.INSTALL, gateId(id)) { world.working(id) }) {
      is Begun.Yes -> begun.hold
      Begun.Held -> return if (gateId(id) in world.gate.changing.value) InstallStart.CHANGING else InstallStart.IN_USE
      Begun.Busy -> return InstallStart.IN_USE
    }
    var runs = false
    try {
      val there = hold.read { look(id) }
      if (there.program != null) {
        note(id, numbers.incrementAndGet(), installed(id, there, exit = null, ran = false), program = there.program)
        return InstallStart.THERE_ALREADY
      }
      // What the look itself started has ended too.
      if (!hold.isQuiet()) return InstallStart.IN_USE
      // The look asked the login shell again: the command gets the PATH of now, and has to be one that this can run.
      val env = world.env()
      if (!offered(shown, env)) return InstallStart.NOT_OFFERED
      return withContext(NonCancellable + world.ui) {
        val terminal = try {
          prepared(project, shown, env, hold)
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          LOG.warn("j3: the terminal of an install was not made (${e.javaClass.simpleName})")
          return@withContext InstallStart.NO_TERMINAL
        }
        // From here the end of the command opens the gate, or its terminal that did not open.
        runs = true
        terminal.begin { show(terminal) }
        InstallStart.STARTED
      }
    }
    finally {
      if (!runs) {
        hold.end()
        // The look can have found another program, or none where one was.
        world.changed(id)
      }
    }
  }

  private suspend fun offered(shown: ShownCommand, env: Map<String, String>): Boolean = shown.command in waysFor(shown.agentId, toolsHere(env), world.commands()).offered

  /** The terminal for the command, which has not begun. Its end opens the gate that [hold] keeps closed. In [InstallWorld.ui]. */
  private fun prepared(project: Project?, shown: ShownCommand, env: Map<String, String>, hold: AgentGate.UpdateHold): CommandTerminal {
    val id = shown.agentId
    val number = numbers.incrementAndGet()
    val run = ProgramRun(scope, hold, look = { lookAfter(id) }) { end, found ->
      val exit = (end as? CommandEnd.Exit)?.code
      // Another install of it has begun since: this one is of the past.
      if (kept[id]?.number == number) {
        note(id, number, if (found?.program != null) installed(id, found, exit, ran = true) else InstallRun.NotThere(exit), shown.command, found?.program)
        world.changed(id)
      }
    }
    val watch = CommandWatch(sees = run::sees) { run.ends(it) }
    val terminal = world.launch(project, SignInStart(installStart(env, shown.command), env, world.home), watch)
    Disposer.register(this, terminal)
    kept.put(id, Kept(number, terminal, run))?.let { Disposer.dispose(it.terminal) }
    note(id, number, InstallRun.Running(terminalShown = true), shown.command)
    return terminal
  }

  private fun note(agentId: String, number: Long, run: InstallRun, command: MakerCommand? = null, program: InstalledProgram? = null) =
    _runs.update { it + (agentId to InstallOf(number, run, command, program)) }

  private fun installed(agentId: String, found: Looked, exit: Int?, ran: Boolean): InstallRun =
    InstallRun.Installed(found.version, !accepted(found.version, minimumOf(agentId)), !world.hidden(agentId), exit, found.tookPlaceOf, ran)

  /** The program of [agentId] after its command ended: a folder can be new on the login shell's PATH. */
  private suspend fun lookAfter(agentId: String): Looked {
    world.askShell()
    return look(agentId)
  }

  /** Looks for the program of [agentId]. A located path that is gone gives way to a program that is there. */
  private suspend fun look(agentId: String): Looked {
    val finder = world.finder()
    val found = finder.afterInstall(agentId)
    val gone = found.gone ?: return Looked(found.program, found.version, null)
    // The located one can be back by now: then it stays the agent's, whatever else is there.
    val back = programProblem(gone) == null
    if (!back && found.program == null) return Looked(null, null, null)
    if (!back) world.dropLocated(agentId, gone)
    // Now the program on the PATH is the agent's, unless the user located another one meanwhile.
    val (now, version) = finder.installed(agentId)
    return Looked((now as? j3.agents.ProgramFound.There)?.program, version, gone.takeIf { world.located(agentId) == null })
  }

  /** The terminal of the last install of [agentId]; null when there was none. */
  fun terminal(agentId: String): CommandTerminal? = kept[agentId]?.terminal

  /** Whether a window shows the terminal of [agentId]'s install. */
  fun shown(agentId: String, shown: Boolean) {
    _runs.update { now ->
      val each = now[agentId] ?: return@update now
      when (each.run) {
        is InstallRun.Running -> now + (agentId to each.copy(run = InstallRun.Running(shown)))
        is InstallRun.Unseen -> now + (agentId to each.copy(run = InstallRun.Unseen(shown)))
        is InstallRun.Installed, is InstallRun.NotThere -> now
      }
    }
  }

  /** `It has ended`: the user saw in the terminal that the command is over. */
  fun saidEnded(agentId: String) {
    kept[agentId]?.run?.saidEnded()
  }

  override fun dispose() {
    kept.clear()
  }
}

/** The app's [AgentInstalls]. */
@Service(Service.Level.APP)
class AgentInstallsService(scope: CoroutineScope) : Disposable {
  private val own = AgentInstalls(scope, InstallWorld(
    env = { agentEnv() }, home = System.getProperty("user.home"), finder = { AgentPrograms.finder }, askShell = { LoginPath.askAgain() }, gate = AGENT_GATE,
    working = { workingByAgent()[it] ?: 0 },
    located = { programOf(J3SettingsService.getInstance().values.value.agentPrograms, it) },
    dropLocated = { id, path ->
      J3SettingsService.getInstance().change { if (programOf(it.agentPrograms, id) == path) it.copy(agentPrograms = withProgramOf(it.agentPrograms, id, null)) else it }
    },
    hidden = { it in J3SettingsService.getInstance().values.value.hiddenAgents },
    changed = { id ->
      AgentStatesService.getInstance().lookAnew(id)
      scope.launch { j3.sessions.ThreadSessions.getInstance().programChanged(id) }
      AgentVersionsService.getInstance().lookAfterUpdate(AgentStatesService.getInstance().states, id)
    },
    launch = { project, start, watch ->
      quietTerminalStarts()
      ProgramTerminal(project, start, watch)
    },
    ui = Dispatchers.EDT + ModalityState.any().asContextElement(),
  )).also { Disposer.register(this, it) }

  /** For a dev run only: installs of fake programs, for the windows that open while it is set. */
  @Volatile private var standIn: AgentInstalls? = null

  /**
   * For a dev run only: [fake] takes the place of the user's installs, for the windows that open from now on. Gives why it cannot,
   * and then nothing changed. In one step on the UI thread, where every window Install opens.
   */
  internal fun standIn(fake: AgentInstalls): String? {
    val why = if (standIn != null) "another stand-in is there" else standInRefused(openInstallWindows(), own.runs.value.keys, AGENT_GATE.aboutToChange())
    if (why == null) standIn = fake
    return why
  }

  /** The end of [fake], when it is there: its windows close, and the user's installs are back. In one step on the UI thread, so that no window is left with it. */
  internal fun standInEnds(fake: AgentInstalls) {
    if (standIn !== fake) return
    closeInstallWindows(fake)
    standIn = null
  }

  internal val installs: AgentInstalls get() = standIn ?: own

  /** By agent id: its last install in this run of j3. */
  val runs: StateFlow<Map<String, InstallOf>> get() = installs.runs

  override fun dispose() {}

  companion object {
    fun getInstance(): AgentInstallsService = service()
  }
}

/** Why no stand-in may take the place of the user's installs: a window of theirs is open, or an install or an update of theirs is there. Null when none is. */
internal fun standInRefused(windows: Set<String>, installs: Set<String>, changing: Set<String>): String? = when {
  windows.isNotEmpty() -> "a window Install is open: ${windows.sorted()}"
  installs.isNotEmpty() -> "an install is there: ${installs.sorted()}"
  changing.isNotEmpty() -> "a program is changing: ${changing.sorted()}"
  else -> null
}
