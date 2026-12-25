package j3.sessions

import j3.threads.LiveCounts
import java.time.Instant

/** What a live entry is: a command that runs in the background, or a background subagent. Started threads do not count (#79 Ruling 12). */
enum class LiveKind { COMMAND, SUBAGENT }

/** The state of a live entry. [RUNNING] and [STOPPING] are live; the four others are ends. */
enum class LiveState {
  RUNNING, STOPPING, ENDED, STOPPED, FAILED, GONE;

  /** Whether the work still runs, as far as j3 knows. */
  val live: Boolean get() = this == RUNNING || this == STOPPING
}

/** Who started the entry. It is fixed at the start, and no later signal changes it. */
enum class LiveProvider { CLAUDE, CODEX, RESTORED }

/** What gave an entry its end. */
enum class EndedBy { RECORD, TOOL, SUBAGENT_RECORD, CODEX, CHECK, STOP_AGENT, STOP_TERM, STOP_KILL, SESSION }

/**
 * The connection that started an entry: its generation in the session, and the agent session. A signal of another
 * owner is dropped: an old connection's late end never ends a newer entry with a reused task id.
 */
data class Owner(val connection: Long, val sessionId: String?)

/** A process as the runtime names it: its pid and the start instant that `ProcessHandle.info()` gave, at full precision. */
data class ProcIdentity(val pid: Long, val start: Instant)

/** The steps of one Stop. */
enum class StopStep { ASKED, TERM, KILL, DONE }

/** Why a Stop did not end the entry. */
enum class StopFailure { OUTLIVED, NO_AUTHORITY, AGENT_DID_NOT_END }

/**
 * One Stop of the user: its [id], the last step that was done, the processes it may signal, and why it failed.
 * [sent] is the strongest signal that j3 sent ([StopStep.TERM] or [StopStep.KILL]); null while it sent none.
 */
data class StopAttempt(
  val id: Long, val step: StopStep, val members: Set<ProcIdentity> = emptySet(), val failure: StopFailure? = null, val sent: StopStep? = null,
  /** Whether the agent was asked first; false for a direct Stop with no agent (no "Asked the agent" notice). */
  val asked: Boolean = true,
  /** The pid of a process that outlived the attempt's SIGKILL: the notice names it. */
  val outlived: Long? = null,
  /** The agent is closed for this stop: what ends with it is stopped by that. */
  val closes: Boolean = false,
)

/**
 * One background command or subagent of a thread.
 *
 * [key] is the key of its transcript item. [label] is one line for the row; [command] is the whole command. [identity]
 * is set once, while the agent lived; null means that j3 has no authority to signal it. [correctable] is set for an
 * end by the liveness check: a later end of the record or of the agent's tool may still correct it.
 */
data class LiveEntry(
  val key: String,
  val taskId: String,
  val kind: LiveKind,
  val provider: LiveProvider,
  val owner: Owner,
  val label: String,
  val command: String,
  val startedAt: Long,
  val state: LiveState = LiveState.RUNNING,
  val endedAt: Long? = null,
  val exit: Int? = null,
  val endedBy: EndedBy? = null,
  val lastSignalAt: Long = startedAt,
  val outputPath: String = "",
  val toolKey: String = "",
  val parentKey: String? = null,
  val identity: ProcIdentity? = null,
  val stop: StopAttempt? = null,
  val correctable: Boolean = false,
  /** False after the agent's process exited while this entry's own process still lived. */
  val agentAlive: Boolean = true,
  /** Of an agent that the thread had before: it is shown as it runs, and is no work of the replies since. */
  val before: Boolean = false,
  /** When j3 first saw the call that started it, in epoch milliseconds; null when not known. Its root began after it. */
  val callSeenAt: Long? = null,
  /** The system does not give the start of its process now: no signal can be sent until it does ([signalMember] compares it). */
  val startUnknown: Boolean = false,
  /** It was started in a turn that a rewind hid: it is shown while it runs, and its end is not among those of the reply. */
  val cut: Boolean = false,
) {
  /** Whether j3 can end its process itself: it established the process, and the system still says which one it is. */
  val canSignal: Boolean get() = identity != null && !startUnknown

  /** Whether this lives and holds the Done of the thread's reply. */
  val ofReply: Boolean get() = state.live && !before

  /** A stop asked the agent to end this, and nothing else was done yet. */
  val onlyAsked: Boolean get() = state == LiveState.STOPPING && stop?.asked == true && stop.step == StopStep.ASKED

  /** Whether j3 can stop this when it closes the agent: a subagent goes with it, and a command needs a process that j3 established. */
  val canStopDirectly: Boolean get() = (state == LiveState.RUNNING || onlyAsked) && (kind == LiveKind.SUBAGENT || canSignal)

  /** The time in which the command's own process began: from the first sight of its call to its start ([startedAt]). */
  val callWindow: CallWindow? get() = callSeenAt?.takeIf { it <= startedAt }?.let { CallWindow(it, startedAt) }
}

