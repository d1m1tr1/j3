package j3.settings

import j3.agents.AgentGate
import j3.agents.compareVersions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/*
 * One run of a command that changes the program of an agent, in a terminal (spec 2026-12-23, "The end of an update"). No
 * window is known here: that is what the tests need.
 */

/** How the command ended, as far as j3 can tell. */
internal sealed interface CommandEnd {
  /** Its process ended with [code]; null when the system did not tell it. */
  data class Exit(val code: Int?) : CommandEnd

  /** It failed before the terminal had the command. */
  data object NeverStarted : CommandEnd

  /** The user said so: j3 could not see the process. */
  data object SaidEnded : CommandEnd

  /** The exit code for the words of the end, with the version [before] and [after] it: what the user said counts as a good end when the version changed. */
  fun exit(before: String?, after: String?): Int? = when (this) {
    is Exit -> code
    NeverStarted -> null
    SaidEnded -> 0.takeIf { before != null && after != null && compareVersions(before, after).let { it != null && it != 0 } }
  }
}

/** How long the look at the program after the end may take. */
internal const val AFTER_LIMIT_MS: Long = 20_000

/**
 * A run that closed the gate with [hold]. It has one end, the first that is told ([ends]): [look] looks at the program
 * under the hold, then the gate opens, and [told] is told the end with what the look found (null: nothing in
 * [limitMs]). Whatever fails in it, the gate opens.
 */
internal class ProgramRun<T : Any>(
  private val scope: CoroutineScope, private val hold: AgentGate.UpdateHold, private val look: suspend (CommandEnd) -> T?, private val limitMs: Long = AFTER_LIMIT_MS,
  private val told: (CommandEnd, T?) -> Unit,
) {
  private var over = false
  private var unseen = false

  /** j3 cannot see the process, or [sees] it again. Nothing after the end. */
  @Synchronized
  fun sees(sees: Boolean) {
    if (over) return
    unseen = !sees
    if (sees) hold.seen() else hold.unseen()
  }

  /** The user says that it has ended: that counts only while j3 cannot see it, also when the press was on its way. */
  @Synchronized
  fun saidEnded(): Job? = if (unseen) ends(CommandEnd.SaidEnded) else null

  /** Null when the run had its end before. */
  @Synchronized
  fun ends(end: CommandEnd): Job? {
    if (over) return null
    over = true
    return scope.launch {
      var found: T? = null
      try {
        found = hold.read { withTimeoutOrNull(limitMs) { look(end) } }
      }
      finally {
        hold.end()
        told(end, found)
      }
    }
  }
}

/**
 * Follows the command of a terminal to its end. [ends] is told an end that j3 knows, [sees] whether it sees the process.
 * What fails before the terminal's runner has the command ([given]) never started it. After that nobody can tell
 * but the process.
 */
internal class CommandWatch(private val sees: (Boolean) -> Unit, private val ends: (CommandEnd) -> Unit) {
  // Guarded by this: a process that was found once stays found, whatever a timer or a window says after it.
  private var given = false
  private var found = false

  /** Called right before the runner gets the command. */
  @Synchronized
  fun given() { given = true }

  @Synchronized
  private fun unseen() { if (!found) sees(false) }

  /** Runs [open], which shows the terminal. The failure of it, null for none. */
  fun opens(open: () -> Unit): Exception? = try {
    open()
    null
  }
  catch (e: Exception) {
    if (synchronized(this) { given }) unseen() else ends(CommandEnd.NeverStarted)
    e
  }

  /** The terminal has a connector, with the [process] of the command when it tells one. */
  fun connected(process: Process?) {
    if (process == null) return unseen()
    synchronized(this) {
      found = true
      sees(true)
    }
    process.onExit().whenComplete { gone, _ -> ends(CommandEnd.Exit(runCatching { gone?.exitValue() }.getOrNull())) }
  }

  /** The time that a terminal has to show its process is over. */
  fun late() = unseen()
}
