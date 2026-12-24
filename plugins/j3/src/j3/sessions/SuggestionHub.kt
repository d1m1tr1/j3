package j3.sessions

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** The message box of a thread in one window: whether it is in sight, whether its window has the focus, and whether there is nothing in it. */
data class BoxView(val shown: Boolean, val focused: Boolean, val empty: Boolean)

/** What the threads of the app share about the suggested next message. [on] is the user's switch. */
class SuggestionHub(
  val on: StateFlow<Boolean>,
  /** j3's own requests, for agents that propose nothing by themselves. Null: none are made. */
  val requests: SuggestionRequests? = null,
  /** How long after a reply a request waits. */
  val pauseMs: Long = SuggestionRequests.PAUSE_MS,
  /** The switch as it is at this moment. [on] can be told of a press a moment later. */
  private val switch: () -> Boolean = { on.value },
) {
  /** Whether the user lets the suggestions be, asked where something would go to an agent. */
  val isOn: Boolean get() = on.value && switch()

  private val _asking = MutableStateFlow<Map<String, String>>(emptyMap())

  /** The threads whose agent runs and was told at its start that it may propose: the id of the agent by that of the thread. It goes on until it starts again. */
  val asking: StateFlow<Map<String, String>> = _asking

  fun asks(threadId: String, agentId: String): Unit = _asking.update { it + (threadId to agentId) }
  fun asksNoMore(threadId: String): Unit = _asking.update { it - threadId }

  /** The agents that proposed something by themselves since j3 started. */
  private val _own = MutableStateFlow<Set<String>>(emptySet())
  val own: StateFlow<Set<String>> = _own

  /** The agent [agentId] proposed a next message by itself: from here on j3 waits for it, and asks nobody else in its place. */
  fun proposedItself(agentId: String) {
    _own.update { it + agentId }
  }

  /** Whether the agent [agentId] proposed one since j3 started. */
  fun proposes(agentId: String): Boolean = agentId in _own.value

  /** Whether the box waits a moment for the agent [agentId]: Claude Code does it from its first reply on, any other once it did it. */
  fun waitsFor(agentId: String): Boolean = agentId == j3.agents.AgentDefinitions.claude.id || proposes(agentId)
}
