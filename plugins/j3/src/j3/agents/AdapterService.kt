package j3.agents

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.util.ShutDownTracker
import j3.J3Paths
import j3.settings.AgentStatesService
import j3.settings.J3SettingsService
import j3.threads.HomeGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/*
 * The adapter of Claude Code, fetched before the first message, and how that of Codex stands, which is a part of j3 (#111, spec 2026-12-25-j3-adapters-design).
 * Both run on a Node.js, and where this computer has none that is good, j3's own comes first, once for both (#112). An
 * agent that is there and shown in the pickers gets the adapter that this j3 pins, never the newest.
 */

private val LOG = logger<AdapterService>()

/** How the adapter of an agent stands, for its row in the settings. */
internal sealed interface AdapterState {
  /** [on]: the Node.js that runs it; null for one that needs none. */
  data class Ready(val on: NodeHere.Good? = null) : AdapterState

  /** Nothing is fetched for it, and there is a Node.js for it: [on]. */
  data class PartOfJ3(val on: NodeHere.Good? = null) : AdapterState

  /** It comes with the first message. */
  data object Later : AdapterState

  /** [done] of [of] bytes are there; null: not counted. Also while it waits for its turn. */
  data class Downloading(val done: Long, val of: Long?) : AdapterState
  data class Failed(val why: String) : AdapterState

  /** j3's own Node.js is on its way: [done] of [of] bytes, null: not counted. [first]: the adapter comes after it. */
  data class GettingNode(val done: Long, val of: Long?, val first: Boolean) : AdapterState
  data class NodeFailed(val why: String, val trouble: NodeTrouble) : AdapterState

  /** The adapter is there, and j3's own Node.js comes with the first message. */
  data object NodeLater : AdapterState

  /** There is no Node.js, or no npm, that can install or run it, and no build of j3's own for this computer: [node] is what there is. */
  data class NeedsNode(val node: NodeHere, val minimum: Int) : AdapterState
}

private val AdapterState.isThere: Boolean get() = this is AdapterState.Ready || this is AdapterState.PartOfJ3

/** The settings that count for a download. Known only once the file was read. */
internal data class AdapterSettings(val background: Boolean, val hidden: Set<String>)

/** What is known at one moment of an agent and its adapter. */
internal data class AdapterFacts(
  /** How far its program is known: installed, and not too old. */
  val program: ReadyState,
  /** Null while the settings were not read. */
  val background: Boolean?, val shown: Boolean,
  /** The adapter is on the disk, and can be started. */
  val ready: Boolean, val canInstall: Boolean, val node: NodeHere, val minNode: Int, val install: InstallState, val shipped: Boolean = false,
  /** One that was broken after it came was installed anew by itself in this run: that is done once. */
  val repaired: Boolean = false,
  /** j3's own Node.js has to come first ([AdapterSource.needsOwn]), and how its install stands. */
  val needsOwn: Boolean = false, val own: InstallState = InstallState.Idle, val ownRepaired: Boolean = false,
  /** What runs the adapter that is there. */
  val on: NodeHere.Good? = null,
)

/** Whether j3 fetches the adapter now, with no press and no message. After a failure it does not, until its next start; one that came and is broken since is repaired once. */
internal fun fetchesNow(facts: AdapterFacts): Boolean {
  if (facts.background != true || !facts.shown || facts.program != ReadyState.CHECKED || facts.ready || !facts.canInstall) return false
  // One failure of j3's own Node.js is that of both adapters.
  if (facts.needsOwn) return facts.own == InstallState.Idle || facts.own is InstallState.Running || facts.own == InstallState.Done && !facts.ownRepaired
  // An adapter that failed for want of a Node.js goes on by itself once there is one.
  return !facts.shipped && (facts.install == InstallState.Idle || facts.install == InstallState.Done && !facts.repaired || facts.install is InstallState.Failed && facts.install.node != null)
}