/**
 * The last turn that the user started: its [generation], its start and its end. [restored]: an earlier run of the app
 * had it, or an earlier session of the thread. Its end was told then, and the end of what it left running is not told again.
 */
data class Reply(val generation: Long, val startedAt: Long, val endedAt: Long? = null, val restored: Boolean = false)

/**
 * The live work of a thread. [turnRuns] says that a turn is open. [pendingDone] is the generation of the reply whose
 * last live entry ended with no turn open: the thread reads Done at once, and its end time is written after a wait.
 */
data class LiveWorkState(
  val entries: List<LiveEntry> = emptyList(),
  /** The generation of the turn that is open; null when none is. */
  val openTurn: Long? = null,
  val reply: Reply? = null,
  val pendingDone: Long? = null,
) {
  /** Whether a turn is open. */
  val turnRuns: Boolean get() = openTurn != null

  /** The entries that still run, in their order. */
  val live: List<LiveEntry> get() = entries.filter { it.state.live }

  /** The live commands and subagents, counted apart, and the start of the reply whose work lives. */
  val counts: LiveCounts get() {
    val now = live
    if (now.isEmpty()) return LiveCounts()
    return LiveCounts(now.count { it.kind == LiveKind.COMMAND }, now.count { it.kind == LiveKind.SUBAGENT }, reply?.startedAt ?: now.minOf { it.startedAt })
  }

  /** Done: no turn is open and nothing lives. */
  val done: Boolean get() = !turnRuns && entries.none { it.state.live }

  /** The entries that ended in this reply, the newest first. Empty with no reply. */
  fun endedOfReply(): List<LiveEntry> {
    val since = reply?.startedAt ?: return emptyList()
    return entries.filter { !it.state.live && !it.cut && it.endedAt != null && it.endedAt >= since }.sortedByDescending { it.endedAt }
  }
}

/** Something that changes live work. A keyed signal names its entry and the owner it came from. */
sealed interface LiveSignal {
  /** A new entry. A second start of the same key changes nothing. */
  data class Started(val entry: LiveEntry) : LiveSignal

  /** The record (or a subagent's report, [by]) told the end: [state] is ENDED, FAILED or STOPPED. */
  data class RecordEnded(val key: String, val owner: Owner, val state: LiveState, val exit: Int?, val at: Long, val by: EndedBy = EndedBy.RECORD) : LiveSignal

  /** The agent's own tool (KillShell, TaskStop) stopped the task, by a result that names the stop. */
  data class ToolStopped(val key: String, val owner: Owner, val at: Long) : LiveSignal

  /** Codex told the end. */
  data class CodexEnded(val key: String, val owner: Owner, val state: LiveState, val exit: Int?, val at: Long) : LiveSignal

  /** Codex told an exit code after the end. */
  data class CodexExit(val key: String, val owner: Owner, val exit: Int) : LiveSignal

  /** The liveness check saw the entry's process alive. Sets the identity once. */
  data class ProcessSeen(val key: String, val owner: Owner, val identity: ProcIdentity, val at: Long) : LiveSignal

