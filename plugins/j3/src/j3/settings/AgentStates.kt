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

  /** One question that runs: what it is about. Each question is another object, also for the same agent. */
  private class Asking(val definition: AgentDefinition)

  /** The question that runs for each agent. */
  private val running = HashMap<String, Asking>()

  /** Asks about the agent [only], or about every agent. An agent that is no longer set up leaves [checks]. */
  fun refresh(only: String? = null) {
    val now = agents()
    val ids = now.map { it.id }.toSet()
    _checks.update { known -> known.filterKeys { it in ids } }
    for (definition in now) {
      if (only == null || definition.id == only) start(definition)
    }
  }

  private fun start(definition: AgentDefinition) {
    synchronized(lock) {
      // One question per agent at a time. One that runs for an agent as it was set up before is followed by a new one when it ends.
      if (definition.id in running) return
      val asking = Asking(definition)
      running[definition.id] = asking
      _checks.update { it + (definition.id to AgentCheck.Checking) }
      // The marker is taken back by the question it belongs to and by no other, also when the question never ran.
      scope.launch(Dispatchers.IO) { ask(asking) }.invokeOnCompletion { synchronized(lock) { running.remove(definition.id, asking) } }
    }
  }

  private suspend fun ask(asking: Asking) {
    val definition = asking.definition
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
      when {
        // Taken out meanwhile: it gets no entry back.
        current == null -> null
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
  val states = AgentStates(scope, { AgentProbe().probe(it) })

  companion object {
    fun getInstance(): AgentStatesService = service()
  }
}