/** What the row says; null for an agent whose program is not there, or that j3 does not start. */
internal fun adapterState(facts: AdapterFacts): AdapterState? = when {
  facts.program != ReadyState.CHECKED -> null
  facts.shipped && facts.ready -> AdapterState.PartOfJ3(facts.on)
  facts.own is InstallState.Running && (facts.needsOwn || !facts.shipped && facts.install is InstallState.Running) -> AdapterState.GettingNode(facts.own.done, facts.own.of, first = !facts.shipped)
  !facts.shipped && facts.install is InstallState.Running -> AdapterState.Downloading(facts.install.done, facts.install.of)
  facts.ready -> AdapterState.Ready(facts.on)
  !facts.canInstall -> AdapterState.NeedsNode(facts.node, facts.minNode)
  facts.needsOwn && fetchesNow(facts) -> AdapterState.GettingNode(0, null, first = !facts.shipped)
  facts.needsOwn && facts.own is InstallState.Failed -> AdapterState.NodeFailed(facts.own.message, facts.own.node ?: NodeTrouble.DOWNLOAD)
  facts.needsOwn && facts.own == InstallState.Done && facts.ownRepaired -> AdapterState.NodeFailed(versionWord("adapter.brokenAgain", "Node.js build"), NodeTrouble.CHECK)
  facts.shipped -> AdapterState.NodeLater
  fetchesNow(facts) -> AdapterState.Downloading(0, null)
  facts.install is InstallState.Failed && facts.install.node == null -> AdapterState.Failed(facts.install.message)
  facts.install == InstallState.Done && facts.repaired -> AdapterState.Failed(versionWord("adapter.brokenAgain", "adapter"))
  else -> AdapterState.Later
}

/**
 * Fetches the adapters of [sources] one at a time, in their order, when [fetchesNow] says so. It follows what is known
 * of the agents ([readiness]), the [settings] and the installs themselves: also one that a thread began. [becameReady] is
 * told when an adapter came in this run. It writes and fetches nothing before [settings] gave the first value.
 */
internal class AdapterFetches(
  private val scope: CoroutineScope, private val sources: List<AdapterSource>, private val env: () -> Map<String, String>,
  private val readiness: Flow<Map<String, Readiness>>, private val settings: Flow<AdapterSettings>, private val becameReady: (agentId: String) -> Unit,
) {
  private val _states = MutableStateFlow<Map<String, AdapterState>>(emptyMap())

  /** By agent id; an agent with no line is not in it. */
  val states: StateFlow<Map<String, AdapterState>> = _states

  /** What stands on the disk can be another thing now. */
  private val looks = MutableStateFlow(0)

  /** One download at a time. */
  private val turn = Mutex()

  /** The agents whose download waits for its turn or runs. Used by the one collector, and by a download at its end. */
  private val begun = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

  /** The agents whose broken adapter was installed anew by itself. Used by the one collector. */
  private val repaired = HashSet<String>()

  /** The one Node.js of j3's own, and whether it was installed anew by itself. */
  private val own = sources.first().own
  private var ownRepaired = false

  /** What was read from the disk last, and for what: a step of a download reads nothing anew. Used by the one collector. */
  private var read: Pair<List<Any?>, List<AdapterFacts>>? = null

  fun start() {
    scope.launch(Dispatchers.IO) {
      val installs = combine(sources.map { it.shared.state } + own.shared.state) { it.toList() }
      combine(readiness, settings, installs, looks) { known, set, states, _ -> Triple(known, set, states) }.conflate().collect { (known, set, states) ->
        // Before the disk is read: a look asked for from here on is another round.
        val key = listOf(known, set, looks.value) + states.map { if (it is InstallState.Running) InstallState.Running::class else it }
        val base = read?.takeIf { it.first == key }?.second ?: sources.mapIndexed { index, source -> factsOf(source, known, set, states[index]) }.also { read = key to it }
        val facts = base.mapIndexed { index, its -> its.copy(install = states[index], own = states.last(), repaired = sources[index].agentId in repaired, ownRepaired = ownRepaired) }
        // The queue first, in the order of the agents: what waits for its turn says that it downloads.
        for ((source, its) in sources.zip(facts)) if (fetchesNow(its) && begun.add(source.agentId)) {
          if (its.needsOwn) { if (its.own == InstallState.Done) ownRepaired = true }
          else if (its.install == InstallState.Done) repaired += source.agentId
          fetch(source, pressed = false)
        }
        val before = _states.value
        val now = sources.zip(facts).mapNotNull { (source, its) -> adapterState(its)?.let { source.agentId to it } }.toMap()
        _states.value = now
        for ((id, state) in now) if (state.isThere && before[id]?.isThere == false) becameReady(id)
      }
    }
  }

  private fun factsOf(source: AdapterSource, known: Map<String, Readiness>, set: AdapterSettings, install: InstallState): AdapterFacts {
    val program = known[source.agentId]?.state ?: ReadyState.NOT_CHECKED
    // The disk and the PATH are read only for an agent that has a line, and not at each step of a download.
    val looks = program == ReadyState.CHECKED && (source.shipped || install !is InstallState.Running)
    val env = if (looks) env() else emptyMap()
    if (source.shipped) {
      // Its file is laid out when it is started, and not for a row.
      val node = if (looks) source.node(env) else NodeHere.Missing
      return AdapterFacts(
        program, set.background, source.agentId !in set.hidden, node is NodeHere.Good, canInstall = looks && source.canInstall(env), node, source.minNode, install, shipped = true,
        needsOwn = looks && source.needsOwn(env), on = node as? NodeHere.Good,
      )
    }
    return AdapterFacts(
      program, set.background, source.agentId !in set.hidden, ready = looks && source.shared.ready(env) != null, canInstall = looks && source.canInstall(env),
      node = if (looks) source.node(env) else NodeHere.Missing, minNode = source.minNode, install = install,
      needsOwn = looks && source.needsOwn(env), on = if (looks) source.runsOn(env) else null,
    )
  }

  /** Waits for its turn from this moment on. A failure is said by the state of the install, and nowhere else. */
  private fun fetch(source: AdapterSource, pressed: Boolean) {
    scope.launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
      try {
        turn.withLock {
          withContext(Dispatchers.IO) {
            // j3's own Node.js failed for the one before: that is not tried again by itself.
            if (pressed || own.shared.state.value !is InstallState.Failed || !source.needsOwn(env())) source.shared.command(env()) {}
          }
        }
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        LOG.info("j3: the adapter of ${source.agentId} did not come (${e.javaClass.simpleName})")
      }
      finally {
        begun -= source.agentId
      }
    }
  }

  /** `Try again` or `Download now`. */
  fun press(agentId: String) {
    sources.firstOrNull { it.agentId == agentId && (!it.shipped || it.own.build != null) }?.takeIf { begun.add(agentId) }?.let { fetch(it, pressed = true) }
  }

  /** The program, Node.js or a folder can be another one now. */
  fun lookAgain() = looks.update { it + 1 }
}

