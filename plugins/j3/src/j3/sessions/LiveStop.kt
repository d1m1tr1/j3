package j3.sessions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/** How long Stop waits for the agent, from when the agent has its message, before it ends a command's processes itself, in milliseconds (#79 Ruling 4). */
const val STOP_TERM_MS = 5_000L

/** How long after SIGTERM Stop sends SIGKILL, in milliseconds. */
const val STOP_KILL_MS = 3_000L

/** How long after SIGKILL Stop looks whether the processes are gone, in milliseconds. */
const val STOP_LOOK_MS = 500L

/** How often Stop looks whether the agent still lives while the agent does not have its message yet, in milliseconds. */
private const val STOP_ASK_LOOK_MS = 200L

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

private val STOP_MESSAGE = Regex("(Stop the background (command|agent) \\S+: .*(\\n|$))+")

/** Whether [text] is a message that Stop sent ([stopMessageOf]): its turn is no reply of the user's. */
internal fun isStopMessage(text: String): Boolean = STOP_MESSAGE.matches(text)

/**
 * Stop of live work (#79 Ruling 4, Call 7). One press makes one attempt (a new id) for the entries that run and do
 * not stop already:
 * 1. they are reserved ([reserve]: STOPPING, under the session's lock);
 * 2. with an agent, one message asks it to stop them all ([ask]); a message that is not taken rolls them back;
 *    so does one that is dropped while its agent lives. An agent that exits before it has the message is not waited
 *    for: the stop is made again, now direct (#80);
 * 3. [termMs] after the agent has the message (at once with no agent) each entry still stopping, with a kept identity, gets SIGTERM on its root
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
  /**
   * Sends one stop message for [entries]; true when the session took it. [given] runs when it goes to the agent, and
   * [dropped] when it is dropped before that.
   */
  private val ask: (entries: List<LiveEntry>, given: () -> Unit, dropped: () -> Unit) -> Boolean,
  /** Whether the agent of the connection [Owner] is connected and lives: only that agent knows its tasks. */
  private val agentAlive: (Owner) -> Boolean,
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
  /** [reserve] for [pressDirect]: whoever started the entries, nobody is asked, and a command with no kept identity is not reserved. */
  private val reserveDirect: (keys: Collection<String>, id: Long) -> List<LiveEntry> = { _, _ -> emptyList() },
) {
  private val attempts = AtomicLong()

  /** One press of Stop on [keys]. The id of the attempt; null when nothing could be stopped. */
  fun press(keys: Collection<String>): Long? {
    val id = attempts.incrementAndGet()
    val reserved = reserve(keys, id)
    if (reserved.isEmpty()) return null
    launched(id, reserved)
    return id
  }

  /**
   * Stops [keys] with no word to any agent, for a change of agent that the user confirmed: each command that j3 has the
   * identity of gets SIGTERM at once and SIGKILL [killMs] later, by the steps and the checks of [press]. A subagent
   * gets no signal: it ends with its agent, and reads stopped. An entry that is stopping already keeps its own
   * attempt, unless that one only asked the agent. Gives every attempt whose steps are not over, also of an
   * entry that has its end: a child of its command can still get its SIGKILL.
   */
  fun pressDirect(keys: Collection<String>): List<Job> {
    val id = attempts.incrementAndGet()
    val reserved = if (keys.isEmpty()) emptyList() else reserveDirect(keys, id)
    if (reserved.isNotEmpty()) launched(id, reserved)
    // One that this press took over sent no signal, and has nothing left to do.
    val holding = entries().filter { it.state == LiveState.STOPPING }.mapNotNullTo(HashSet()) { it.stop?.id }
    return running.filter { (attempt, _) -> attempt in holding || attempt in signalled }.values.toList()
  }

  /** The attempts whose steps are not over, by id. */
  private val running = java.util.concurrent.ConcurrentHashMap<Long, Job>()

  /** The attempts of [running] that sent a signal: their SIGKILL can still come, whatever their entry reads. */
  private val signalled: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  private fun launched(id: Long, reserved: List<LiveEntry>) {
    val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { run(id, reserved) }
    running[id] = job
    job.invokeOnCompletion {
      running -= id
      signalled -= id
    }
    job.start()
  }

  /** The entry [key] now, when this attempt [id] still holds it: STOPPING with its id. To be read under [stepLock]. */
  private fun heldNow(key: String, id: Long): LiveEntry? = entries().firstOrNull { it.key == key && it.state == LiveState.STOPPING && it.stop?.id == id }

  /** What a step of this attempt knows of one entry: its owner, its root, and the members it found under the root. */
  private class Target(val key: String, val owner: Owner, val root: ProcIdentity, var members: Set<ProcIdentity>, var sent: Boolean = false)

  /** Whether [id] may still live: the same start, or a start that the system does not give now. */
  private fun mayLive(id: ProcIdentity): Boolean = table.of(id.pid)?.takeIf { it.alive() }?.let { it.start == null || it.start == id.start } == true

  /** What became of a stop's message: the agent has it, it was dropped while the agent lives, or the agent exited first. */
  private enum class Asked { GIVEN, DROPPED, NO_AGENT }

  /** Waits until the message of a stop is [given] (true) or dropped (false), or its agent [owner] is gone. No limit of time: until then nobody was asked. */
  private suspend fun awaitGiven(given: CompletableDeferred<Boolean>, owner: Owner): Asked {
    while (true) {
      val answer = withTimeoutOrNull(STOP_ASK_LOOK_MS) { given.await() }
      if (answer == true) return Asked.GIVEN
      if (!agentAlive(owner)) return Asked.NO_AGENT
      if (answer == false) return Asked.DROPPED
    }
  }

  private suspend fun run(id: Long, reserved: List<LiveEntry>) {
    // As the reservation decided, which the notice says: the entries of the agent that is asked are asked; the others
    // (a restored command, one of an earlier connection) are stopped directly.
    val toAsk = synchronized(stepLock) { reserved.filter { r -> heldNow(r.key, id)?.stop?.asked == true } }
    var reserved = reserved
    if (toAsk.isNotEmpty()) {
      val withdraw = { for (e in toAsk) apply(LiveSignal.StopWithdrawn(e.key, e.owner, id)) }
      // Those that are asked have one owner: the connection of the press.
      val given = CompletableDeferred<Boolean>()
      val asked = when {
        !agentAlive(toAsk.first().owner) -> Asked.NO_AGENT
        !ask(toAsk, { given.complete(true) }, { given.complete(false) }) -> Asked.DROPPED
        else -> awaitGiven(given, toAsk.first().owner)
      }
      when (asked) {
        Asked.GIVEN -> delay(termMs)
        // The agent exited since the press: nobody to ask. The attempt is let go and made again, now direct (Call 7).
        Asked.NO_AGENT -> {
          for (e in reserved) apply(LiveSignal.StopWithdrawn(e.key, e.owner, id))
          press(reserved.map { it.key })
          return
        }
        // A message that is dropped before the agent has it rolls the asked entries back; the direct ones go on.
        Asked.DROPPED -> {
          withdraw()
          reserved = reserved.filter { r -> toAsk.none { it.key == r.key } }
          if (reserved.isEmpty()) return
        }
      }
    }
    val targets = ArrayList<Target>()
    for (r in reserved) {
      val forbidden = forbiddenPids(table, agentOf(r.owner))
      synchronized(stepLock) {
        // Read again under the lock: an end that came meanwhile, or a newer attempt, sends nothing.
        val e = heldNow(r.key, id) ?: return@synchronized
        val root = e.identity ?: return@synchronized
        val set = retainedMembers(table, root, retained(e.key) + root, forbidden)
        val t = Target(e.key, e.owner, root, set)
        targets += t
        for (member in set) if (signalMember(table, member, root, set, forbidden, force = false) == SignalResult.SENT) t.sent = true
        if (t.sent) {
          signalled += id
          apply(LiveSignal.StopStepDone(e.key, e.owner, id, StopStep.TERM, now()))
        }
      }
    }
    delay(killMs)
    for (t in targets) {
      val forbidden = forbiddenPids(table, agentOf(t.owner))
      synchronized(stepLock) {
        val e = entries().firstOrNull { it.key == t.key }
        // A newer attempt took a running entry: its own steps go on. An entry that ended, or that a new reply let go,
        // keeps this attempt's members: what the root started still gets its SIGKILL.
        if (e != null && e.state.live && e.stop?.id != id) return@synchronized
        // What the members started since SIGTERM is a member too: found under them now. Nothing else is added.
        // Kept with the members seen before: a member that this look could not read is still looked for at the end.
        t.members = t.members + retainedMembers(table, t.root, t.members, forbidden)
        var sent = false
        for (member in t.members) if (freshHandle(table, member) != null && signalMember(table, member, t.root, t.members, forbidden, force = true) == SignalResult.SENT) sent = true
        if (sent) t.sent = true
        if (sent && e?.state == LiveState.STOPPING && e.stop?.id == id) apply(LiveSignal.StopStepDone(e.key, e.owner, id, StopStep.KILL, now()))
      }
    }
    delay(lookMs)
    val byKey = targets.associateBy { it.key }
    for (r in reserved) {
      synchronized(stepLock) {
        val e = heldNow(r.key, id) ?: return@synchronized
        val t = byKey[e.key]
        if (t == null) {
          val failure = if (e.kind == LiveKind.SUBAGENT || e.provider == LiveProvider.CODEX) StopFailure.AGENT_DID_NOT_END else StopFailure.NO_AUTHORITY
          apply(LiveSignal.StopFailed(e.key, e.owner, id, failure, now()))
          return@synchronized
        }
        // Read once: a process that ends between two reads is not looked for again.
        val lives = (listOf(t.root) + t.members).firstOrNull { mayLive(it) }
        when {
          lives != null -> apply(LiveSignal.StopFailed(e.key, e.owner, id, StopFailure.OUTLIVED, now(), pid = lives.pid))
          // Gone after j3's own signals: that is the proof of its end.
          t.sent -> gone(e)
          // Gone with no signal of j3: the liveness check ends it, after a read of the record.
          else -> {}
        }
      }
    }
  }
}
