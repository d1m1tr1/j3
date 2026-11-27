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
) {
  private val _checks = MutableStateFlow<Map<String, AgentCheck>>(emptyMap())

  /** By agent id. An agent that was never asked about is not in it. */
  val checks: StateFlow<Map<String, AgentCheck>> = _checks

  private val lock = Any()

  /** The definition each running question is about. */
  private val running = HashMap<String, AgentDefinition>()

  /** Asks about the agent [only], or about every agent. An agent that is no longer set up leaves [checks]. */
  fun refresh(only: String? = null) {
    val now = agents()
    val ids = now.map { it.id }.toSet()
    _checks.update { known -> known.filterKeys { it in ids } }
    for (definition in now) {
      if (only != null && definition.id != only) continue
      synchronized(lock) {
        if (definition.id in running) return@synchronized
        running[definition.id] = definition
        _checks.update { it + (definition.id to AgentCheck.Checking) }
        scope.launch(Dispatchers.IO) { ask(definition) }.invokeOnCompletion { synchronized(lock) { running.remove(definition.id, definition) } }
      }
    }
  }

  private suspend fun ask(definition: AgentDefinition) {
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
    synchronized(lock) {
      running.remove(definition.id, definition)
      // An agent that was taken out meanwhile gets no entry back.
      if (agents().any { it.id == definition.id }) _checks.update { it + (definition.id to AgentCheck.Known(state)) }
    }
  }
}

/** The app's one [AgentStates]. */
@Service(Service.Level.APP)
class AgentStatesService(scope: CoroutineScope) {
  val states = AgentStates(scope, { AgentProbe().probe(it) })

  companion object {
    fun getInstance(): AgentStatesService = service()
  }
}
