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
data class VersionNotice(val agentId: String, val version: String, val installed: String, val threadId: String, val stable: Boolean,
                         /** The program that it is offered for. */ val program: j3.agents.InstalledProgram? = null)

/** How the update of [agentId] stands that was pressed in a thread: over the version [before], to the [wanted] one (null: not known). */
data class UpdateEnd(
  val agentId: String, val before: String?, val wanted: String?, val kind: Kind,
  /** The version after it; null while it runs, and when it could not be read. */
  val after: String? = null,
  /** The exit code; null when it is not known. */
  val exit: Int? = null,
  /** The program that was updated: `Try again` is for this one and for no other. */
  val program: j3.agents.InstalledProgram? = null,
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
  private class Newer(val version: String, val stable: Boolean, val program: j3.agents.InstalledProgram?) {
    /** The version that is installed, as it was read before the notice; null until then. */
    var installed: String? = null
  }

  /** One reading of the installed version, for [newer] in the thread [owner]. A later one, or a thread that leaves, takes its place. */
  private class Reading(val newer: Newer, val owner: String)

  private class Agent {
    var newer: Newer? = null

    /** The thread that says it. */
    var owner: String? = null
    var reading: Reading? = null

    /** The highest version that the user hid, as far as it is known here: the disk can be behind. */
    var hidden: String? = null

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
   * the order of these calls decides. The thread takes a notice that no thread has, while it is open.
   */
  fun sent(agentId: String, threadId: String) {
    change(agentId) { agent ->
      // It has this agent now: what it said of another one is over.
      letsAll(threadId, but = agentId)
      agent.sent += threadId
      _ends.value[threadId]?.let { if (it.agentId != agentId || it.kind == UpdateEnd.Kind.CHANGED) _ends.value -= threadId }
    }
  }

  /** What is offered for [agentId] by all that is known now; [installed] is the version that it is compared with. Nothing but a newer version has a notice. */
  fun offered(agentId: String, offer: Offer?, installed: String?, stable: Boolean = false, program: j3.agents.InstalledProgram? = null) {
    change(agentId) { agent ->
      val newer = (offer as? Offer.Newer)?.takeIf { installed == null || isLower(installed, it.version) }
      if (newer == null) agent.newer = null
      else {
        val before = agent.newer
        if (before == null || before.version != newer.version || before.stable != stable || before.program?.let { it.path to it.mark.realPath } != program?.let { it.path to it.mark.realPath }) agent.newer = Newer(newer.version, stable, program)
        // Updated by hand to a version between the two.
        else if (before.installed != null && installed != null) before.installed = installed
      }
    }
  }

  /** No look for [agentId] runs any more, and what it found was [offered]: who sent a message until now has no part in what a later look finds. */
  fun lookEnded(agentId: String) = change(agentId) { it.sent.clear() }

  /** The × of the notice of [version]: it is said in no thread any more, also after a new start of j3. A higher one that came meanwhile is not hidden with it. */
  fun hide(agentId: String, version: String) {
    change(agentId) { agent -> agent.hides(version) }
    scope.launch(Dispatchers.IO) { looks().hide(agentId, version) }
  }

  /** The × of the end of an update. One that runs stays. */
  fun hideEnd(threadId: String) = synchronized(lock) { if (_ends.value[threadId]?.kind.let { it != null && it != UpdateEnd.Kind.RUNS }) _ends.value -= threadId }

  /** A thread that sent a message before it was opened can have the notice from now on. */
  fun viewOpened(threadId: String, view: Any) {
    val waits = synchronized(lock) {
      views.getOrPut(threadId) { java.util.Collections.newSetFromMap(java.util.IdentityHashMap()) } += view
      agents.filterValues { threadId in it.sent }.keys.toList()
    }
    for (id in waits) change(id) {}
  }

  /** [view] of the thread closed. With the last one the thread says nothing more of a new version; the end of its update is there when it opens again. */
  fun viewClosed(threadId: String, view: Any) = synchronized(lock) {
    val left = views[threadId] ?: return
    left -= view
    if (left.isNotEmpty()) return
    views -= threadId
    letsAll(threadId)
  }

  /** The thread was settled, archived or deleted, or has another agent now than [agentId]: only what is about that one goes. Null: all. */
  fun threadLeft(threadId: String, agentId: String? = null) = synchronized(lock) {
    if (agentId == null) letsAll(threadId) else agents[agentId]?.let { lets(agentId, it, threadId) }
    _ends.value[threadId]?.let { if (agentId == null || it.agentId == agentId) _ends.value -= threadId }
  }

  /** For a dev run with programs of its own: nothing is known of [agentId], also not what was hidden. */
  internal fun forgetForDev(agentId: String): Unit = synchronized(lock) {
    agents -= agentId
    _notices.value -= agentId
    _ends.value = _ends.value.filterValues { it.agentId != agentId }
  }

  /** The threads that say something here, or wait to, each with the agent that it is about. */
  fun threads(): Map<String, String> = synchronized(lock) {
    HashMap<String, String>().also { all ->
      for ((id, agent) in agents) for (thread in agent.sent + listOfNotNull(agent.owner)) all[thread] = id
      for ((thread, end) in _ends.value) all[thread] = end.agentId
    }
  }

  /** An update of [agentId] begins over [before]; [threadId]: where it was pressed, null for nowhere in a thread. What an earlier one came to is over. */
  fun updateBegins(agentId: String, threadId: String?, before: String?, wanted: String?, program: j3.agents.InstalledProgram? = null) = synchronized(lock) {
    val left = _ends.value.filterValues { it.agentId != agentId }
    _ends.value = if (threadId == null) left else left + (threadId to UpdateEnd(agentId, before, wanted, UpdateEnd.Kind.RUNS, program = program))
  }

  /** That update ended with [exit] (null: not known), and [after] is the version now (null: not read). */
  fun updateEnded(agentId: String, exit: Int?, after: String?) = synchronized(lock) {
    _ends.value = _ends.value.mapValues { (_, end) -> if (end.agentId == agentId && end.kind == UpdateEnd.Kind.RUNS) UpdateEnd.of(end, exit, after) else end }
  }

  private fun Agent.hides(version: String) {
    val before = hidden
    if (before == null || compareVersions(version, before)?.let { it > 0 } != false) hidden = version
  }

  /** A higher version than the hidden one is said again; one that cannot be compared only when it is another one. */
  private fun Agent.isHidden(version: String): Boolean = hidden?.let { hidden -> compareVersions(version, hidden)?.let { it <= 0 } ?: (version == hidden) } == true

  private fun Agent.shown(): Newer? = newer?.takeUnless { isHidden(it.version) }

  /** Under [lock]. The next thread that sends a message takes what [threadId] had of [agent]. */
  private fun lets(id: String, agent: Agent, threadId: String) {
    agent.sent -= threadId
    if (agent.owner != threadId) return
    agent.owner = null
    agent.reading = null
    _notices.value -= id
  }

  /** Under [lock]. */
  private fun letsAll(threadId: String, but: String? = null) {
    for ((id, agent) in agents) {
      if (id != but) lets(id, agent, threadId)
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
  private fun settle(agentId: String, agent: Agent): Reading? {
    val newer = agent.shown()
    if (newer == null) agent.owner = null
    else if (agent.owner == null) {
      // Not one that nobody sees: its last view can close before the press is told here.
      agent.owner = agent.sent.firstOrNull { it in views }
      // Also when it was read for the thread before this one: that can be long ago.
      if (agent.owner != null) newer.installed = null
    }
    val owner = agent.owner
    val asks = if (newer == null || owner == null || newer.installed != null || agent.reading?.newer === newer) null else Reading(newer, owner)
    if (asks != null || newer == null || owner == null) agent.reading = asks
    show(agentId, agent)
    return asks
  }

  /** Under [lock]. */
  private fun show(agentId: String, agent: Agent) {
    val newer = agent.shown()
    val owner = agent.owner
    val has = newer?.installed
    val notice = if (newer == null || owner == null || has == null) null else VersionNotice(agentId, newer.version, has, owner, newer.stable, newer.program)
    _notices.value = if (notice == null) _notices.value - agentId else _notices.value + (agentId to notice)
  }

  /** Reads what is installed, and what the user hid, before a new version is shown. */
  private suspend fun read(agentId: String, reading: Reading) {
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
      val agent = agents[agentId] ?: return
      hidden?.let { agent.hides(it) }
      if (agent.reading !== reading) return
      agent.reading = null
      // Not lower any more, or not known: there is nothing to say.
      if (now == null || !isLower(now, reading.newer.version)) agent.newer = null
      else reading.newer.installed = now
      if (agent.shown() == null) agent.owner = null
      show(agentId, agent)
    }
  }

  private fun isLower(version: String, than: String): Boolean = compareVersions(version, than)?.let { it < 0 } == true
}

/** The app's [AgentNotices], told of what is offered and of the threads. Making it reads nothing. */
@Service(Service.Level.APP)
class AgentNoticesService(scope: CoroutineScope) {
  /** The app's one store of looks. The first use reads its file: not on the UI thread. */
  val looks: AgentLooks get() = looksForDev ?: own
  private val own by lazy { AgentLooks() }

  /** Stands in for the app's store in a dev run, which begins with no look. */
  @Volatile internal var looksForDev: AgentLooks? = null

  val notices: AgentNotices = AgentNotices(scope, { looks }, { AgentPrograms.installed(it).second })

  private val told = HashSet<String>()

  /** Tells [notices] what is offered by all that is known at this moment: of two calls the later one never brings something older. */
  fun tellOffers() = synchronized(told) {
    val all = offersNow(AgentVersionsService.getInstance().versions.newest.value, AgentStatesService.getInstance().book.all.value, J3SettingsService.getInstance().values.value.agentVersionLook)
    // Also one of which nothing is known any more: what was offered goes with it.
    told += all.keys
    for (id in told) all[id].let { now -> notices.offered(id, now?.offer, now?.installed, now?.stable == true, now?.program) }
  }

  init {
    scope.launch(Dispatchers.IO) {
      combine(AgentVersionsService.getInstance().versions.newest, AgentStatesService.getInstance().book.all, J3SettingsService.getInstance().values) { _, _, _ -> }.collect { tellOffers() }
    }
    scope.launch(Dispatchers.IO) {
      val store = j3.sessions.ThreadSessions.getInstance().store
      // The revision misses no last change. There is nearly always nothing to look at.
      store.revision.collect { for ((id, agentId) in notices.threads()) if (isOver(store.get(id), agentId)) notices.threadLeft(id, agentId) }
    }
  }

  companion object {
    fun getInstance(): AgentNoticesService = service()
  }
}

/** What a row would offer for an agent, over which version, and whether it is of the stable channel. */
internal data class OfferNow(val offer: Offer?, val installed: String?, val stable: Boolean, val program: j3.agents.InstalledProgram? = null)

/** By agent id, what the rows offer with [newest] and [ready], for each agent of which a newest version is known. [on]: the switch. */
internal fun offersNow(newest: Map<String, Newest>, ready: Map<String, j3.agents.Readiness>, on: Boolean): Map<String, OfferNow> = newest.mapValues { (id, each) ->
  val cli = ready[id]?.cli
  OfferNow(offerOf(cli, each, on), cli?.version, each.place?.channel == Channel.STABLE, cli?.program)
}

/** Whether [thread] says nothing more of the agent [agentId]: it is gone, settled or archived, or has another agent. */
internal fun isOver(thread: j3.threads.J3Thread?, agentId: String): Boolean =
  thread == null || thread.state == ThreadState.SETTLED || thread.archivedAt != null || gateId(thread.agentId) != agentId
