package j3.settings

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentProbe
import j3.agents.AgentState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
) {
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
  private val shaken = HashMap<String, Pair<AgentDefinition, AgentState>>()

  /** The question that runs for each agent. */
  private val running = HashMap<String, Asking>()

  /**
   * Asks about the agent [only], or about every agent. An agent that is no longer set up leaves [checks]. Asked
   * [anew], an agent whose question runs is asked once more when that one ends: what it is asked with has changed.
   * Only the agents never asked about, with [unasked]: a picker that opens asks so, and many pickers ask each agent once.
   * With [handshake] the agent's program is started and asked who it is: only for a press of the user's about that agent.
   */
  fun refresh(only: String? = null, anew: Boolean = false, unasked: Boolean = false, handshake: Boolean = false) {
    val now = agents()
    val ids = now.map { it.id }.toSet()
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
      scope.launch(Dispatchers.IO) { ask(asking) }.invokeOnCompletion { synchronized(lock) { running.remove(definition.id, asking) } }
    }
  }

  private suspend fun ask(asking: Asking) {
    val definition = asking.definition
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
    if (found != null && agents().any { it === definition }) _clis.update { it + (definition.id to found) }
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
          if (asking.handshake && asking.time == (times[definition.id] ?: 0)) shaken[definition.id] = definition to state
          // A look that finds the program as a handshake of this run left it says nothing newer of its sign-in: what the handshake found out stays.
          val kept = shaken[definition.id]?.takeIf { (of, _) -> !asking.handshake && of === definition && state == LOOKED_FOUND }?.second
          if (!asking.handshake && kept == null) shaken.remove(definition.id)
          _checks.update { it + (definition.id to AgentCheck.Known(kept ?: state)) }
          null
        }
        // Set up anew meanwhile, with another command: the answer is about the old one. The new one is asked.
        else -> current
      }
    }
    if (next != null) start(next, handshake = onceMore)
  }

  /** Forgets what a handshake found out of the agent [id]: it is set up with another program now. Under [lock]. */
  private fun forget(id: String) {
    shaken.remove(id)
    times[id] = (times[id] ?: 0) + 1
  }
}

/** What a look says of a program that is there and has an agent mode: its sign-in was not asked. */
private val LOOKED_FOUND = AgentState(true, null, null, j3.agents.SIGN_IN_NOT_CHECKED)

/** The app's one [AgentStates]. */
@Service(Service.Level.APP)
class AgentStatesService(scope: CoroutineScope) {
  /**
   * The located programs a page of the settings holds and has not stored yet: an agent is looked for with these
   * while the page is open. Null for none: then with the ones of the settings.
   */
  @Volatile
  var held: List<AgentProgram>? = null
    set(value) {
      field = value
      // The handshake of a check runs with the same programs as the look for the vendor's program.
      j3.agents.AgentDefinitions.heldPrograms = value
    }

  private fun located(agentId: String): String? = programOf(held ?: J3SettingsService.getInstance().values.value.agentPrograms, agentId)

  private val _signIns = kotlinx.coroutines.flow.MutableStateFlow<Map<String, SignedIn>>(emptyMap())

  /** By agent, what the handshake said before the user's last sign-in in a terminal: the row says what changed. */
  val signIns: StateFlow<Map<String, SignedIn>> = _signIns

  fun signedInBefore(agentId: String, before: SignedIn) {
    _signIns.update { it + (agentId to before) }
  }

  val states = AgentStates(
    scope, { AgentProbe().probe(it) }, cli = { AgentProbe().cli(it.id, j3.agents.agentEnv(), located(it.id)) },
    look = { AgentProbe().look(it) },
  )

  companion object {
    fun getInstance(): AgentStatesService = service()
  }
}
