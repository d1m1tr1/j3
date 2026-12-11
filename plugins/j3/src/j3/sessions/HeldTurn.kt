package j3.sessions

import j3.agents.AgentEvent
import j3.agents.ToolStatus
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.SUBAGENT_TOOLS
import j3.threads.SubagentState
import j3.threads.TranscriptItem
import j3.threads.backgroundKind
import j3.threads.backgroundState
import j3.threads.subagentsOf

/** For how long the agent has written nothing when j3 says that only subagents hold its turn. */
const val HELD_QUIET_MS = 5_000L

/**
 * The tasks of the subagents that run, in the order of [items]: those in the background whose task is one of
 * [followed], and those that the running turn waits for. The keys of the calls of that turn begin with [turnPrefix].
 * It is null when no turn runs.
 */
fun runningSubagents(items: List<TranscriptItem>, turnPrefix: String?, followed: Set<String>): List<String> {
  val running = LinkedHashMap<String, String>()
  if (turnPrefix != null) {
    for (agent in subagentsOf(items, turnPrefix)) if (agent.state == SubagentState.RUNNING || agent.state == SubagentState.WAITING) running[agent.key] = agent.task
  }
  for (item in items) {
    if (item is TranscriptItem.Background && item.taskId in followed && backgroundKind(item.kind) == BackgroundKind.SUBAGENT && backgroundState(item.state) == BackgroundState.RUNNING) {
      running[item.toolKey] = item.command
    }
  }
  return running.values.toList()
}

/**
 * Whether only subagents hold the running turn open: at least one runs ([runningSubagents]), the agent itself has no
 * other call open, nothing waits for the user, and the agent has written nothing for [neededMs]. [working] is false
 * when the thread waits for the user. [quietMs] is how long the agent has been quiet. It is null when the agent has
 * written nothing in this turn: then it thinks about the message. What j3 does not know for sure gives false.
 */
fun heldBySubagents(items: List<TranscriptItem>, turnPrefix: String, followed: Set<String>, working: Boolean, quietMs: Long?, neededMs: Long): Boolean {
  if (!working || quietMs == null || quietMs < neededMs) return false
  if (items.any { (it is TranscriptItem.Permission && !it.resolved) || (it is TranscriptItem.Question && !it.resolved) }) return false
  if (runningSubagents(items, turnPrefix, followed).isEmpty()) return false
  val subagents = subagentsOf(items, turnPrefix).mapTo(HashSet()) { it.key }
  return items.none {
    it is TranscriptItem.ToolCall && it.key.startsWith(turnPrefix) && it.parent == null && it.key !in subagents && it.status != ToolStatus.DONE && it.status != ToolStatus.FAILED
  }
}

/**
 * Whether [event] is work of the agent itself, and not of a subagent. [made] is the item that the event gave, null for
 * none. An update of a subagent's own call while it runs is the subagent's. An event that says no owner is the agent's.
 */
internal fun ofAgentItself(event: AgentEvent, made: TranscriptItem?): Boolean = when (event) {
  is AgentEvent.MessageChunk, is AgentEvent.ThoughtChunk, is AgentEvent.PlanUpdated, is AgentEvent.BackgroundReported, is AgentEvent.PermissionAsked, is AgentEvent.QuestionAsked -> true
  is AgentEvent.ToolCallStarted -> event.parent == null
  is AgentEvent.ToolCallUpdated -> made is TranscriptItem.ToolCall && made.parent == null &&
                                   !(made.toolName in SUBAGENT_TOOLS && made.status != ToolStatus.DONE && made.status != ToolStatus.FAILED)
  else -> false
}
