package j3.pulls

import kotlinx.coroutines.ensureActive

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The sheet's state of each thread, changed one step at a time under one lock: a reading lands only on the reading
 * it was asked for; a run starts once while none runs; a run's progress and end land only while that very run is the
 * one that runs. Nothing that comes late writes over what is newer.
 */
class ShipStates<V> {
  private val lock = Any()
  private val _views = MutableStateFlow<Map<String, V>>(emptyMap())
  val views: StateFlow<Map<String, V>> = _views
  private val running = HashMap<String, Long>()
  private val readFor = HashMap<String, Long>()
  private val landed = HashMap<String, Long>()
  private var next = 0L

  private fun set(id: String, view: V?) {
    _views.value = if (view == null) _views.value - id else _views.value + (id to view)
  }

  fun of(id: String): V? = _views.value[id]

  /** A new reading of [id]: its number; null while a run of [id] goes. */
  fun ask(id: String): Long? = synchronized(lock) {
    if (id in running) null else (++next).also { readFor[id] = it; landed.remove(id) }
  }

  /** Shows [view] for [id] while no run of it goes: the reading itself, or what a reading said. */
  fun put(id: String, view: V) = synchronized(lock) { if (id !in running) set(id, view) }

  /** What the reading [asked] said, shown only when it is still the last reading of [id] and no run started since. */
  fun read(id: String, asked: Long, view: V): Boolean = synchronized(lock) {
    if (id in running || readFor[id] != asked) return false
    readFor.remove(id)
    landed[id] = asked
    set(id, view)
    true
  }

  /**
   * Whether the reading [asked] of [id] landed and is still the last word: no reading was asked and no run started
   * since. What it read is written after the lock is let go, and only while this holds. A quick look: no disk here.
   */
  fun stillLanded(id: String, asked: Long): Boolean = synchronized(lock) { landed[id] == asked }

  /** One write of what the sheet keeps at a time, a reading's or a run's: never under [lock], never on the UI thread. */
  private val writes = Any()

  /**
   * Writes what the reading [asked] of [id] read, while it is still the last word. Checked and written in one step of
   * the writes: a run that starts meanwhile writes its own after this, never before.
   */
  fun keepRead(id: String, asked: Long, write: () -> Unit): Boolean = synchronized(writes) {
    if (!stillLanded(id, asked)) return false
    write()
    true
  }

  /** Writes what a run found, after any reading's write that is going. */
  fun <T> keepRun(write: () -> T): T = synchronized(writes) { write() }

  /** A run of [id] starts, shown as [view]: its number; null while another goes. */
  fun start(id: String, view: V): Long? = synchronized(lock) {
    if (id in running) return null
    val run = ++next
    running[id] = run
    readFor.remove(id)
    landed.remove(id)
    set(id, view)
    run
  }

  fun progress(id: String, run: Long, view: V) = synchronized(lock) { if (running[id] == run) set(id, view) }

  fun end(id: String, run: Long, view: V) = synchronized(lock) {
    if (running[id] != run) return
    running.remove(id)
    set(id, view)
  }

  /** The sheet was closed: a run that goes is kept; anything else of [id] goes. */
  fun close(id: String) = synchronized(lock) {
    if (id in running) return
    readFor.remove(id)
    landed.remove(id)
    set(id, null)
  }
}

/** The environment of git for a push: in a dev home no configuration of the user's or the system's and no transport but files; else nothing added. */
fun shipGitEnvironment(devHome: Boolean): Map<String, String> =
  if (devHome) mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1", "GIT_ALLOW_PROTOCOL" to "file") else emptyMap()

/** The `gh` j3 runs, chosen by the j3 home and not by a project: in a dev home only this run's stand-in [devGh], or none ([pullsGhPath]). */
fun ghRunnerFor(devHome: Boolean, devGh: java.nio.file.Path?, loginEnv: () -> Map<String, String> = { j3.agents.agentEnv() }): GhRunner {
  val path = pullsGhPath(devHome, devGh) ?: return GhRunner(loginEnv = loginEnv)
  return GhRunner(loginEnv = { loginEnv() + ("PATH" to path) })
}

/** Whether this j3 works in a dev home, by its `j3.home` alone. */
fun inDevHome(): Boolean = j3.dev.devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) == null

/** One at a time for a key: [enter] is true for the one that got in, until it [leave]s; false for any other meanwhile. */
class OnceGate {
  private val inside = HashSet<String>()

  fun enter(key: String): Boolean = synchronized(inside) { inside.add(key) }

  fun leave(key: String) {
    synchronized(inside) { inside.remove(key) }
  }
}

/** Ids taken once for good: [take] is true the first time for an id and false ever after. */
class OnceIds {
  private val taken = HashSet<String>()

  fun take(id: String): Boolean = synchronized(taken) { taken.add(id) }
}

/**
 * The posts of comments, each for one confirmation: a confirmation posts the first time it is taken and never again;
 * the posts of one thread go one after another, so a confirmation made while another posts waits its turn. A post
 * that waits holds no thread, and one cancelled while it waits (the service going away) posts nothing and takes no
 * confirmation. A thread holds a turn only while a post of it goes or waits.
 */
class PostTurns {
  enum class Result { POSTED, ALREADY }

  private class Turn {
    val mutex = kotlinx.coroutines.sync.Mutex()
    var users = 0
  }

  private val confirmed = OnceIds()
  private val turns = HashMap<String, Turn>()

  suspend fun post(confirmation: String, threadId: String, post: suspend () -> Unit): Result {
    val turn = synchronized(turns) { turns.getOrPut(threadId) { Turn() }.also { it.users++ } }
    try {
      turn.mutex.lock()
      try {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (!confirmed.take(confirmation)) return Result.ALREADY
        post()
        return Result.POSTED
      }
      finally {
        turn.mutex.unlock()
      }
    }
    finally {
      synchronized(turns) { if (--turn.users == 0) turns.remove(threadId) }
    }
  }

  /** How many threads hold a turn now: none once nothing posts or waits. */
  fun held(): Int = synchronized(turns) { turns.size }
}

/** A press of a dev run, made for the very view [view] of the sheet of [threadId]: no other view takes it. */
class ShipPress private constructor(val threadId: String, private val view: Any) {
  fun isFor(threadId: String, view: Any): Boolean = this.threadId == threadId && this.view === view

  companion object {
    /** A press for [view] of [threadId]; none for a view that has no button to press ([takes] false: running, reading). */
    fun of(threadId: String, view: Any, takes: (Any) -> Boolean = { true }): ShipPress? = if (takes(view)) ShipPress(threadId, view) else null
  }
}
