package j3.repos

import j3.git.GitUnavailable
import j3.git.lastLines
import j3.git.runProcess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the thread tab says when a submodule of the thread's worktree is not initialised; null when each one is. */
fun submoduleNote(states: Collection<SubmoduleState>): String? =
  if (states.any { it.status == SubmoduleStatus.NOT_INITIALISED }) "submodules not initialised in this worktree" else null

/** Where the initialising of the submodules of one thread is. */
sealed interface InitState {
  data object Idle : InitState
  data object Running : InitState
  data class Failed(val reason: String) : InitState
}

/**
 * The line of the thread tab about submodules: [note], one button with its [tooltip], and a [problem] of the last
 * run. While a run goes on ([running]) the button stops it.
 */
data class SubmoduleLine(val note: String, val button: String, val tooltip: String, val running: Boolean, val problem: String?)

/**
 * The line for a thread whose worktree has the repositories [repos]; null [repos] are not read yet. There is no
 * line for a thread that works in the project folder ([worktree] is false): j3 initialises only in a worktree
 * that it made. There is none when every submodule is initialised.
 */
fun submoduleLine(repos: List<Repo>?, worktree: Boolean, state: InitState): SubmoduleLine? {
  if (repos == null || !worktree) return null
  // The submodules of the worktree itself: the command does not go into a submodule of a submodule.
  val top = repos.firstOrNull()?.root
  val states = repos.filter { it.kind == RepoKind.SUBMODULE && it.parent == top }.map { SubmoduleState(if (it.initialised) SubmoduleStatus.OK else SubmoduleStatus.NOT_INITIALISED, "") }
  val note = submoduleNote(states) ?: return null
  if (state is InitState.Running) return SubmoduleLine("Initialising submodules…", "Stop", "Stop git submodule update", running = true, problem = null)
  return SubmoduleLine(note, "Initialise", "Runs git submodule update --init in this worktree", running = false, problem = (state as? InitState.Failed)?.reason)
}

/**
 * The command behind Initialise. It takes the commits that the repository records. It does not follow a branch of
 * a remote, forces nothing, and does not go into the submodules of submodules. Nothing after `--` names a path:
 * every submodule of the worktree is meant.
 */
val INIT_COMMAND: List<String> = listOf("git", "submodule", "update", "--init", "--")

private const val INIT_TIMEOUT_SECONDS = 600L

/** Why the submodules were not initialised, in words. [output] is what git printed: its last lines are shown as j3 shows any line of git. */
fun initFailure(output: String, timedOut: Boolean, stopped: Boolean): String {
  if (stopped) return "Stopped. Some submodules may be initialised."
  if (timedOut) return "git submodule update did not finish in 10 minutes and was stopped."
  val last = lastLines(output)
  return if (last.isEmpty()) "The submodules were not initialised. git said nothing." else "The submodules were not initialised. git said:\n" + last.joinToString("\n")
}

/**
 * Runs [INIT_COMMAND] in [folder], the worktree of a thread, with the user's own git and its settings: git fetches
 * the submodules as the user's git does, and j3 handles no credentials. git asks nothing on a terminal. Null when
 * it went through, else why not. An interruption of the calling thread stops it.
 */
internal fun initSubmodules(folder: String, environment: Map<String, String> = emptyMap(), timeoutSeconds: Long = INIT_TIMEOUT_SECONDS): String? {
  val run = try {
    runProcess(folder, INIT_COMMAND, timeoutSeconds, mapOf("GIT_TERMINAL_PROMPT" to "0", "LANGUAGE" to "en") + environment, gentleStopMs = 3_000)
  }
  catch (_: InterruptedException) {
    Thread.interrupted()
    return initFailure("", timedOut = false, stopped = true)
  }
  catch (_: GitUnavailable) {
    return "git was not found."
  }
  if (run.ok) return null
  return initFailure(run.output + "\n" + run.errors, timedOut = run.errors.endsWith("did not finish within $timeoutSeconds seconds."), stopped = false)
}

/** What [SubmoduleInits.start] answers when a run of the thread goes on: nothing was started. */
const val ALREADY_RUNNING = "The submodules of this thread are being initialised."

/** The initialising of submodules, one run per thread at a time. [run] runs git in a folder and gives null, or why it failed: [start] is not for the UI thread. */
class SubmoduleInits(private val run: (folder: String) -> String?) {
  private val runners = HashMap<String, Thread>()
  private val _states = MutableStateFlow<Map<String, InitState>>(emptyMap())

  /** The state of each thread that has one. */
  val states: StateFlow<Map<String, InitState>> = _states

  fun stateOf(threadId: String): InitState = _states.value[threadId] ?: InitState.Idle

  private fun set(threadId: String, state: InitState) {
    _states.value = if (state == InitState.Idle) _states.value - threadId else _states.value + (threadId to state)
  }

  /** Initialises for the thread and gives null, or why it failed. Nothing runs while a run of the thread goes on: the answer then says so. */
  fun start(threadId: String, folder: String, run: (folder: String) -> String? = this.run): String? {
    synchronized(this) {
      if (stateOf(threadId) is InitState.Running) return ALREADY_RUNNING
      runners[threadId] = Thread.currentThread()
      set(threadId, InitState.Running)
    }
    val problem = try {
      run(folder)
    }
    catch (e: Exception) {
      // What went wrong inside is not shown: it can hold an address with a secret in it.
      "git submodule update did not finish."
    }
    synchronized(this) {
      runners.remove(threadId)
      // A Stop that came after the end is not left for whatever this thread does next.
      Thread.interrupted()
      set(threadId, if (problem == null) InitState.Idle else InitState.Failed(problem))
    }
    return problem
  }

  /** Stops the run of the thread: git and what it started are ended. */
  fun stop(threadId: String) = synchronized(this) { runners[threadId]?.interrupt() }

  /** Forgets every thread that [keep] does not accept and that has no run going. */
  fun retain(keep: (String) -> Boolean) = synchronized(this) {
    for (threadId in ArrayList(_states.value.keys)) if (!keep(threadId) && stateOf(threadId) !is InitState.Running) set(threadId, InitState.Idle)
  }
}
