package j3.threads

import kotlinx.serialization.Serializable
import java.text.MessageFormat
import java.util.ResourceBundle

/** One question inside an `ask_questions` set (#92). */
@Serializable
data class AskedQuestion(
  val id: String,
  val question: String,
  val options: List<String> = emptyList(),
  val context: String? = null,
)

/** A non-blocking set of 1–4 questions with an optional copied picture (#92). */
@Serializable
data class QuestionSet(
  val id: String,
  val questions: List<AskedQuestion>,
  val pictureCopy: String? = null,
  val pictureName: String? = null,
  val askedAt: Long = 0L,
  val requestId: String? = null,
)

/** One user answer inside a [QuestionSetReply]. Null answer means unanswered. */
@Serializable
data class QuestionAnswer(
  val questionId: String,
  val answer: String? = null,
)

/** Atomic reply or dismissal for a [QuestionSet] (#92). */
@Serializable
data class QuestionSetReply(
  val setId: String,
  val answers: List<QuestionAnswer> = emptyList(),
  val at: Long = 0L,
  val dismissed: Boolean = false,
  /** Set for another reply to the same questions, after a rewind took the one before away. Null for the first. */
  val id: String? = null,
) {
  /** Names this reply: in its line, and in the message to the agent. */
  val name: String get() = id ?: setId
}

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
