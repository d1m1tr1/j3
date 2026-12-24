package j3.settings

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import j3.agents.AgentLooks
import j3.agents.AgentPrograms
import j3.agents.Channel
import j3.agents.Offer
import j3.agents.compareVersions
import j3.agents.gateId
import j3.threads.ThreadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/*
 * Which thread says that a new version of its agent is out, and how an update stands that was pressed in a thread (spec
 * 2026-12-23, "The notice"). The app has one owner of each notice. Views only draw.
 */

private val LOG = logger<AgentNotices>()

/** A new [version] of the agent [agentId] is out, over the [installed] one: the thread [threadId] says so, and no other. [stable]: it is the one of the stable channel. */
data class VersionNotice(val agentId: String, val version: String, val installed: String, val threadId: String, val stable: Boolean)

/** How the update of [agentId] stands that was pressed in a thread: over the version [before], to the [wanted] one (null: not known). */
data class UpdateEnd(
  val agentId: String, val before: String?, val wanted: String?, val kind: Kind,
  /** The version after it; null while it runs, and when it could not be read. */
  val after: String? = null,
  /** The exit code; null when it is not known. */
  val exit: Int? = null,
) {
  enum class Kind {
    RUNS,

    /** Another version is there now. It goes with the next message of the thread. */
    CHANGED,

    /** The command failed. */
    FAILED,

    /** The command ended well, and the version is the same. */
    SAME,

    /** The command ended well, and no version could be read. */
    NOT_READ,
  }

  companion object {
    /** The end of the update that [now] says, by its [exit] and the version [after] it. */
    fun of(now: UpdateEnd, exit: Int?, after: String?): UpdateEnd = now.copy(
      exit = exit, after = after,
      kind = if (exit != 0) Kind.FAILED else if (after == null) Kind.NOT_READ else if (now.before == null || compareVersions(after, now.before) != 0) Kind.CHANGED else Kind.SAME,
    )
  }
}

/**
 * The owner of the notices. All agents go by [gateId]. What is kept is in memory, but for the version that the user hid ([looks]).
 * Every function returns at once and can be called on any thread. The lock is a leaf: nothing else is called under it. Before a
 * notice is shown, its agent's version is read anew by [installed] in [scope]: many agents update themselves.
 */
class AgentNotices(private val scope: CoroutineScope, private val looks: () -> AgentLooks, private val installed: suspend (agentId: String) -> String?) {
  /** A newer version that is offered. Each is another object. */
  private class Newer(val version: String, val stable: Boolean) {
    /** The version that is installed, as it was read before the notice; null until then. */
    var installed: String? = null
    var hidden = false
  }

  private class Agent {
    var newer: Newer? = null

    /** The thread that says it. */
    var owner: String? = null

    /** The threads that sent a message while a look can still answer, the first first. */
    val sent = LinkedHashSet<String>()
  }

  private val lock = Any()
  private val agents = HashMap<String, Agent>()

  /** The views of each thread. */
  private val views = HashMap<String, MutableSet<Any>>()

  private val _notices = MutableStateFlow<Map<String, VersionNotice>>(emptyMap())

  /** By agent id. */
  val notices: StateFlow<Map<String, VersionNotice>> = _notices

  private val _ends = MutableStateFlow<Map<String, UpdateEnd>>(emptyMap())

  /** By thread id: how the update that was pressed there stands, or how it ended. */
  val ends: StateFlow<Map<String, UpdateEnd>> = _ends

  /**
   * The user sent a message to [agentId] in the thread [threadId]. To be called at the press, and before a look begins for it:
   * the order of these calls decides. The thread takes a notice that no thread has.
   */
  fun sent(agentId: String, threadId: String) {
    change(agentId) { agent ->
      // It has this agent now: what it said of another one is over.
      letsAll(threadId, but = agentId)
      agent.sent += threadId
      _ends.value[threadId]?.let { if (it.kind == UpdateEnd.Kind.CHANGED) _ends.value -= threadId }
    }
  }

