package j3.threads

import j3.usage.ThreadUsage
import kotlinx.serialization.Serializable

/** Which program an agent is: its [id], and for an agent the user added a fingerprint of its [command], as [j3.agents.KnownModels] makes it. */
@Serializable
data class AgentIdentity(val id: String, val command: String? = null)

/** One closed segment of a thread: the session of one agent, with what that session cost and the limits it last reported. */
@Serializable
data class AgentSegment(val number: Int, val agent: AgentIdentity, val agentName: String, val usage: ThreadUsage? = null)

/** How a limit had ended the last turn of an agent. */
@Serializable
data class LimitedState(val limitedUntil: Long? = null, val limitDismissed: Boolean = false, val problem: String? = null)

/**
 * The agent before a change of agent that is not delivered yet: the way back to it, with what its own session needs.
 * [tried] says that a message went to the new agent and was refused.
 */
@Serializable
data class PreviousAgent(
  val agent: AgentIdentity, val agentName: String, val segment: Int, val sessionId: String? = null,
  val modelId: String? = null, val modelUnlisted: Boolean = false, val effortId: String? = null,
  val permissionMode: j3.permissions.PermissionMode = j3.permissions.PermissionMode.SUPERVISED,
  val modeBeforePlan: j3.permissions.PermissionMode? = null,
  /** The mode that the change of agent gave the thread. */
  val switchedMode: j3.permissions.PermissionMode = j3.permissions.PermissionMode.SUPERVISED,
  val usage: ThreadUsage? = null, val handoffDue: Boolean = false, val limited: LimitedState? = null, val tried: Boolean = false,
  /** Pending session name for the previous agent's own session (#99); sent only if the user returns. */
  val nameToSend: NameToSend? = null,
)

/** How far the text of a [SentHandover] got. */
@Serializable
enum class HandoverState {
  /** On the disk, and not known to have left j3. */
  OFFERED,

  /** On its way to the agent. Whether the agent has it is not known. */
  SENT,

  /** The agent worked on the message that carried it. */
  TAKEN,
}

/**
 * The conversation that went to an agent in front of a message: the exact [text], and how far it got ([state]). It
 * belongs to one [segment] and one [attempt]. [to] is who got it, in the words of the chat. The text is the user's
 * conversation: it is in no log, and so not in [toString].
 */
@Serializable
data class SentHandover(
  val segment: Int = 0, val attempt: String = "", val agentId: String = "", val agentName: String = "", val to: String = "",
  val text: String = "", val state: HandoverState = HandoverState.SENT,
) {
  override fun toString(): String = "SentHandover(segment=$segment, attempt=$attempt, agentId=$agentId, state=$state, ${text.length} characters)"
}

/** The number of the turn that the row [key] belongs to: `t4-u`, `t4-o1-m0`. Null for a row of no turn. */
fun turnNumberOf(key: String): Int? = TURN.find(key)?.groupValues?.get(1)?.toIntOrNull()

private val TURN = Regex("^(?:setup-)?t(\\d+)(?:-|$)")

/** The agent that started turn [item], as the turn stores it; null for a row that starts no turn, and in an older file. */
private fun storedAgent(item: TranscriptItem): String? = when (item) {
  is TranscriptItem.UserMessage -> item.agentId.takeUnless { item.steer }
  is TranscriptItem.FromThread -> item.agentId.takeUnless { item.steer }
  else -> null
}

/**
 * Whether more than one agent did turns of [thread]: the chat names them then. While its first change waits for a message
 * only one did. While a later one waits, the agent that is left counts too, also when it is the first one's turn again.
 */
fun hadAgents(thread: J3Thread): Boolean =
  thread.segments.isNotEmpty() && (thread.segments.map { it.agent.id } + listOfNotNull(thread.previous?.agent?.id) + thread.agentId).distinct().size > 1

/**
 * The agent of the turns that store none: they are older than the first change of agent. While a change waits for its
 * first message, [J3Thread.previous] is the agent of those turns.
 */
private fun firstAgent(thread: J3Thread): String = thread.segments.minByOrNull { it.number }?.agent?.id ?: thread.previous?.agent?.id ?: thread.agentId

/** The id of the agent that did turn [turn] of [thread]. [items] is the whole transcript: a turn that a rewind hid still has its agent. */
fun agentOfTurn(items: List<TranscriptItem>, turn: Int, thread: J3Thread): String =
  items.firstNotNullOfOrNull { item -> storedAgent(item)?.takeIf { turnNumberOf(item.key) == turn } } ?: firstAgent(thread)

/** [agentOfItem] for many rows of one transcript, which is read once. */
fun agentsOfTurns(items: List<TranscriptItem>, thread: J3Thread): (key: String) -> String? {
  val stored = HashMap<Int, String>()
  for (item in items) storedAgent(item)?.let { agent -> turnNumberOf(item.key)?.let { stored.putIfAbsent(it, agent) } }
  val first = firstAgent(thread)
  return { key -> turnNumberOf(key)?.let { stored[it] ?: first } }
}

/** The id of the agent whose row [key] is. A turn that the agent started by itself is of the turn it follows. Null for a row of no turn. */
fun agentOfItem(items: List<TranscriptItem>, key: String, thread: J3Thread): String? = turnNumberOf(key)?.let { agentOfTurn(items, it, thread) }

/** The turns that the agent [agentId] did: the [first] and the [last] as the thread counts them, and how many ([count]). Other agents can have turns between. */
data class AgentTurns(val agentId: String, val first: Int, val last: Int, val count: Int)

/** Who did the turns of [visible], the agent of the oldest turn first. A turn has the number that the thread shows for it. */
fun turnsOfAgents(visible: List<TranscriptItem>, thread: J3Thread): List<AgentTurns> {
  val made = LinkedHashMap<String, AgentTurns>()
  val first = firstAgent(thread)
  var turn = 0
  for (item in visible) {
    if (!j3.ui.chat.startsTurn(item)) continue
    turn++
    val agent = storedAgent(item) ?: first
    made[agent] = made[agent]?.let { it.copy(last = turn, count = it.count + 1) } ?: AgentTurns(agent, turn, turn, 1)
  }
  return made.values.toList()
}
