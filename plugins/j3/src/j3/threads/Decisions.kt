package j3.threads

import kotlinx.serialization.Serializable
import java.text.MessageFormat
import java.util.ResourceBundle

/** A choice that the user can make while the agent continues its work. */
@Serializable
data class ThreadDecision(
  val id: String,
  val question: String,
  val options: List<String>,
  val context: String?,
  val askedAt: Long,
  val turn: Int,
)

/** Only the user can reply. A null answer means the user dismissed the choice. */
@Serializable
data class DecisionReply(val id: String, val answer: String?, val at: Long)

data class DecisionEntry(val decision: ThreadDecision, val reply: DecisionReply?)

internal const val MAX_PENDING_DECISIONS = 3
internal const val MAX_DECISION_ANSWER = 1000

private val decisionMessages by lazy { ResourceBundle.getBundle("messages.J3Decisions") }

internal fun decisionWords(key: String, vararg args: String): String = MessageFormat.format(decisionMessages.getString(key), *args)

/** Apply each visible reply to its earlier question. A rewind can hide the reply alone. */
internal fun decisions(items: List<TranscriptItem>): List<DecisionEntry> {
  val entries = linkedMapOf<String, DecisionEntry>()
  for (notice in visibleItems(items)) {
    if (notice !is TranscriptItem.Notice) continue
    val question = notice.decision
    val reply = notice.decisionReply
    if (question != null && reply == null) entries.putIfAbsent(question.id, DecisionEntry(question, null))
    if (reply != null && question == null) {
      val entry = entries[reply.id] ?: continue
      if (entry.reply == null) entries[reply.id] = entry.copy(reply = reply)
    }
  }
  return entries.values.toList()
}
