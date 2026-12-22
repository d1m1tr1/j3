package j3.ui

import j3.threads.AgentTurns
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.threads.agentsOfTurns
import j3.threads.hadAgents
import j3.threads.turnsOfAgents

/** An agent that had a thread before: its [id], its [name] and its [turns] in words, empty when none is on show. */
data class AgentBefore(val id: String, val name: String, val turns: String)

/** One agent of a thread: its [turns] in words, how many ([count]), and what its sessions cost, by currency. */
data class ThreadAgent(val id: String, val name: String, val turns: String, val count: Int, val costs: Map<String, Double>)

/** The agents of a thread that had more than one: the one it has [now] and [since] which turn (null: it did none yet), and those [before], the newest first. */
data class ThreadAgents(val now: ThreadAgent, val since: Int?, val before: List<ThreadAgent>)

/** `turn 4`, `turns 1–3`; `4 turns` when another agent had turns between. */
private fun turnsSaid(turns: AgentTurns?): String = when {
  turns == null || turns.count == 0 -> ""
  turns.count == 1 -> "turn ${turns.first}"
  turns.last - turns.first + 1 == turns.count -> "turns ${turns.first}–${turns.last}"
  else -> "${turns.count} turns"
}

/**
 * The agents of [thread] with the turns that its conversation shows ([visible]); null for a thread that has had one
 * agent. [nameOf] names an agent of the settings: one that is gone keeps the name it had in the thread.
 */
fun threadAgents(thread: J3Thread, visible: List<TranscriptItem>, nameOf: (String) -> String?): ThreadAgents? {
  if (!hadAgents(thread) && thread.previous == null) return null
  val turns = turnsOfAgents(visible, thread).associateBy { it.agentId }
  fun agent(id: String): ThreadAgent {
    val name = nameOf(id) ?: thread.previous?.takeIf { it.agent.id == id }?.agentName ?: thread.segments.lastOrNull { it.agent.id == id }?.agentName
               ?: nameAtHandover(visible, id) ?: id
    return ThreadAgent(id, name, turnsSaid(turns[id]), turns[id]?.count ?: 0, j3.usage.costsOf(thread, id))
  }
  // The newest first: by the order in which the agents had the thread, as a rewind can hide all turns of one.
  val before = (thread.segments.sortedBy { it.number }.map { it.agent.id } + listOfNotNull(thread.previous?.agent?.id)).asReversed().distinct().filter { it != thread.agentId }
  // Only the turns at the end count: an agent that comes back answers since its last turn began the row.
  val agentOf = agentsOfTurns(visible, thread)
  val starts = visible.filter { j3.ui.chat.startsTurn(it) }.map { agentOf(it.key) }
  val since = (starts.indexOfLast { it != thread.agentId } + 1).takeIf { it < starts.size }?.plus(1)
  return ThreadAgents(agent(thread.agentId), since, before.map(::agent))
}

/** The agents that [thread] had before the one it has now, the newest first; empty for a thread with one agent. */
fun agentsBefore(thread: J3Thread, visible: List<TranscriptItem>, nameOf: (String) -> String?): List<AgentBefore> =
  threadAgents(thread, visible, nameOf)?.before.orEmpty().map { AgentBefore(it.id, it.name, it.turns) }

/**
 * The agents before the one that answers now, for the rows of the thread list. A thread with one agent is not read. A
 * transcript that is in memory ([loaded]) is looked at each time: a rewind changes it behind the record of its thread. Any
 * other is read from its file ([read]) once for each record. Used by one thread at a time.
 */
class AgentsBefore(private val nameOf: (String) -> String?, private val loaded: (String) -> List<TranscriptItem>?, private val read: (String) -> List<TranscriptItem>) {
  private val kept = HashMap<String, Pair<J3Thread, List<AgentBefore>>>()

  @Synchronized
  fun of(thread: J3Thread): List<AgentBefore> {
    if (!hadAgents(thread) && thread.previous == null) {
      kept.remove(thread.id)
      return emptyList()
    }
    fun made(items: List<TranscriptItem>) = agentsBefore(thread, j3.threads.visibleItems(items), nameOf)
    loaded(thread.id)?.let { return made(it) }
    kept[thread.id]?.takeIf { it.first === thread }?.let { return it.second }
    return try { made(read(thread.id)).also { kept[thread.id] = thread to it } } catch (_: java.io.IOException) { emptyList() }
  }
}

/** The name with which the agent [id] took a thread over, as the message in [items] that carried the conversation keeps it. */
internal fun nameAtHandover(items: List<TranscriptItem>, id: String): String? =
  items.asReversed().firstNotNullOfOrNull { (it as? TranscriptItem.UserMessage)?.handover?.takeIf { sent -> sent.agentId == id }?.agentName?.ifBlank { null } }
