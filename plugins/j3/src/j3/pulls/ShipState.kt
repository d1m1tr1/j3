package j3.pulls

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
  private var next = 0L

  private fun set(id: String, view: V?) {
    _views.value = if (view == null) _views.value - id else _views.value + (id to view)
  }

  fun of(id: String): V? = _views.value[id]

  /** A new reading of [id]: its number; null while a run of [id] goes. */
  fun ask(id: String): Long? = synchronized(lock) {
    if (id in running) null else (++next).also { readFor[id] = it }
  }

  /** Shows [view] for [id] while no run of it goes: the reading itself, or what a reading said. */
  fun put(id: String, view: V) = synchronized(lock) { if (id !in running) set(id, view) }

  /** What the reading [asked] said, shown only when it is still the last reading of [id] and no run started since. */
  fun read(id: String, asked: Long, view: V, landed: () -> Unit = {}): Boolean = synchronized(lock) {
    if (id in running || readFor[id] != asked) return false
    readFor.remove(id)
    // What the reading keeps is kept in this very step: no run or later reading comes between.
    landed()
    set(id, view)
    true
  }

  /** A run of [id] starts, shown as [view]: its number; null while another goes. */
  fun start(id: String, view: V): Long? = synchronized(lock) {
    if (id in running) return null
    val run = ++next
    running[id] = run
    readFor.remove(id)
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
