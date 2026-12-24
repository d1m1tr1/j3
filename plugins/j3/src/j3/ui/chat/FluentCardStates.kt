package j3.ui.chat

import j3.talk.ThreadWait
import j3.talk.WaitKind
import j3.threads.CONTINUE_AFTER_LIMIT_WORDS
import j3.threads.CONTINUE_AFTER_STOP_WORDS
import j3.threads.J3Thread
import j3.threads.QuestionAnswer
import j3.threads.QuestionSet
import j3.threads.showsContinueStrip

/**
 * Pure headless state classes for cards F2 (`ask_questions`) and F3 (`Waiting` + `Continue` strip).
 * The UI thread draws strictly from these states with no business logic in Compose.
 */

data class QuestionsCardState(
  val set: QuestionSet,
  val picks: Map<String, String> = emptyMap(),
  val collapsed: Boolean = false,
  val errorLine: String? = null,
) {
  val count: Int get() = set.questions.size
  val heading: String get() = if (count == 1) "1 question" else "$count questions"
  val hasPicture: Boolean get() = set.pictureCopy != null
  val noticeLine: String
    get() = if (hasPicture) {
      "The agent wrote these questions and drew the picture. Your answers do not allow it any action."
    }
    else {
      "The agent wrote these questions. Your answers do not allow it any action."
    }
  val openCount: Int get() = set.questions.count { picks[it.id].isNullOrBlank() }
  val canSend: Boolean get() = openCount < count
  val openWarning: String?
    get() = when (openCount) {
      0 -> null
      1 -> "1 question is open. It goes as not answered."
      else -> "$openCount questions are open. They go as not answered."
    }

  fun selectOption(questionId: String, option: String): QuestionsCardState =
    copy(picks = picks + (questionId to option), errorLine = null)

  fun setFreeText(questionId: String, text: String): QuestionsCardState =
    copy(picks = picks + (questionId to text), errorLine = null)

  fun toggleCollapse(): QuestionsCardState = copy(collapsed = !collapsed)

  fun withSaveError(): QuestionsCardState = copy(errorLine = "Could not send the answers. Try again.")

  fun toAnswers(): List<QuestionAnswer> = set.questions.map { q ->
    QuestionAnswer(q.id, picks[q.id]?.trim()?.takeIf { it.isNotEmpty() })
  }
}

data class WaitRowState(
  val id: String,
  val label: String,
  val url: String?,
  val unreachableSinceMs: Long?,
  val stoppable: Boolean = true,
)

data class WaitsPanelState(
  val rows: List<WaitRowState>,
) {
  val heading: String get() = "Waiting · ${rows.size}"
  val visible: Boolean get() = rows.isNotEmpty()

  companion object {
    fun from(thread: J3Thread, nowMs: Long): WaitsPanelState {
      val active = thread.waits.filter { it.outcome == null }
      val rows = active.map { w ->
        val elapsedMin = ((nowMs - w.startedAt).coerceAtLeast(0L) / 60_000L)
        val maxMin = ((w.endsAt - w.startedAt).coerceAtLeast(0L) / 60_000L)
        val name = when (w.kind) {
          WaitKind.RUN -> "run ${w.targetId} on GitHub"
          WaitKind.CHECKS -> "the checks of PR #${w.targetId}"
          WaitKind.RELEASE -> "the release ${w.targetId}"
        }
        val label = if (w.lastErrorAt != null) {
          "Waiting for $name. GitHub cannot be reached."
        }
        else {
          "Waiting for $name · ${elapsedMin}m · at most ${maxMin}m"
        }
        WaitRowState(w.id, label, w.url, w.lastErrorAt, stoppable = true)
      }
      return WaitsPanelState(rows)
    }
  }
}

data class ContinueStripState(
  val visible: Boolean,
  val words: String,
  val buttonLabel: String = "Continue",
) {
  companion object {
    fun from(thread: J3Thread, afterStop: Boolean = false): ContinueStripState {
      if (afterStop) return ContinueStripState(visible = true, words = CONTINUE_AFTER_STOP_WORDS)
      return ContinueStripState(
        visible = showsContinueStrip(thread),
        words = CONTINUE_AFTER_LIMIT_WORDS,
      )
    }
  }
}
