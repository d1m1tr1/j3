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
 * by itself. Codex has background commands, but nothing wakes it at their end yet: it is not told to end its turn.
 */
internal fun longCommandWords(agentId: String?): String? = when (agentId) {
  null, "codex", "antigravity" -> null
  "claude" -> "A command over 2 minutes: run it in the background, it wakes you when it ends."
  else -> "Messages to you can wait until your turn ends: run long commands in parts."
}

/**
 * How long a command of the agent held the last turn of [items], in milliseconds: from the last call that began beside
 * it to its end. A command that the user was asked about does not count, because the time holds their answer too, nor
 * does one of a subagent. Zero for none.
 */
internal fun heldByCommand(items: List<TranscriptItem>): Long {
  val turn = items.drop(items.indexOfLast { j3.ui.chat.startsTurn(it) } + 1)
  val calls = turn.filterIsInstance<TranscriptItem.ToolCall>().filter { it.parent == null }
  val asked = turn.filterIsInstance<TranscriptItem.Permission>().filter { !it.automatic }.mapTo(HashSet()) { it.toolCallKey }
  return calls.maxOfOrNull { call ->
    val start = call.startedAt
    val end = call.endedAt
    if (call.kind != "execute" || start == null || end == null || call.key in asked) 0L
    else end - calls.mapNotNull { it.startedAt }.filter { it in start..end }.max()
  } ?: 0L
}

/** The reminder that goes to [agentId] with the message after [items]; null when no command held their last turn for long. */
internal fun commandReminder(agentId: String, items: List<TranscriptItem>): String? {
  val words = longCommandWords(agentId) ?: return null
  val held = heldByCommand(items)
  return if (held <= HELD_LONG_MS) null else "$REMINDER_MARK One command held your last turn for ${held / 60_000} minutes. $words"
}