  /**
   * The liveness check found [identity] gone, after the record round [seenAtRound]. [afterRound] is a successful
   * record read that started after the observation; null when there was none.
   */
  data class ProcessGone(val key: String, val owner: Owner, val identity: ProcIdentity?, val at: Long, val seenAtRound: Long, val afterRound: Long?) : LiveSignal

  /** The user pressed Stop: the entry is reserved for [attempt]. */
  data class StopAsked(val key: String, val owner: Owner, val attempt: StopAttempt, val at: Long) : LiveSignal

  /** The stop message was not taken: the reservation of [attemptId] goes, with no notice. */
  data class StopWithdrawn(val key: String, val owner: Owner, val attemptId: Long) : LiveSignal

  /** A step of the stop [attemptId] was done. */
  data class StopStepDone(val key: String, val owner: Owner, val attemptId: Long, val step: StopStep, val at: Long) : LiveSignal

  /** The stop [attemptId] did not end the entry; [pid] is a process that outlived it. */
  data class StopFailed(val key: String, val owner: Owner, val attemptId: Long, val failure: StopFailure, val at: Long, val pid: Long? = null) : LiveSignal

  /** The process of [owner]'s agent exited. Entries whose identity is in [alive] still live; the others end GONE. */
  data class AgentExited(val owner: Owner, val at: Long, val alive: Set<ProcIdentity> = emptySet()) : LiveSignal

  /** A turn started. A [control] turn (the stop message) keeps the reply and its Ended. */
  data class TurnStarted(val generation: Long, val at: Long, val control: Boolean = false) : LiveSignal

  /** The turn [generation] never went to the agent: the live work is as [before] it, with what happened to its entries since. */
  data class TurnWithdrawn(val generation: Long, val before: LiveWorkState) : LiveSignal

  /**
   * The transcript says again which reply is the last and what ended in it: after a start of the session, a rewind, or
   * the Undo of one. [ended] takes the place of every ended entry. What still lives stays, and is marked when a rewind
   * hid its turn ([hidden], by key).
   */
  data class EndsShown(val reply: Reply?, val ended: List<LiveEntry>, val hidden: Set<String> = emptySet()) : LiveSignal

  /** The system does not give the start of the entry's process now. */
  data class StartUnknown(val key: String, val owner: Owner) : LiveSignal

  /** The thread has another agent: what still lives is of the one before, and a Done that waited is not told any more. */
  data object AgentChanged : LiveSignal

  /** The turn [generation] ended. */
  data class TurnEnded(val generation: Long, val at: Long) : LiveSignal

  /** The session wrote the end time of the reply [generation]. */
  data class DoneWritten(val generation: Long) : LiveSignal
}

/**
 * [state] after [signal], by the fixed rules of #79 Call 3: the first end wins; an end by the liveness check waits
 * for one more record round and may still be corrected by the record or the agent's tool; a stopping entry ends as
 * stopped when j3 sent a signal, its process is found gone or the end says so; an end never goes back to running, and a stop goes back only by
 * its own failure or withdrawal. Every signal has a result in every state. No clock: each time comes in the signal.
 */
