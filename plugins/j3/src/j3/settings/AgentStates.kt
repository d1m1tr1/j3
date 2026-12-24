package j3.settings

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import j3.agents.AGENT_GATE
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentProbe
import j3.agents.AgentState
import j3.agents.ProgramFound
import j3.agents.ReadinessBook
import j3.agents.gateId
import j3.agents.minimumOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What j3 last found out about each agent. An agent is looked at when a page that shows it opens ([look]: its
 * program on the disk, its `--version` and its `--help`; nothing is started in its agent mode), and asked by a
 * handshake ([probe]) only when the user presses for that agent: Try again, Check Again, and after a sign-in or an
 * update the user ran. Never on a timer. One question per agent runs at a time: asking again while one runs starts
 * no second one. Neither sends a prompt or fetches anything, and both run off the UI thread.
 */
class AgentStates(
  private val scope: CoroutineScope, private val probe: suspend (AgentDefinition) -> AgentState,
  private val agents: () -> List<AgentDefinition> = AgentDefinitions::all,
  /** Looks for the vendor's program of an agent; null for an agent that has none of its own. It sends nothing. */
  private val cli: suspend (AgentDefinition) -> CliInfo? = { null },
  /** What a page that opens finds out: nothing of the agent is started in its agent mode. */
  private val look: suspend (AgentDefinition) -> AgentState = probe,
  /** The located programs that are looked for: those of a page of the settings that has not stored them; null: the stored ones. */
  val held: List<AgentProgram>? = null,
  /** Where the answers go. A page of the settings with programs of its own has a book of its own. */
  val book: ReadinessBook = ReadinessBook(),
) {
  /** Ends with [close]: no answer that comes later is taken. */
  private val alive = SupervisorJob(scope.coroutineContext[Job])

  private val _clis = MutableStateFlow<Map<String, CliInfo>>(emptyMap())

  /** The vendor's program of each agent that has one, as it was last found; by agent id. */
  val clis: StateFlow<Map<String, CliInfo>> = _clis

  private val _checks = MutableStateFlow<Map<String, AgentCheck>>(emptyMap())

  /** By agent id. An agent that was never asked about is not in it. */
  val checks: StateFlow<Map<String, AgentCheck>> = _checks

  private val lock = Any()

  /** One question that runs: what it is about, and whether it is a handshake. Each question is another object, also for the same agent. */
  private class Asking(val definition: AgentDefinition, val handshake: Boolean, /** How often the agent had been set up with another program when this began ([times]). */ val time: Int)

  /** By agent, how often it was asked anew with another program: a handshake that began before the last time says nothing of the program of now. */
  private val times = HashMap<String, Int>()

  /** What a handshake found out of each agent in this run, with the agent as it was set up then: a later look keeps it while the program is there. */
  private val shaken = HashMap<String, Shaken>()

  /** What a handshake found out: [state] of the agent as it was set up then ([of]), run by [program]. */
  private class Shaken(val of: AgentDefinition, val program: ProgramFound?, val state: AgentState)

  /** The question that runs for each agent. */
  private val running = HashMap<String, Asking>()

  /**
   * Asks about the agent [only], or about every agent. An agent that is no longer set up leaves [checks]. Asked
   * [anew], an agent whose question runs is asked once more when that one ends: what it is asked with has changed.
   * Only the agents never asked about, with [unasked]: a picker that opens asks so, and many pickers ask each agent once.
   * With [handshake] the agent's program is started and asked who it is: only for a press of the user's about that agent.
   */
  fun refresh(only: String? = null, anew: Boolean = false, unasked: Boolean = false, handshake: Boolean = false) {
    if (!alive.isActive) return
    val now = agents()
    val ids = now.map { it.id }.toSet()
    (book.all.value.keys - ids).forEach(book::forget)
    _checks.update { known -> known.filterKeys { it in ids } }
    _clis.update { known -> known.filterKeys { it in ids } }
    for (definition in now) {
      if (only != null && definition.id != only) continue
      start(definition, anew, unasked, handshake)
    }
  }

  /** The agents that were asked about anew while a question of theirs ran: each is asked once more when it ends, by a handshake when one of the asks was one. */
  private val again = HashMap<String, Boolean>()

  private fun start(definition: AgentDefinition, anew: Boolean = false, unasked: Boolean = false, handshake: Boolean = false) {
    synchronized(lock) {
      // Asked under the lock: two pickers that open at once ask an agent once.
      if (unasked && definition.id in _checks.value) return
      // Asked anew without a handshake: what it is asked with has changed, and what a handshake said of the other
      // program is not of this one. Under the same lock as the start: a handshake that ends now is of the time before.
      if (anew && !handshake) forget(definition.id)
      // One question per agent at a time. One that runs for an agent as it was set up before is followed by a new one when it ends.
      val runs = running[definition.id]
      if (runs != null) {
        // A press for a handshake while a look runs is not lost: the agent is asked once more, by a handshake.
        if (anew || (handshake && !runs.handshake)) again[definition.id] = handshake || again[definition.id] == true
        return
      }
      val asking = Asking(definition, handshake, times[definition.id] ?: 0)
      running[definition.id] = asking
      _checks.update { it + (definition.id to AgentCheck.Checking) }
      // The marker is taken back by the question it belongs to and by no other, also when the question never ran.
      scope.launch(Dispatchers.IO + alive) { ask(asking) }.invokeOnCompletion { synchronized(lock) { running.remove(definition.id, asking) } }
    }
  }

  private suspend fun ask(asking: Asking) {
    val definition = asking.definition
    val ticket = book.ticket()
    // The vendor's program first: it is found in a moment, and the row needs it with the handshake's answer.
    val found = try {
      cli(definition)
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (_: Exception) {
      null
    }
    // Kept only for the agent as it is set up now: one that went, or was set up anew meanwhile, gets no entry from this look.
    val program = found?.found(definition.id)
    if (found != null && program != null) taken {
      // Asked anew with another program meanwhile: this one is not the agent's any more.
      if (agents().none { it === definition } || asking.time != (times[definition.id] ?: 0)) return@taken
      _clis.update { it + (definition.id to found) }
      book.found(definition.id, program, found.version, minimumOf(definition.id), found.updates, found.updatesOff, ticket)
    }
    val state = try {
      if (asking.handshake) probe(definition) else look(definition)
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (_: Exception) {
      // Not the words of the failure: they are the program's own and could hold a key.
      AgentState(false, null, null, "could not be checked")
    }
    var onceMore = false
    val next = synchronized(lock) {
      running.remove(definition.id, asking)
      val current = agents().firstOrNull { it.id == definition.id }
      val anew = again.remove(definition.id)
      // Asked once more as it was last asked for; an agent set up anew under a handshake gets its handshake.
      onceMore = anew ?: asking.handshake
      when {
        // Taken out meanwhile: it gets no entry back.
        current == null -> null
        // Asked anew meanwhile: this answer is of what was asked before, and the agent is asked once more.
        anew != null -> current
        // The same agent as it was asked about.
        current === definition -> {
          if (asking.handshake && asking.time == (times[definition.id] ?: 0)) shaken[definition.id] = Shaken(definition, program, state)
          // A look that finds the program as a handshake of this run left it says nothing newer of its sign-in: what the handshake
          // found out stays. Another file, also at the same path, can be of another installation.
          val kept = shaken[definition.id]?.takeIf { !asking.handshake && it.of === definition && it.program == program && state == LOOKED_FOUND }?.state
          if (!asking.handshake && kept == null) shaken.remove(definition.id)
          taken {
            _checks.update { it + (definition.id to AgentCheck.Known(kept ?: state)) }
            book.checked(definition.id, kept ?: state, ticket, program)
          }
          null
        }
        // Set up anew meanwhile, with another command: the answer is about the old one. The new one is asked.
        else -> current
      }
    }
    if (next != null) start(next, handshake = onceMore)
  }

  /** Runs [write] unless this was closed: one step with [close]. */
  private fun taken(write: () -> Unit) = synchronized(lock) { if (alive.isActive) write() }

  /** Nothing is asked any more, and what still runs is stopped. */
  fun close() {
    synchronized(lock) { alive.cancel() }
    ended()
  }

  /** Told once this was closed. */
  internal var ended: () -> Unit = {}

  /**
   * Takes over what [other] knows of each agent whose program is the same here: the page need not ask it again. [stored]
   * are the programs of the settings.
   */
  fun takeFrom(other: AgentStates, stored: List<AgentProgram>) {
    fun same(id: String) = programOf(held ?: stored, id) == programOf(other.held ?: stored, id)
    val (checks, clis, theirs) = synchronized(other.lock) { Triple(other._checks.value, other._clis.value, HashMap(other.shaken)) }
    synchronized(lock) {
      val known = checks.filter { (id, check) -> check is AgentCheck.Known && same(id) }
      _checks.update { known + it }
      _clis.update { clis.filterKeys { id -> id in known } + it }
      for ((id, said) in theirs) if (id in known) shaken.putIfAbsent(id, said)
      for (id in known.keys) other.book.all.value[id]?.let(book::put)
    }
  }

  /** Forgets what a handshake found out of the agent [id]: it is set up with another program now. Under [lock]. */
  private fun forget(id: String) {
    shaken.remove(id)
    times[id] = (times[id] ?: 0) + 1
  }
}

/** What a look says of a program that is there and has an agent mode: its sign-in was not asked. */
private val LOOKED_FOUND = AgentState(true, null, null, j3.agents.SIGN_IN_NOT_CHECKED)

/** The app's [AgentStates], and those of the pages of the settings that hold a program they have not stored. */
@Service(Service.Level.APP)
class AgentStatesService(private val scope: CoroutineScope) {
  /** What is ready, for all of j3: rows, pickers, reviews and new threads read it. */
  val book: ReadinessBook = ReadinessBook()

  val states: AgentStates = statesOf(null, book)

  private val pages = CopyOnWriteArrayList<AgentStates>()

  /** The programs of the settings. A place for a test, which has no settings of the app. */
  internal var stored: () -> List<AgentProgram> = { J3SettingsService.getInstance().values.value.agentPrograms }

  private fun statesOf(held: List<AgentProgram>?, book: ReadinessBook): AgentStates = AgentStates(
    // An update cuts a check off, and it runs again after it.
    scope, { AGENT_GATE.check(gateId(it.id)) { _ -> AgentProbe().probe(it, held) } }, cli = { j3.agents.AgentPrograms.finder.cli(it.id, held) },
    look = { AGENT_GATE.check(gateId(it.id)) { _ -> AgentProbe().look(it, held) } }, held = held, book = book,
  )

  /**
   * The states for a page of the settings that holds the programs [held] and has not stored them. It begins with what
   * [from] knows of the agents whose program is the same. The page ends it with [AgentStates.close]; nothing of it
   * goes to [book].
   */
  fun forPage(held: List<AgentProgram>, from: AgentStates = states): AgentStates {
    val made = statesOf(held, ReadinessBook())
    made.takeFrom(from, stored())
    made.ended = { pages -= made }
    pages += made
    return made
  }

  /**
   * What is known of each agent, once [enough] is, for [limitMs] at most: the agents that were never looked for are
   * looked for first. It starts none in its agent mode.
   */
  suspend fun looked(limitMs: Long = 15_000, enough: (Map<String, j3.agents.Readiness>) -> Boolean): Map<String, j3.agents.Readiness> {
    states.refresh(unasked = true)
    return withTimeoutOrNull(limitMs) { book.all.first(enough) } ?: book.all.value
  }

  /**
   * The agents were stored anew, with other programs for [ids]: what was known of the ones before says nothing of these.
   * All the others are looked at again, for the app and for the open pages: an agent of the user's own can have another
   * command. What was checked of an agent that is the same stays.
   */
  fun programsChanged(ids: Collection<String>) {
    for (id in ids) {
      book.forget(id)
      states.refresh(id, anew = true)
    }
    for (each in listOf(states) + pages) each.refresh()
  }

  /** The program of [agentId] can be another one now: it is looked at, for the app and for each page. The agent is not started for that. */
  fun lookAnew(agentId: String) {
    for (each in listOf(states) + pages) each.refresh(agentId, anew = true)
  }

  /** The program of [agentId] can be another one or signed in now, by an act of the user's: it is asked, for the app and for each page. */
  fun askAnew(agentId: String) {
    for (each in listOf(states) + pages) each.refresh(agentId, anew = true, handshake = true)
  }

  private val _signIns = kotlinx.coroutines.flow.MutableStateFlow<Map<String, SignedIn>>(emptyMap())

  /** By agent, what the handshake said before the user's last sign-in in a terminal: the row says what changed. */
  val signIns: StateFlow<Map<String, SignedIn>> = _signIns

  fun signedInBefore(agentId: String, before: SignedIn) {
    _signIns.update { it + (agentId to before) }
  }

  companion object {
    fun getInstance(): AgentStatesService = service()
  }
}
