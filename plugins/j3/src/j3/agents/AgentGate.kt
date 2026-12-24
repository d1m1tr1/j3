package j3.agents

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/*
 * The gate of each agent (spec 2026-12-23, "Admission and restart"): whoever uses the program of an agent passes it,
 * and an update or an install closes it.
 */

/** What holds the gate of an agent open. */
enum class GateUse { TURN, ONE_OFF }

/** What closes it. */
enum class ProgramChange { UPDATE, INSTALL }

enum class UpdatePhase {
  RUNNING,

  /** j3 cannot see whether its process has ended. */
  UNSEEN,
}

/** The [change] of an agent's program that is under way. */
data class Changing(val change: ProgramChange, val phase: UpdatePhase)

/** How many [turns] and one-off requests ([oneOffs]) hold a gate. */
data class GateHeld(val turns: Int = 0, val oneOffs: Int = 0)

/** What an ask of [AgentGate.begin] came to. */
sealed interface Begun {
  class Yes(val hold: AgentGate.UpdateHold) : Begun

  /** A turn, a one-off request or another change holds the gate. */
  data object Held : Begun

  /** A check did not end in time, or its end is not certain. */
  data object Busy : Begun
}

/** The end of the processes of this future; an end that nobody could tell is an unsure one. A cancellation of the wait leaves the future as it is. */
internal suspend fun CompletableFuture<AgentEnd>.said(): AgentEnd {
  val end = CompletableDeferred<AgentEnd>()
  whenComplete { value, _ -> end.complete(value ?: AgentEnd(unsure = true)) }
  return end.await()
}

/**
 * One gate for the app, by the id of the agent ([gateId]). Its lock is a leaf: nothing of a caller runs under it. A
 * change waits [checkEndMs] at most for the checks that it cancels.
 */
class AgentGate(private val checkEndMs: Long = 10_000) {
  /** A use of the gate that was let through. */
  fun interface Pass {
    /** The use is over: with a [process], when that has ended. A second call does nothing. */
    fun leave(process: CompletableFuture<AgentEnd>?)
  }

  /** The gate, closed for others until [end]. */
  interface UpdateHold {
    /** Runs what the owner of the change does itself, such as reading the version. A [check] in it does not wait for this change. */
    suspend fun <T> read(block: suspend () -> T): T

    /** Waits until the processes that [read] started have ended. False when one still runs after a while, or when that is not certain. */
    suspend fun isQuiet(): Boolean

    /** j3 cannot see the process of the change. */
    fun unseen()

    /** It sees it again. */
    fun seen()

    /** The change is over: everybody goes on. A second call does nothing. */
    fun end()
  }

  /** A check that runs: its [work], and the ends of the processes that it told. Guarded by [lock]. */
  private class Check {
    var work: Job? = null
    val ends = ArrayList<CompletableFuture<AgentEnd>>()
    val done = CompletableDeferred<Unit>()

    /** A change cancelled it: it runs again. */
    var cut = false
  }

  private class Door {
    var hold: Hold? = null

    /** A change is about to begin: nobody new passes. */
    var closing = false
    var held = GateHeld()
    val checks = ArrayList<Check>()

    /** The processes of what is over whose end is not known yet, or not certain. */
    val left = ArrayList<CompletableFuture<AgentEnd>>()
  }

  private val lock = Any()
  private val doors = HashMap<String, Door>()

  /** Goes up each time that somebody who waits can have a turn. */
  private val moved = MutableStateFlow(0L)

  private val _changing = MutableStateFlow<Map<String, Changing>>(emptyMap())

  /** The agents whose program is being changed. */
  val changing: StateFlow<Map<String, Changing>> = _changing

  private val _holds = MutableStateFlow<Map<String, GateHeld>>(emptyMap())

  /** What holds the gates now. An agent whose gate nobody holds is not in it. */
  val holds: StateFlow<Map<String, GateHeld>> = _holds

  /** The agents whose program is being changed, or is about to be: a change that still waits for the checks is one of [changing] only later. */
  fun aboutToChange(): Set<String> = synchronized(lock) { doors.filterValues { it.closing || it.hold != null }.keys.toSet() }

  fun held(agentId: String): GateHeld = _holds.value[agentId] ?: GateHeld()

  private fun door(agentId: String): Door = doors.getOrPut(agentId) { Door() }

  private fun move() { moved.value++ }

