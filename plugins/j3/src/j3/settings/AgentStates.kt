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
 * What j3 last found out about each agent. An agent is asked when a page that shows it opens and when the user
 * asks, never on a timer. One question per agent runs at a time: asking again while one runs starts no second one.
 * [probe] sends no prompt and runs off the UI thread.
 */
class AgentStates(
  private val scope: CoroutineScope, private val probe: suspend (AgentDefinition) -> AgentState,
  private val agents: () -> List<AgentDefinition> = AgentDefinitions::all,
  /** Looks for the vendor's program of an agent; null for an agent that has none of its own. It sends nothing. */
  private val cli: suspend (AgentDefinition) -> CliInfo? = { null },
  private val note: (AgentDefinition) -> String? = { null },
) {
  private val _clis = MutableStateFlow<Map<String, CliInfo>>(emptyMap())

  /** The vendor's program of each agent that has one, as it was last found; by agent id. */
  val clis: StateFlow<Map<String, CliInfo>> = _clis

  private val _checks = MutableStateFlow<Map<String, AgentCheck>>(emptyMap())

  /** By agent id. An agent that was never asked about is not in it. */
  val checks: StateFlow<Map<String, AgentCheck>> = _checks

  private val lock = Any()

  /** One question that runs: what it is about. Each question is another object, also for the same agent. */
  private class Asking(val definition: AgentDefinition)

  /** The question that runs for each agent. */
  private val running = HashMap<String, Asking>()

  /**
   * Asks about the agent [only], or about every agent. An agent that is no longer set up leaves [checks]. Asked
   * [anew], an agent whose question runs is asked once more when that one ends: what it is asked with has changed.
   * Only the agents never asked about, with [unasked]: a picker that opens asks so, and many pickers ask each agent once.
   */
  fun refresh(only: String? = null, anew: Boolean = false, unasked: Boolean = false) {
    val now = agents()
    val ids = now.map { it.id }.toSet()
    _checks.update { known -> known.filterKeys { it in ids } }
    _clis.update { known -> known.filterKeys { it in ids } }
    for (definition in now) {
      if (only == null || definition.id == only) start(definition, anew, unasked)
    }
  }

  /** The agents that were asked about anew while a question of theirs ran: each is asked once more when it ends. */
  private val again = HashSet<String>()

  private fun start(definition: AgentDefinition, anew: Boolean = false, unasked: Boolean = false) {
    synchronized(lock) {
      // Asked under the lock: two pickers that open at once ask an agent once.
      if (unasked && definition.id in _checks.value) return
      // One question per agent at a time. One that runs for an agent as it was set up before is followed by a new one when it ends.
      if (definition.id in running) {
        if (anew) again += definition.id
        return
      }
      val asking = Asking(definition)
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
    // An adapter that is fetched first: the row says so while the check waits for it.
    try { note(definition) } catch (_: Exception) { null }?.let { said ->
      synchronized(lock) { if (running[definition.id] === asking) _checks.update { it + (definition.id to AgentCheck.Fetching(said)) } }
    }
    val state = try {
      probe(definition)
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (_: Exception) {
      // Not the words of the failure: they are the program's own and could hold a key.
      AgentState(false, null, null, "could not be checked")
    }
    val next = synchronized(lock) {
      running.remove(definition.id, asking)
      val current = agents().firstOrNull { it.id == definition.id }
      val anew = again.remove(definition.id)
      when {
        // Taken out meanwhile: it gets no entry back.
        current == null -> null
        // Asked anew meanwhile: this answer is of what was asked before, and the agent is asked once more.
        anew -> current
        // The same agent as it was asked about.
        current === definition -> {
          _checks.update { it + (definition.id to AgentCheck.Known(state)) }
          null
        }
        // Set up anew meanwhile, with another command: the answer is about the old one. The new one is asked.
        else -> current
      }
    }
    if (next != null) start(next)
  }
}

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
    note = { definition -> (definition.probe as? j3.agents.ProbeWay.Handshake)?.let { way -> way.fetching(way.env()) } },
  )

  companion object {
    fun getInstance(): AgentStatesService = service()
  }
}
