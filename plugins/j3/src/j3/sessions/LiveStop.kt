package j3.sessions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/** How long Stop waits for the agent before it ends a command's processes itself, in milliseconds (#79 Ruling 4). */
const val STOP_TERM_MS = 5_000L

/** How long after SIGTERM Stop sends SIGKILL, in milliseconds. */
const val STOP_KILL_MS = 3_000L

/** How long after SIGKILL Stop looks whether the processes are gone, in milliseconds. */
const val STOP_LOOK_MS = 500L

/** The most characters of a command in the stop message. */
private const val STOP_COMMAND_MAX = 200

/**
 * The message that Stop sends for [entries], as if the user typed it: one line each, in order. A command:
 * `Stop the background command <id>: <command>`; a subagent: `Stop the background agent <id>: <description>`. The
 * command is its first line that is not blank, cut at 200 characters with `…`.
 */
fun stopMessageOf(entries: List<LiveEntry>): String = entries.joinToString("\n") { e ->
  val line = e.label.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
  val command = if (line.length > STOP_COMMAND_MAX) line.take(STOP_COMMAND_MAX - 1) + "…" else line
  val what = if (e.kind == LiveKind.SUBAGENT) "agent" else "command"
  val id = if (e.provider == LiveProvider.CODEX) e.taskId.substringAfter(':') else e.taskId
  "Stop the background $what $id: $command"
}

/**
 * Stop of live work (#79 Ruling 4, Call 7). One press makes one attempt (a new id) for the entries that run and do
 * not stop already:
 * 1. they are reserved ([reserve]: STOPPING, under the session's lock);
 * 2. with an agent, one message asks it to stop them all ([ask]); a message that is not taken rolls them back;
 * 3. after [termMs] (at once with no agent) each entry still stopping, with a kept identity, gets SIGTERM on its root
 *    and the members retained under it ([signalMember]: never the agent, j3, their ancestors, pid 1, another
 *    user's process or one that is not the root's);
 * 4. [killMs] later SIGKILL goes to those members that still live, also when the entry already reads stopped;
 * 5. [lookMs] later: a root that is gone with its members ends the entry ([gone]: stopped by the last signal); one
 *    that still lives goes back to Running with [StopFailure.OUTLIVED]; an entry with no authority that still runs
 *    goes back with [StopFailure.NO_AUTHORITY], or [StopFailure.AGENT_DID_NOT_END] for a subagent or a Codex command.
 * Each step reads the current attempt first: a stale step does nothing. The agent's exit does not cancel an attempt.
 * The waits are steps of a stop the user asked for; none of them ends an entry by itself.
 */
class LiveStop(
  private val scope: CoroutineScope,
  private val table: ProcessTable,
  private val entries: () -> List<LiveEntry>,
  /** Reserves the entries [keys] for the attempt [id] under the session's lock; gives those it reserved. */
  private val reserve: (keys: Collection<String>, id: Long) -> List<LiveEntry>,
  /** Sends one stop message for [entries]; true when the session took it. */
  private val ask: (entries: List<LiveEntry>) -> Boolean,
  private val agentAlive: () -> Boolean,
  private val agentOf: (Owner) -> ProcIdentity?,
  private val retained: (String) -> Set<ProcIdentity>,
  private val apply: (LiveSignal) -> Unit,
  /** The root of [entry] is gone after this attempt's signals, with its members: the entry ends. */
  private val gone: (entry: LiveEntry) -> Unit,
  /**
   * Held while a step sends its signals and records them, and by whoever applies a "process gone" of the same
   * entries: a root that dies of a SIGTERM is never seen gone before the SIGTERM is recorded (it ends Stopped).
   */
  private val stepLock: Any = Any(),
  internal var termMs: Long = STOP_TERM_MS,
  internal var killMs: Long = STOP_KILL_MS,
  internal var lookMs: Long = STOP_LOOK_MS,
  private val now: () -> Long = System::currentTimeMillis,
) {
  private val attempts = AtomicLong()

  /** One press of Stop on [keys]. The id of the attempt; null when nothing could be stopped. */
  fun press(keys: Collection<String>): Long? {
    val id = attempts.incrementAndGet()
    val reserved = reserve(keys, id)
    if (reserved.isEmpty()) return null
    scope.launch { run(id, reserved) }
    return id
  }

  /** The entries of [reserved] that this attempt still holds: STOPPING, with its id. */
  private fun held(id: Long, reserved: List<LiveEntry>): List<LiveEntry> {
    val keys = reserved.mapTo(HashSet()) { it.key }
    return entries().filter { it.key in keys && it.state == LiveState.STOPPING && it.stop?.id == id }
  }

  private suspend fun run(id: Long, reserved: List<LiveEntry>) {
    if (agentAlive()) {
      if (!ask(reserved)) {
        for (e in reserved) apply(LiveSignal.StopWithdrawn(e.key, e.owner, id))
        return
      }
      delay(termMs)
    }
    val members = HashMap<String, Set<ProcIdentity>>()
    for (e in held(id, reserved)) {
      val root = e.identity ?: continue
      val forbidden = forbiddenPids(table, agentOf(e.owner))
      val set = retainedMembers(table, root, retained(e.key) + root, forbidden)
      members[e.key] = set
      synchronized(stepLock) {
        var sent = false
        for (member in set) if (signalMember(table, member, root, set, forbidden, force = false) == SignalResult.SENT) sent = true
        if (sent) apply(LiveSignal.StopStepDone(e.key, e.owner, id, StopStep.TERM, now()))
      }
    }
    delay(killMs)
    for ((key, set) in members) {
      val e = entries().firstOrNull { it.key == key } ?: continue
      // A newer attempt took a running entry: its own steps go on. An entry that ended keeps this attempt's members.
      if (e.state.live && e.stop?.id != id) continue
      val root = e.identity ?: continue
      val forbidden = forbiddenPids(table, agentOf(e.owner))
      synchronized(stepLock) {
        var sent = false
        for (member in set) if (freshHandle(table, member) != null && signalMember(table, member, root, set, forbidden, force = true) == SignalResult.SENT) sent = true
        if (sent && e.state == LiveState.STOPPING) apply(LiveSignal.StopStepDone(e.key, e.owner, id, StopStep.KILL, now()))
      }
    }
    delay(lookMs)
    for (e in held(id, reserved)) {
      val set = members[e.key]
      if (e.identity != null && set != null) {
        val living = (set + e.identity).any { freshHandle(table, it) != null }
        if (living) apply(LiveSignal.StopFailed(e.key, e.owner, id, StopFailure.OUTLIVED, now())) else gone(e)
      }
      else {
        val failure = if (e.kind == LiveKind.SUBAGENT || e.provider == LiveProvider.CODEX) StopFailure.AGENT_DID_NOT_END else StopFailure.NO_AUTHORITY
        apply(LiveSignal.StopFailed(e.key, e.owner, id, failure, now()))
      }
    }
  }
}
