package j3.sessions

import j3.permissions.PermissionMode
import j3.threads.AgentIdentity

/** What of the conversation goes to a new agent, as the question before a change of agent says it. */
internal data class SwitchSent(
  /** Something can go at all. */
  val any: Boolean,
  /** The conversation is too long to go whole: its latest messages go, with the first request ([first]) and the accepted plan ([plan]) when there are. */
  val omitted: Boolean, val first: Boolean, val plan: Boolean,
  /** The new agent can look the notes of the thread up. */
  val notes: Boolean,
  /** The thread whose conversation goes as well, because no agent has taken it yet; null for none. */
  val continues: String? = null,
)

/** One live item that a change of agent is about: whose it is ([owner], the number of its connection) and its key. */
internal data class SwitchWork(val owner: Long, val key: String)

/**
 * What the question before a change of agent showed when the user pressed, or what it would show now
 * ([ThreadSession.switchSeen]): the segment that ends, the agent [to] that takes over and its [mode], the reply that
 * runs ([reply], null for none), the live [work] with whether j3 knows the process of each, and what goes ([sent]).
 */
internal data class SwitchSeen(
  val segment: Int, val to: AgentIdentity, val mode: PermissionMode, val reply: Long?, val work: Map<SwitchWork, Boolean>, val sent: SwitchSent,
  /** The rewinds of the thread: one more, or one that was undone, changes what goes. */
  val cuts: Set<String> = emptySet(),
) {
  /** Whether [now] is what the user saw, or less of it: work that ended since needs no new question. */
  fun covers(now: SwitchSeen): Boolean =
    segment == now.segment && to == now.to && mode == now.mode && sent == now.sent && cuts == now.cuts && (now.reply == null || now.reply == reply) &&
    now.work.all { (item, known) -> work[item] == known }
}

/** What became of a change of agent. */
internal sealed interface SwitchResult {
  /** The thread has the other agent, and nothing was sent to it. */
  data object Done : SwitchResult

  /** Something is not as the question said any more. Nothing was stopped or changed: the question shows what is so now. */
  data object LookAgain : SwitchResult

  /** The agent cannot take the thread over, for [reason]. Nothing was changed. */
  data class Refused(val reason: String) : SwitchResult

  /** The agent that runs did not stop in time. The thread keeps it. */
  data object NotStopped : SwitchResult
}