  /**
   * Waits until no change of [agentId] is under way, and holds the gate. [waits] is told what it waits for, each once.
   * Null when [stop] ended the wait: then nothing is held.
   */
  suspend fun enter(agentId: String, use: GateUse, waits: (Changing) -> Unit = {}, stop: () -> Boolean = { false }): Pass? {
    val told = HashSet<Changing>()
    while (true) {
      if (stop()) return null
      val seen = moved.value
      val now = synchronized(lock) {
        val door = door(agentId)
        if (door.hold == null && !door.closing) {
          hold(agentId, door, use, 1)
          return pass(agentId, use)
        }
        // A change that did not begin yet is not said: it can still find that it may not.
        _changing.value[agentId]
      }
      if (now != null && told.add(now)) waits(now)
      withTimeoutOrNull(STOP_LOOK_MS) { moved.first { it != seen } }
    }
  }

  /** Under [lock]. */
  private fun hold(agentId: String, door: Door, use: GateUse, by: Int) {
    door.held = if (use == GateUse.TURN) door.held.copy(turns = door.held.turns + by) else door.held.copy(oneOffs = door.held.oneOffs + by)
    _holds.value = if (door.held == GateHeld()) _holds.value - agentId else _holds.value + (agentId to door.held)
  }

  private fun pass(agentId: String, use: GateUse): Pass {
    val over = AtomicBoolean()
    return Pass { process ->
      if (!over.compareAndSet(false, true)) return@Pass
      fun let(end: AgentEnd?) = synchronized(lock) {
        val door = door(agentId)
        hold(agentId, door, use, -1)
        // What outlived it is looked at when a change is to begin.
        if (end != null && !end.allEnded) door.left += CompletableFuture.completedFuture(end)
      }
      if (process == null) let(null) else process.whenComplete { end, _ -> let(end ?: AgentEnd(unsure = true)) }
    }
  }