fun apply(state: LiveWorkState, signal: LiveSignal): LiveWorkState = when (signal) {
  is LiveSignal.Started ->
    if (state.entries.any { it.key == signal.entry.key }) state
    else state.copy(entries = state.entries + signal.entry, pendingDone = null)
  is LiveSignal.TurnStarted -> {
    val reply = if (signal.control) state.reply else Reply(signal.generation, signal.at)
    // A new reply: the ends of earlier replies leave the model, and no end is corrected any more.
    val entries = if (signal.control) state.entries
                  else state.entries.filter { it.state.live }.map { if (it.correctable) it.copy(correctable = false) else it }
    state.copy(entries = entries, openTurn = signal.generation, reply = reply, pendingDone = null)
  }
  is LiveSignal.TurnWithdrawn -> if (state.openTurn != signal.generation) state else {
    val now = state.entries.associateBy { it.key }
    val known = signal.before.entries.map { it.key }.toSet()
    // An end that left the model with the withdrawn turn is shown again. Nothing follows its record any more, so it is not corrected.
    val entries = signal.before.entries.map { now[it.key] ?: it.copy(correctable = false) } + state.entries.filter { it.key !in known }
    // The Done that the turn took, and one that it kept from being told: the last work ended meanwhile.
    val ended = signal.before.live.isNotEmpty() && entries.any { e -> e.state != LiveState.GONE && signal.before.live.any { it.key == e.key } }
    val waits = entries.none { it.state.live } && !signal.before.turnRuns && (signal.before.pendingDone != null || ended)
    state.copy(entries = entries, openTurn = null, reply = signal.before.reply, pendingDone = if (waits) signal.before.reply?.takeIf { !it.restored }?.generation else null)
  }
  is LiveSignal.AgentChanged -> state.copy(entries = state.entries.map { if (it.state.live) it.copy(before = true) else it }, pendingDone = null)
  // While a turn runs the reply is that turn, and nothing of an earlier one is shown.
  is LiveSignal.EndsShown -> if (state.turnRuns) state else {
    val live = state.live.map { it.copy(cut = it.key in signal.hidden) }
    val known = live.mapTo(HashSet()) { it.key }
    state.copy(entries = live + signal.ended.filter { it.key !in known }, reply = signal.reply,
               // A Done that waits is of the reply that is shown, or is told no more.
               pendingDone = state.pendingDone?.takeIf { it == signal.reply?.generation && !signal.reply.restored })
  }
  // A late end of an old turn ends neither the turn that runs nor the reply.
  is LiveSignal.TurnEnded -> if (state.openTurn != signal.generation) state else state.copy(
    openTurn = null,
    reply = state.reply?.let { if (it.generation == signal.generation) it.copy(endedAt = signal.at) else it },
  )
  is LiveSignal.DoneWritten -> if (state.pendingDone == signal.generation) state.copy(pendingDone = null) else state
  is LiveSignal.AgentExited -> afterEnds(state, state.entries.map { e ->
    if (e.owner != signal.owner || !e.state.live) e
    else if (e.identity != null && e.identity in signal.alive) e.copy(agentAlive = false, lastSignalAt = signal.at)
    else stoppingOr(e, LiveState.GONE, null, signal.at, EndedBy.SESSION)
  })
  is LiveSignal.RecordEnded, is LiveSignal.ToolStopped, is LiveSignal.CodexEnded, is LiveSignal.CodexExit,
  is LiveSignal.ProcessSeen, is LiveSignal.StartUnknown, is LiveSignal.ProcessGone, is LiveSignal.StopAsked, is LiveSignal.StopWithdrawn,
  is LiveSignal.StopStepDone, is LiveSignal.StopFailed -> keyed(state, signal)
}

private fun keyOf(signal: LiveSignal): Pair<String, Owner> = when (signal) {
  is LiveSignal.RecordEnded -> signal.key to signal.owner
  is LiveSignal.ToolStopped -> signal.key to signal.owner
  is LiveSignal.CodexEnded -> signal.key to signal.owner
  is LiveSignal.CodexExit -> signal.key to signal.owner
  is LiveSignal.ProcessSeen -> signal.key to signal.owner
  is LiveSignal.StartUnknown -> signal.key to signal.owner
  is LiveSignal.ProcessGone -> signal.key to signal.owner
  is LiveSignal.StopAsked -> signal.key to signal.owner
  is LiveSignal.StopWithdrawn -> signal.key to signal.owner
  is LiveSignal.StopStepDone -> signal.key to signal.owner
  is LiveSignal.StopFailed -> signal.key to signal.owner
  else -> error("not a keyed signal: $signal")
}

private fun keyed(state: LiveWorkState, signal: LiveSignal): LiveWorkState {
  val (key, owner) = keyOf(signal)
  val index = state.entries.indexOfFirst { it.key == key }
  if (index < 0) return state
  val entry = state.entries[index]
  if (owner != entry.owner) return state
  val next = entryAfter(entry, signal) ?: return state
  if (next == entry) return state
  val entries = state.entries.toMutableList().also { it[index] = next }
  return afterEnds(state, entries)
}