/** The app's [AdapterFetches]. It begins at the start of j3, and ends the download at its end. */
@Service(Service.Level.APP)
class AdapterService(private val scope: CoroutineScope) : Disposable {
  private val settings = MutableStateFlow<AdapterSettings?>(null)
  private val began = AtomicBoolean()

  internal val fetches = AdapterFetches(
    scope, AgentDefinitions.adapters, ::agentEnv, AgentStatesService.getInstance().book.all, settings.filterNotNull(),
    // The new adapter can list other models: read with no message, and an open picker shows them.
    becameReady = { id -> j3.sessions.ThreadSessions.getInstance().modelChecks.requestAfter(id) },
  )

  /** Once in a run: takes away what an abrupt end left, waits for the settings, and looks once for the agents that count. That look starts no agent. */
  fun start() {
    if (ApplicationManager.getApplication().isUnitTestMode || !began.compareAndSet(false, true)) return
    // A signal, as at the end of a session of the system, ends j3 without [dispose].
    ShutDownTracker.getInstance().registerShutdownTask(::endInstalls)
    scope.launch(Dispatchers.IO) {
      HomeGuard.ensureOwned()
      removeHalfInstalls(J3Paths.agents())
      removeHalfInstalls(J3Paths.home(), listOf("node"))
      val service = J3SettingsService.getInstance()
      val first = service.loadedValues()
      scope.launch { service.values.map { AdapterSettings(it.adapterFetch, it.hiddenAgents.toSet()) }.distinctUntilChanged().collect { settings.value = it } }
      fetches.start()
      // Codex's adapter is a part of j3: Codex is looked for only when there is no Node.js for it yet.
      if (first.adapterFetch) for (source in AgentDefinitions.adapters) if (source.agentId !in first.hiddenAgents && !(source.shipped && source.node(agentEnv()) is NodeHere.Good)) AgentPrograms.installed(source.agentId)
    }
  }

  override fun dispose(): Unit = endInstalls()

  private fun endInstalls() {
    // First what the others wait for.
    OwnNode.app.shared.stop(STOP_LIMIT_MS)
    for (source in AgentDefinitions.adapters) source.shared.stop(STOP_LIMIT_MS)
  }

  companion object {
    /** How long the end of j3 waits for the end of a download. */
    private const val STOP_LIMIT_MS = 2_000L

    fun getInstance(): AdapterService = service()
  }
}

