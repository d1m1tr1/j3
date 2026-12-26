package j3.talk

import j3.threads.TranscriptItem

/*
 * What j3 says to an agent about its own tools, and when. Each word costs tokens in each session, so it is little:
 * the instructions of the tool server, the same in front of the first message for an agent that may not hand them to
 * its model, and one reminder after a command that held a whole turn.
 */

/**
 * The most characters of the first line of the instructions. Codex keeps the tools of a server back until it looks for
 * them, and tells its model one line of the server until then: the first line, cut at 250 (seen with 0.180.0).
 */
internal const val FIRST_LINE_MAX: Int = 250

/** What begins the words about the tools in front of a message, and what begins the reminder. */
const val TOOLS_MARK: String = "[j3: tools]"
const val REMINDER_MARK: String = "[j3: reminder]"

/** A command that held the turn longer than this is worth a reminder. */
internal const val HELD_LONG_MS: Long = 5 * 60_000L

/** The agents that show their model the instructions of a tool server, seen in their sessions. The others hear them with a message. */
private val READS_INSTRUCTIONS = setOf("claude", "codex")

internal fun readsInstructions(agentId: String): Boolean = agentId in READS_INSTRUCTIONS

/**
 * What [agentId] should do with a long command; null when there is nothing to say. Antigravity goes on without waiting
 * by itself. Claude's own program wakes it at the end of its background command, and j3 wakes Codex ([commandEndMessage]).
 */
internal fun longCommandWords(agentId: String?): String? = when (agentId) {
  null, "antigravity" -> null
  "claude", "codex" -> "A command over 2 minutes: run it in the background, it wakes you when it ends."
  else -> "Messages to you can wait until your turn ends: run long commands in parts."
}

/**
 * What of [tools] the instructions of [thread] name: not what would be refused as the thread is now. Without a [repo] on
 * GitHub there is no run and no issue, in Plan no issue is changed, and without a reviewer nobody gives a second opinion.
 */
internal fun worthTelling(tools: Set<String>, thread: j3.threads.J3Thread, repo: () -> String?): Set<String> {
  val github = waitToolNames + issueToolNames
  return buildSet {
    addAll(tools)
    if (tools.any { it in github } && repo().isNullOrBlank()) removeAll(github)
    if (thread.permissionMode == j3.permissions.PermissionMode.PLAN) remove(TOOL_ISSUE_CHANGE)
    if (thread.reviewer == null) remove(TOOL_ASK_REVIEWER)
  }
}

/**
 * How long a command of the agent held the last turn of [items], in milliseconds: from the end of the last call that ran
 * beside it to its own. A second command beside it holds the turn as well: that one counts from its start. A command that the user was asked about does not count, because the time holds their answer too, nor
 * does one of a subagent, nor one that went on in the background: its end is not one of the turn. Zero for none.
 */
internal fun heldByCommand(items: List<TranscriptItem>): Long {
  val turn = items.drop(items.indexOfLast { j3.ui.chat.startsTurn(it) } + 1)
  val calls = turn.filterIsInstance<TranscriptItem.ToolCall>().filter { it.parent == null }
  val asked = turn.filterIsInstance<TranscriptItem.Permission>().filter { !it.automatic }.mapTo(HashSet()) { it.toolCallKey }
  val behind = items.filterIsInstance<TranscriptItem.Background>().mapTo(HashSet()) { it.toolKey }
  return calls.maxOfOrNull { call ->
    val start = call.startedAt
    val end = call.endedAt
    if (call.kind != "execute" || start == null || end == null || end < start || call.key in asked || call.key in behind) 0L
    else end - calls.maxOf { other ->
      val began = other.startedAt
      // One that ended before it began, as the clock was set back, says nothing of when it ran.
      if (began == null || began > end || (other.endedAt ?: began) < began) start
      else (if (other.kind == "execute") began else other.endedAt ?: end).coerceIn(start, end)
    }
  } ?: 0L
}

/** The reminder that goes to [agentId] with the message after [items]; null when no command held their last turn for long. */
internal fun commandReminder(agentId: String, items: List<TranscriptItem>): String? {
  val words = longCommandWords(agentId) ?: return null
  val held = heldByCommand(items)
  return if (held <= HELD_LONG_MS) null else "$REMINDER_MARK One command held your last turn for ${held / 60_000} minutes. $words"
}