/** The entries [entries]; when the last live one ended now with no turn open, the reply waits for its Done. */
private fun afterEnds(state: LiveWorkState, entries: List<LiveEntry>): LiveWorkState {
  if (entries == state.entries) return state
  val wasLive = state.entries.any { it.ofReply }
  val nowLive = entries.any { it.ofReply }
  // The ends of this step. A GONE end writes no time: j3 does not know that the work finished.
  val liveBefore = state.entries.filter { it.ofReply }.mapTo(HashSet()) { it.key }
  val endedNow = entries.filter { it.key in liveBefore && !it.state.live }
  val told = endedNow.any { it.state != LiveState.GONE }
  val pending = if (wasLive && !nowLive && !state.turnRuns && told) state.reply?.takeIf { !it.restored }?.generation else state.pendingDone
  return state.copy(entries = entries, pendingDone = if (nowLive) null else pending)
}

/** [entry] after a keyed signal; null for nothing. */
private fun entryAfter(entry: LiveEntry, signal: LiveSignal): LiveEntry? = when (signal) {
  is LiveSignal.RecordEnded -> when {
    entry.state.live -> stoppingOr(entry, signal.state, signal.exit, signal.at, signal.by)
    entry.correctable -> corrected(entry, signal.state, signal.exit, signal.by)
    else -> null
  }
  is LiveSignal.ToolStopped -> when {
    entry.state.live -> stoppingOr(entry, LiveState.STOPPED, null, signal.at, EndedBy.TOOL)
    entry.correctable -> corrected(entry, LiveState.STOPPED, entry.exit, EndedBy.TOOL)
    else -> null
  }
  is LiveSignal.CodexEnded -> if (entry.state.live) stoppingOr(entry, signal.state, signal.exit, signal.at, EndedBy.CODEX) else null
  is LiveSignal.CodexExit ->
    if (entry.provider == LiveProvider.CODEX && entry.exit == null && (entry.state == LiveState.ENDED || entry.state == LiveState.FAILED)) entry.copy(exit = signal.exit)
    else null
  is LiveSignal.ProcessSeen -> when {
    !entry.state.live -> null
    // The identity is set once. A process of another identity is not this entry's.
    entry.identity != null && entry.identity != signal.identity -> null
    else -> entry.copy(identity = entry.identity ?: signal.identity, startUnknown = false, lastSignalAt = signal.at)
  }
  is LiveSignal.StartUnknown -> if (entry.state.live && entry.identity != null) entry.copy(startUnknown = true) else null
  is LiveSignal.ProcessGone -> when {
    !entry.state.live -> null
    // Only the established process, seen gone, is proof: no identity on either side proves nothing.
    signal.identity == null || entry.identity == null || signal.identity != entry.identity -> null
    // No successful record read after the observation: no proof of an end yet.
    signal.afterRound == null || signal.afterRound <= signal.seenAtRound -> null
    // One that the user stops ends as stopped. With no signal of j3 the record can still tell another end, or the exit code.
    else -> stoppingOr(entry, if (entry.state == LiveState.STOPPING) LiveState.STOPPED else LiveState.ENDED, null, signal.at, EndedBy.CHECK).let { ended ->
      if (ended.endedBy == EndedBy.CHECK || ended.endedBy == EndedBy.STOP_AGENT) ended.copy(correctable = true) else ended
    }
  }
  // A stop with the close of the agent takes over from one that only asked that agent.
  is LiveSignal.StopAsked -> if (entry.state == LiveState.RUNNING || (signal.attempt.closes && entry.onlyAsked)) entry.copy(state = LiveState.STOPPING, stop = signal.attempt, lastSignalAt = signal.at) else null
  is LiveSignal.StopWithdrawn ->
    if (entry.state == LiveState.STOPPING && entry.stop?.id == signal.attemptId) entry.copy(state = LiveState.RUNNING, stop = null) else null
  // Steps never go back. A signal step keeps the strongest signal sent.
  is LiveSignal.StopStepDone ->
    if (entry.state == LiveState.STOPPING && entry.stop?.id == signal.attemptId && signal.step > entry.stop.step) {
      val sent = if (signal.step == StopStep.TERM || signal.step == StopStep.KILL) maxOf(signal.step, entry.stop.sent ?: signal.step) else entry.stop.sent
      entry.copy(stop = entry.stop.copy(step = signal.step, sent = sent), lastSignalAt = signal.at)
    }
    else null
  is LiveSignal.StopFailed ->
    if (entry.state == LiveState.STOPPING && entry.stop?.id == signal.attemptId) entry.copy(state = LiveState.RUNNING, stop = entry.stop.copy(failure = signal.failure, outlived = signal.pid), lastSignalAt = signal.at)
    else null
  else -> null
}

