package j3.threads

import j3.agents.ToolStatus
import kotlinx.serialization.Serializable

enum class SubagentState { RUNNING, WAITING, DONE, FAILED }

/**
 * A subagent of a thread's turn, for the thread list. [key] is the key of the tool call that launched it and [task]
 * what it was given to do. [kind] is the agent's own name for the sort of subagent; null when it gives none.
 */
@Serializable
data class SubagentInfo(
  val key: String, val task: String, val kind: String? = null, val state: SubagentState = SubagentState.RUNNING,
  val startedAt: Long? = null, val endedAt: Long? = null,
)

/** A Codex launcher may own several children, each with a distinct background key. */
internal val SubagentInfo.codexChild: Boolean get() = key.startsWith("bg-codex-child:")

/**
 * A child row of a live background subagent, of any agent (#79 L1): written by its session from the live work, with
 * the key of its background item. It has no session to come back to after a restart: the store drops it at load.
 */
val SubagentInfo.liveChild: Boolean get() = key.startsWith("bg-")

/** The agent's names for the tool that launches a subagent. */
val SUBAGENT_TOOLS: Set<String> = setOf("Task", "Agent")

private const val TASK_LIMIT = 200

/**
 * The subagents of one turn, in the order they were launched. [items] is the transcript and [turnPrefix] what the
 * keys of the turn's tool calls begin with. A call is a subagent when the agent names its tool so, or when another
 * call of the turn names it as its parent.
 *
 * A subagent waits when a request of its own or of one of its steps is open. One the end of the turn cut off counts
 * as done: it did not fail by itself.
 */
fun subagentsOf(items: List<TranscriptItem>, turnPrefix: String): List<SubagentInfo> {
  val calls = LinkedHashMap<String, TranscriptItem.ToolCall>()
  val asking = HashSet<String>()
  for (item in items) {
    when (item) {
      is TranscriptItem.ToolCall -> if (item.key.startsWith(turnPrefix)) calls[item.key] = item
      is TranscriptItem.Permission -> if (!item.resolved && item.toolCallKey.startsWith(turnPrefix)) asking += item.toolCallKey
      else -> {}
    }
  }
  val launchers = HashSet<String>()
  for (call in calls.values) {
    if (call.toolName in SUBAGENT_TOOLS) launchers += call.key
    if (call.parent != null && call.parent in calls) launchers += call.parent
  }
  if (launchers.isEmpty()) return emptyList()
  // A request reaches the call it is about and every subagent above that call.
  val waiting = HashSet<String>()
  for (key in asking) {
    var at: String? = key
    // Ends at a call without a parent, and at one that was reached before: all above that one are in already.
    while (at != null && waiting.add(at)) at = calls[at]?.parent
  }
  return calls.values.filter { it.key in launchers }.map { call ->
    val state = when {
      // Said first: a request that is open needs the user, whatever the agent says of the call above it.
      call.key in waiting -> SubagentState.WAITING
      call.status == ToolStatus.DONE -> SubagentState.DONE
      call.status == ToolStatus.FAILED -> if (call.interrupted) SubagentState.DONE else SubagentState.FAILED
      else -> SubagentState.RUNNING
    }
    // The kind is what the agent's own tool for subagents was given: another call's subject is not one.
    val kind = call.subject?.takeIf { call.toolName in SUBAGENT_TOOLS && it.isNotBlank() }?.take(TASK_LIMIT)
    SubagentInfo(call.key, call.title.take(TASK_LIMIT), kind, state, call.startedAt, call.endedAt)
  }
}

/**
 * What a thread keeps of [subagents] when its turn has ended: the list itself while one of them waits or failed,
 * otherwise nothing but how many there were.
 */
fun subagentsAfterTurn(subagents: List<SubagentInfo>): Pair<List<SubagentInfo>, Int> =
  if (subagents.any { it.state == SubagentState.WAITING || it.state == SubagentState.FAILED }) subagents to 0 else emptyList<SubagentInfo>() to subagents.size
