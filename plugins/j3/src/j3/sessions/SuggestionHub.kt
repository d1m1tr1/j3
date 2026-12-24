package j3.sessions

import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap

/** What the threads of the app share about the suggested next message. [on] is the user's switch. */
class SuggestionHub(val on: StateFlow<Boolean>) {
  /** The agents that proposed something by themselves since j3 started. */
  private val own: MutableSet<String> = ConcurrentHashMap.newKeySet()

  /** The agent [agentId] proposed a next message by itself: from here on j3 waits for it, and asks nobody else in its place. */
  fun proposedItself(agentId: String) {
    own += agentId
  }

  /** Whether the agent [agentId] proposed one since j3 started. */
  fun proposes(agentId: String): Boolean = agentId in own

  /** Whether the box waits a moment for the agent [agentId]: Claude Code does it from its first reply on, any other once it did it. */
  fun waitsFor(agentId: String): Boolean = agentId == j3.agents.AgentDefinitions.claude.id || proposes(agentId)
}