/**
 * [entry], live, ended in [state]. A stopping entry ends STOPPED when j3 sent a signal (the last step that was done)
 * or when the end itself says stopped (the agent ended it); otherwise it ends in the end's own state: a command
 * whose record says that it ended by itself before the agent got the request reads ended.
 */
private fun stoppingOr(entry: LiveEntry, state: LiveState, exit: Int?, at: Long, by: EndedBy): LiveEntry {
  val (end, endedBy) = if (entry.state == LiveState.STOPPING) when {
    entry.stop?.sent == StopStep.KILL -> LiveState.STOPPED to EndedBy.STOP_KILL
    entry.stop?.sent == StopStep.TERM -> LiveState.STOPPED to EndedBy.STOP_TERM
    state == LiveState.STOPPED -> LiveState.STOPPED to EndedBy.STOP_AGENT
    // The agent was closed for the stop: its subagents, and a command that went with it, are stopped by that.
    entry.stop?.closes == true && by == EndedBy.SESSION -> LiveState.STOPPED to EndedBy.STOP_AGENT
    // The agent was asked, and a signal ended the command: that was the stop. Codex calls such an end failed.
    state == LiveState.FAILED && exit in ENDED_BY_SIGNAL -> LiveState.STOPPED to EndedBy.STOP_AGENT
    else -> state to by
  } else state to by
  return entry.copy(state = end, exit = exit, endedAt = at, endedBy = endedBy, lastSignalAt = at)
}

/** What a shell gives for a command that SIGHUP, SIGINT, SIGKILL or SIGTERM ended. */
private val ENDED_BY_SIGNAL = setOf(129, 130, 137, 143)

/**
 * [entry], whose process was found gone, corrected by a later end: state, exit and cause; its end
 * time and notice key are kept. One that the user stopped stays the user's stop when the later end says stopped too.
 */
private fun corrected(entry: LiveEntry, state: LiveState, exit: Int?, by: EndedBy): LiveEntry =
  entry.copy(state = state, exit = exit, endedBy = if (state == LiveState.STOPPED && entry.endedBy == EndedBy.STOP_AGENT) EndedBy.STOP_AGENT else by, correctable = false)

/** The live state of an end that the transcript names: finished is [LiveState.ENDED]; running has no end and gives [LiveState.RUNNING]. */
fun liveStateOf(state: j3.threads.BackgroundState): LiveState = when (state) {
  j3.threads.BackgroundState.RUNNING -> LiveState.RUNNING
  j3.threads.BackgroundState.FINISHED -> LiveState.ENDED
  j3.threads.BackgroundState.FAILED -> LiveState.FAILED
  j3.threads.BackgroundState.STOPPED -> LiveState.STOPPED
  j3.threads.BackgroundState.GONE -> LiveState.GONE
}

/** The state of [state] as the transcript keeps it. STOPPING is in memory only: the transcript keeps it as running. */
fun backgroundStateOf(state: LiveState): j3.threads.BackgroundState = when (state) {
  LiveState.RUNNING, LiveState.STOPPING -> j3.threads.BackgroundState.RUNNING
  LiveState.ENDED -> j3.threads.BackgroundState.FINISHED
  LiveState.FAILED -> j3.threads.BackgroundState.FAILED
  LiveState.STOPPED -> j3.threads.BackgroundState.STOPPED
  LiveState.GONE -> j3.threads.BackgroundState.GONE
}