  /** What is offered for [agentId] by all that is known now; [installed] is the version that it is compared with. Nothing but a newer version has a notice. */
  fun offered(agentId: String, offer: Offer?, installed: String?, stable: Boolean = false) {
    change(agentId) { agent ->
      val newer = (offer as? Offer.Newer)?.takeIf { installed == null || isLower(installed, it.version) }
      if (newer == null) agent.newer = null
      else {
        val before = agent.newer
        if (before == null || before.version != newer.version || before.stable != stable) agent.newer = Newer(newer.version, stable)
        // Updated by hand to a version between the two.
        else if (before.installed != null && installed != null) before.installed = installed
      }
    }
  }

  /** No look for [agentId] runs any more, and what it found was [offered]: who sent a message until now has no part in what a later look finds. */
  fun lookEnded(agentId: String) = change(agentId) { it.sent.clear() }

  /** The × of a notice: this version is said in no thread any more, also after a new start of j3. */
  fun hide(agentId: String) {
    val version = synchronized(lock) { _notices.value[agentId]?.version } ?: return
    change(agentId) { agent -> agent.newer?.takeIf { it.version == version }?.hidden = true }
    scope.launch(Dispatchers.IO) { looks().hide(agentId, version) }
  }

  /** The × of the end of an update. One that runs stays. */
  fun hideEnd(threadId: String) = synchronized(lock) { if (_ends.value[threadId]?.kind.let { it != null && it != UpdateEnd.Kind.RUNS }) _ends.value -= threadId }

  fun viewOpened(threadId: String, view: Any) {
    synchronized(lock) { views.getOrPut(threadId) { java.util.Collections.newSetFromMap(java.util.IdentityHashMap()) } += view }
  }

  /** [view] of the thread closed. With the last one the thread says nothing more of a new version; the end of its update is there when it opens again. */
  fun viewClosed(threadId: String, view: Any) = synchronized(lock) {
    val left = views[threadId] ?: return
    left -= view
    if (left.isNotEmpty()) return
    views -= threadId
    letsAll(threadId)
  }

  /** The thread was settled, archived or deleted, or has another agent now. */
  fun threadLeft(threadId: String) = synchronized(lock) {
    letsAll(threadId)
    _ends.value -= threadId
  }

  /** The threads that say something here, or wait to, each with the agent that it is about. */
  fun threads(): Map<String, String> = synchronized(lock) {
    HashMap<String, String>().also { all ->
      for ((id, agent) in agents) for (thread in agent.sent + listOfNotNull(agent.owner)) all[thread] = id
      for ((thread, end) in _ends.value) all[thread] = end.agentId
    }
  }

  /** An update of [agentId] begins over [before]; [threadId]: where it was pressed, null for nowhere in a thread. What an earlier one came to is over. */
  fun updateBegins(agentId: String, threadId: String?, before: String?, wanted: String?) = synchronized(lock) {
    val left = _ends.value.filterValues { it.agentId != agentId }
    _ends.value = if (threadId == null) left else left + (threadId to UpdateEnd(agentId, before, wanted, UpdateEnd.Kind.RUNS))
  }

  /** That update ended with [exit] (null: not known), and [after] is the version now (null: not read). */
  fun updateEnded(agentId: String, exit: Int?, after: String?) = synchronized(lock) {
    _ends.value = _ends.value.mapValues { (_, end) -> if (end.agentId == agentId && end.kind == UpdateEnd.Kind.RUNS) UpdateEnd.of(end, exit, after) else end }
  }

  private fun Agent.lets(threadId: String) {
    sent -= threadId
    if (owner == threadId) owner = null
  }

  /** Under [lock]. The next thread that sends a message takes what [threadId] had. */
  private fun letsAll(threadId: String, but: String? = null) {
    for ((id, agent) in agents) {
      if (id == but) continue
      agent.lets(threadId)
      if (_notices.value[id]?.threadId == threadId) _notices.value -= id
    }
  }

  /** Changes what is known of [agentId], gives its notice an owner, and has the version read when it is not known for this notice yet. */
  private fun change(agentId: String, how: (Agent) -> Unit) {
    val asks = synchronized(lock) {
      val agent = agents.getOrPut(agentId) { Agent() }
      how(agent)
      settle(agentId, agent)
    } ?: return
    scope.launch(Dispatchers.IO) { read(agentId, asks) }
  }

