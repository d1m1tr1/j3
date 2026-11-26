package j3.agents

import j3.agents.replay.ReplayAgent
import kotlinx.coroutines.CoroutineScope

/** An agent j3 can start a thread with. [connect] makes a new, not yet started connection living in the given scope. */
class AgentDefinition(val id: String, val name: String, val connect: (CoroutineScope) -> AgentConnection)

object AgentDefinitions {
  /** Plays recorded turns. Costs nothing; used for trying the app out and for tests. */
  val replay = AgentDefinition("replay", "Replay") { ReplayAgent.connect(it) }

  fun all(): List<AgentDefinition> = listOf(replay)

  fun byId(id: String): AgentDefinition? = all().firstOrNull { it.id == id }
}
