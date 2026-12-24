package j3.ui.chat

import j3.talk.ThreadWait
import j3.talk.waitLiveWords
import j3.talk.waitWord
import j3.threads.J3Thread
import j3.threads.QuestionAnswer
import j3.threads.QuestionSet
import j3.threads.showsContinueStrip

private val questionWords by lazy { java.util.ResourceBundle.getBundle("messages.J3Questions") }

internal fun questionWord(key: String, vararg args: Any): String =
  if (args.isEmpty()) questionWords.getString(key) else java.text.MessageFormat(questionWords.getString(key), java.util.Locale.ROOT).format(args.map { "$it" }.toTypedArray())

/** The word for [count] questions: [one] for a single one, else [many] with the number. */
internal fun questionCount(count: Int, one: String, many: String): String = if (count == 1) questionWord(one) else questionWord(many, count)

/**
 * Pure headless state classes for cards F2 (`ask_questions`) and F3 (`Waiting` + `Continue` strip).
 * The UI thread draws strictly from these states with no business logic in Compose.
 */

data class QuestionsCardState(
  val set: QuestionSet,
  /** What each question has for an answer so far: an option, or the words of the user for those in [typed]. */
  val picks: Map<String, String> = emptyMap(),
  val typed: Set<String> = emptySet(),
  val collapsed: Boolean = false,
  val errorLine: String? = null,
) {
  val count: Int get() = set.questions.size
  val heading: String get() = questionCount(count, "one", "many")
  val hasPicture: Boolean get() = set.pictureCopy != null
  val noticeLine: String
    get() = questionWord(if (hasPicture) "notePicture" else "note")
  val openCount: Int get() = set.questions.count { picks[it.id].isNullOrBlank() }
  val canSend: Boolean get() = openCount < count
  val openWarning: String?
    get() = when (openCount) {
      0 -> null
      else -> questionCount(openCount, "openOne", "openMany")
    }

  /** The option of [questionId] that is picked; null for none. */
  fun option(questionId: String): String? = picks[questionId]?.takeIf { questionId !in typed }

  /** What the user typed for [questionId]; empty for nothing, and when an option is picked. */
  fun ownWords(questionId: String): String = picks[questionId].takeIf { questionId in typed }.orEmpty()

  fun selectOption(questionId: String, option: String): QuestionsCardState =
    copy(picks = picks + (questionId to option), typed = typed - questionId, errorLine = null)

  fun setFreeText(questionId: String, text: String): QuestionsCardState =
    copy(picks = picks + (questionId to text.take(MAX_ANSWER)), typed = typed + questionId, errorLine = null)

  fun toggleCollapse(): QuestionsCardState = copy(collapsed = !collapsed)

  fun withSaveError(): QuestionsCardState = copy(errorLine = questionWord("failed"))

  fun toAnswers(): List<QuestionAnswer> = set.questions.map { q ->
    QuestionAnswer(q.id, picks[q.id]?.trim()?.takeIf { it.isNotEmpty() })
  }
}

/** The most of an answer in the user's own words, as `ask_questions` takes it. */
internal const val MAX_ANSWER = 1_000

/** One thing that the thread waits for on GitHub, as its line in the chat draws it. */
data class WaitRowState(val id: String, val label: String, /** Null: there is no page of it yet, or GitHub cannot be reached. */ val url: String?, val offline: Boolean)

data class WaitsPanelState(val rows: List<WaitRowState>) {
  val visible: Boolean get() = rows.isNotEmpty()

  companion object {
    fun from(waits: List<ThreadWait>, nowMs: Long, clock: (Long) -> String = ::timeOfDay): WaitsPanelState = WaitsPanelState(
      waits.filter { it.outcome == null }.map { wait -> WaitRowState(wait.id, waitLiveWords(wait, nowMs, clock), githubLink(wait.url).takeIf { wait.lastErrorAt == null }, wait.lastErrorAt != null) },
    )
  }
}

/** `14:32`. */
internal fun timeOfDay(at: Long): String = java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.ofEpochMilli(at))

/** [url] when it is a page of github.com: no other is opened for a wait. */
internal fun githubLink(url: String?): String? = url?.takeIf { it.startsWith("https://github.com/") }

data class ContinueStripState(val words: String, val buttonLabel: String = waitWord("strip.continue")) {
  companion object {
    /** Null while nothing waits for the user to let the agent go on. */
    fun from(thread: J3Thread): ContinueStripState? =
      if (!showsContinueStrip(thread)) null else ContinueStripState(waitWord(if (thread.stopHeld) "strip.stop" else "strip.count"))
  }
}