  /**
   * Runs [block], which uses the program of [agentId] for a moment. A change cancels it and waits until it has ended,
   * with the processes that it told by `track` or [trackEnd]; after the change it runs again.
   */
  suspend fun <T> check(agentId: String, block: suspend (track: (CompletableFuture<AgentEnd>?) -> Unit) -> T): T {
    if (currentCoroutineContext()[Owner]?.holds(this, agentId) == true) {
      // The owner's own: it does not wait for itself, and its processes are waited for as those of each check.
      val own = { end: CompletableFuture<AgentEnd>? -> if (end != null && !isOver(end)) synchronized(lock) { door(agentId).left += end } }
      return withContext(Tracked(own)) { block(own) }
    }
    while (true) {
      currentCoroutineContext().ensureActive()
      val seen = moved.value
      val check = synchronized(lock) {
        val door = door(agentId)
        if (door.hold != null || door.closing) null else Check().also { door.checks += it }
      }
      if (check == null) {
        moved.first { it != seen }
        continue
      }
      try {
        return withContext(Tracked { end -> track(check, end) }) {
          coroutineScope {
            val work = async(start = CoroutineStart.LAZY) { block { track(check, it) } }
            // Cancelled in the moment before it was known.
            if (synchronized(lock) { check.work = work; check.cut }) work.cancel()
            work.await()
          }
        }
      }
      catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        if (!synchronized(lock) { check.cut }) throw e
      }
      finally {
        synchronized(lock) {
          val door = door(agentId)
          door.checks -= check
          door.left += check.ends.filterNot(::isOver)
        }
        check.done.complete(Unit)
      }
    }
  }

  /**
   * As [check], for something that is not worth a wait: null when the program is being changed, and when a change cuts it off. It
   * does not run again. The change waits for its end and for its processes as for those of any check.
   */
  suspend fun <T : Any> checkOnce(agentId: String, block: suspend (track: (CompletableFuture<AgentEnd>?) -> Unit) -> T?): T? {
    val check = synchronized(lock) {
      val door = door(agentId)
      if (door.hold != null || door.closing) return null
      Check().also { door.checks += it }
    }
    try {
      return withContext(Tracked { end -> track(check, end) }) {
        coroutineScope {
          val work = async(start = CoroutineStart.LAZY) { block { track(check, it) } }
          if (synchronized(lock) { check.work = work; check.cut }) work.cancel()
          work.await()
        }
      }
    }
    catch (e: CancellationException) {
      currentCoroutineContext().ensureActive()
      if (!synchronized(lock) { check.cut }) throw e
      return null
    }
    finally {
      synchronized(lock) {
        val door = door(agentId)
        door.checks -= check
        door.left += check.ends.filterNot(::isOver)
      }
      check.done.complete(Unit)
    }
  }

  private fun track(check: Check, end: CompletableFuture<AgentEnd>?) {
    if (end != null) synchronized(lock) { check.ends += end }
  }

  private fun isOver(end: CompletableFuture<AgentEnd>): Boolean = end.isDone && !end.isCompletedExceptionally && end.getNow(null)?.allEnded == true

  /**
   * Closes the gate of [agentId] for [change], when nobody holds it and [working] gives 0. The checks are cancelled, and
   * their processes waited for: when the end of one is not certain, nothing begins. An end that nobody can tell holds
   * back one change only.
   */
  suspend fun begin(change: ProgramChange, agentId: String, working: () -> Int = { 0 }): Begun {
    synchronized(lock) {
      val door = door(agentId)
      if (door.hold != null || door.closing || door.held != GateHeld()) return Begun.Held
      door.closing = true
    }
    var hold: Hold? = null
    try {
      // With the gate closed, and not under its lock. Whoever begins to work now waits.
      if (working() > 0) return Begun.Held
      val cut = synchronized(lock) { door(agentId).checks.onEach { it.cut = true }.map { it to it.work } }
      for ((_, work) in cut) work?.cancel()
      val until = System.nanoTime() + checkEndMs * 1_000_000
      if (withTimeoutOrNull(checkEndMs) { for ((check, _) in cut) check.done.await() } == null) return Begun.Busy
      if (!leftEnds(agentId, until)) return Begun.Busy
      hold = Hold(agentId)
      synchronized(lock) {
        door(agentId).let { it.hold = hold; it.closing = false }
        _changing.value += agentId to Changing(change, UpdatePhase.RUNNING)
      }
      return Begun.Yes(hold)
    }
    finally {
      if (hold == null) synchronized(lock) { door(agentId).closing = false; move() }
    }
  }

  /** Waits for the processes of what is over, up to [until]. False when one still runs, or its end is not certain: that one is not asked about again. */
  private suspend fun leftEnds(agentId: String, until: Long): Boolean {
    var certain = true
    for (left in synchronized(lock) { ArrayList(door(agentId).left) }) {
      val end = withTimeoutOrNull(((until - System.nanoTime()) / 1_000_000).coerceAtLeast(1)) {
        left.said().also { said -> for (handle in said.notEnded) while (handle.isAlive) kotlinx.coroutines.delay(20) }
      } ?: return false
      if (end.unsure) certain = false
      synchronized(lock) { door(agentId).left -= left }
    }
    return certain
  }

  private inner class Hold(private val agentId: String) : UpdateHold {
    fun holds(gate: AgentGate, id: String): Boolean = gate === this@AgentGate && id == agentId && synchronized(lock) { door(agentId).hold === this }

    override suspend fun <T> read(block: suspend () -> T): T = withContext(Owner { gate, id -> holds(gate, id) }) { block() }

    override suspend fun isQuiet(): Boolean = leftEnds(agentId, System.nanoTime() + checkEndMs * 1_000_000)

    override fun unseen() = phase(UpdatePhase.UNSEEN)

    override fun seen() = phase(UpdatePhase.RUNNING)

    private fun phase(phase: UpdatePhase): Unit = synchronized(lock) {
      if (door(agentId).hold !== this) return
      _changing.value[agentId]?.let { _changing.value += agentId to it.copy(phase = phase) }
      move()
    }

    override fun end(): Unit = synchronized(lock) {
      if (door(agentId).hold !== this) return
      door(agentId).hold = null
      _changing.value -= agentId
      move()
    }
  }

  /** In the context of what the owner of a change does itself. */
  private class Owner(val holds: (AgentGate, String) -> Boolean) : AbstractCoroutineContextElement(Owner) {
    companion object : CoroutineContext.Key<Owner>

    fun holds(gate: AgentGate, id: String): Boolean = holds.invoke(gate, id)
  }

  /** In the context of a check: takes the ends of its processes. */
  internal class Tracked(val track: (CompletableFuture<AgentEnd>) -> Unit) : AbstractCoroutineContextElement(Tracked) {
    companion object : CoroutineContext.Key<Tracked>
  }

  private companion object {
    /** How often a wait asks whether it is to end. */
    const val STOP_LOOK_MS = 200L
  }
}

/** Tells the check that this runs in, when it runs in one, of a process that it started: a change waits for its [end]. */
internal suspend fun trackEnd(end: CompletableFuture<AgentEnd>?) {
  if (end != null) currentCoroutineContext()[AgentGate.Tracked]?.track?.invoke(end)
}

/** The app's gate. */
val AGENT_GATE: AgentGate = AgentGate()

/** The id under which an agent passes: an agent that the user added and that is one of the catalogue passes as that one. */
fun gateId(agentId: String): String = AgentDefinitions.byId(agentId)?.id ?: agentId