  /** Under [lock]. Gives the version that has to be read before it is shown; null for none. */
  private fun settle(agentId: String, agent: Agent): Newer? {
    val newer = agent.newer?.takeIf { !it.hidden }
    var asks: Newer? = null
    if (newer == null) agent.owner = null
    else if (agent.owner == null) {
      agent.owner = agent.sent.firstOrNull()
      if (agent.owner != null) {
        // Also when it was read for the thread before this one: that can be long ago.
        newer.installed = null
        asks = newer
      }
    }
    else if (newer.installed == null) asks = newer
    show(agentId, agent)
    return asks
  }

  /** Under [lock]. */
  private fun show(agentId: String, agent: Agent) {
    val newer = agent.newer?.takeIf { !it.hidden }
    val owner = agent.owner
    val has = newer?.installed
    val notice = if (newer == null || owner == null || has == null) null else VersionNotice(agentId, newer.version, has, owner, newer.stable)
    _notices.value = if (notice == null) _notices.value - agentId else _notices.value + (agentId to notice)
  }

  /** Reads what is installed, and whether the user hid the version, before [newer] is shown. */
  private suspend fun read(agentId: String, newer: Newer) {
    val hidden = looks().all.value[agentId]?.hidden
    val now = try {
      installed(agentId)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("j3: the version of an agent was not read for its notice (${e.javaClass.simpleName})")
      null
    }
    synchronized(lock) {
      val agent = agents[agentId]?.takeIf { it.newer === newer } ?: return
      // A higher version than the hidden one is said again; one that cannot be compared only when it is another one.
      if (hidden != null && (compareVersions(newer.version, hidden)?.let { it <= 0 } ?: (newer.version == hidden))) newer.hidden = true
      // Not lower any more, or not known: there is nothing to say.
      else if (now == null || !isLower(now, newer.version)) agent.newer = null
      else newer.installed = now
      if (agent.newer == null || newer.hidden) agent.owner = null
      show(agentId, agent)
    }
  }

  private fun isLower(version: String, than: String): Boolean = compareVersions(version, than)?.let { it < 0 } == true
}

/** The app's [AgentNotices], told of what is offered and of the threads. Making it reads nothing. */
@Service(Service.Level.APP)
class AgentNoticesService(scope: CoroutineScope) {
  /** The app's one store of looks. The first use reads its file: not on the UI thread. */
  val looks: AgentLooks by lazy { AgentLooks() }

  val notices: AgentNotices = AgentNotices(scope, { looks }, { AgentPrograms.installed(it).second })

  init {
    scope.launch(Dispatchers.IO) {
      val told = HashSet<String>()
      combine(AgentVersionsService.getInstance().versions.newest, AgentStatesService.getInstance().book.all, J3SettingsService.getInstance().values) { newest, ready, values ->
        offersNow(newest, ready, values.agentVersionLook)
      }.collect { all ->
        // Also one of which nothing is known any more: what was offered goes with it.
        told += all.keys
        for (id in told) all[id].let { now -> notices.offered(id, now?.offer, now?.installed, now?.stable == true) }
      }
    }
    scope.launch(Dispatchers.IO) {
      val store = j3.sessions.ThreadSessions.getInstance().store
      store.changes.collect { changed ->
        val agentId = notices.threads()[changed] ?: return@collect
        if (isOver(store.get(changed), agentId)) notices.threadLeft(changed)
      }
    }
  }

  companion object {
    fun getInstance(): AgentNoticesService = service()
  }
}

/** What a row would offer for an agent, over which version, and whether it is of the stable channel. */
internal data class OfferNow(val offer: Offer?, val installed: String?, val stable: Boolean)

/** By agent id, what the rows offer with [newest] and [ready], for each agent of which a newest version is known. [on]: the switch. */
internal fun offersNow(newest: Map<String, Newest>, ready: Map<String, j3.agents.Readiness>, on: Boolean): Map<String, OfferNow> = newest.mapValues { (id, each) ->
  val cli = ready[id]?.cli
  OfferNow(offerOf(cli, each, on), cli?.version, each.place?.channel == Channel.STABLE)
}

/** Whether [thread] says nothing more of the agent [agentId]: it is gone, settled or archived, or has another agent. */
internal fun isOver(thread: j3.threads.J3Thread?, agentId: String): Boolean =
  thread == null || thread.state == ThreadState.SETTLED || thread.archivedAt != null || gateId(thread.agentId) != agentId
