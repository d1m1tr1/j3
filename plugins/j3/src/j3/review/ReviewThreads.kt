package j3.review

import j3.agents.AgentDefinition
import j3.permissions.PermissionMode
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import kotlinx.serialization.Serializable

/**
 * What a review thread reviews: the thread [threadId], called [title] at the press, and the words of its head line
 * after the title ([note]: `Branch vs main · 18 files`).
 */
@Serializable
data class ReviewOf(val threadId: String, val title: String, val note: String)

/**
 * True when [thread] is an active review: currently running (`WORKING`/`WAITING`) or newly created and awaiting its
 * first prompt (`IDLE` with `outcome == null`). Ended, failed, stopped, limited, and settled reviews return false.
 */
internal fun isActiveReview(thread: J3Thread): Boolean =
  thread.state != ThreadState.SETTLED && (
    thread.state == ThreadState.WORKING ||
    thread.state == ThreadState.WAITING ||
    (thread.state == ThreadState.IDLE && thread.outcome == null)
  )

/**
 * The review of [threadId] that is open: a review thread of it that is not settled. When [reviewerAgentId] is set,
 * matches only reviews by that agent; when [runningOnly] is true, matches only an active review ([isActiveReview]).
 * Failed, stopped, and limited reviews never block starting a new review.
 */
fun openReview(
  threads: List<J3Thread>, threadId: String, reviewerAgentId: String? = null, runningOnly: Boolean = false,
): J3Thread? = threads.firstOrNull {
  it.reviewOf?.threadId == threadId && it.state != ThreadState.SETTLED &&
    (reviewerAgentId == null || it.agentId == reviewerAgentId) &&
    if (runningOnly) isActiveReview(it) else (isActiveReview(it) || it.outcome == j3.threads.TurnOutcome.DONE)
}

/** `Branch vs main · 18 files`: the head line's words after the title. */
fun reviewNote(scopeWords: String, files: Int): String = "$scopeWords · ${if (files == 1) "1 file" else "$files files"}"

/**
 * The head line of a review thread: `Review of "Fix paste into composer" · Branch vs main · 18 files · read-only · Codex`.
 * The title is given apart, to be drawn as a link while the thread is there.
 */
fun reviewHead(review: ReviewOf, reviewerName: String): Pair<String, String> =
  "Review of" to " · ${review.note} · read-only · $reviewerName"

/** What a press of Review came to: the review thread made now ([made]), or the one already open. */
data class ReviewStarted(val threadId: String, val made: Boolean)

private val PRESSES = Any()

/**
 * A press of Review for [ask]: a review that is open is the answer, and nothing is made; else a thread is made in the
 * same folder (no worktree), in [reviewMode], linked to the reviewed thread, and [send] is told to send
 * [reviewPrompt] as its first message. Decided in one step: two presses make one thread.
 */
fun startReview(
  store: ThreadStore, ask: ReviewAsk, reviewer: AgentDefinition, scopeWords: String, startCommit: String? = null,
  secrets: Collection<String> = emptyList(),
  /** The modes that the last session of the reviewer named, for an agent whose modes are known from there alone. */
  known: Set<PermissionMode>? = null,
  /** The request of the reviewed thread's own agent that this review answers (#92). */
  asked: AskedOpinion? = null,
  /** The last look before the thread is made, in one step with it; false makes none, and the answer is null. */
  still: () -> Boolean = { true },
  /** Whether the reviewed thread is still as the caller read it: asked under the lock of the store, in one step with the making. It must read nothing. */
  same: (J3Thread?) -> Boolean = { true },
  /** When true, an ended review does not stop a new one; only a running review of the same reviewer is reopened. */
  restart: Boolean = false,
  send: (threadId: String, prompt: String) -> Unit,
): ReviewStarted? {
  val made = synchronized(PRESSES) {
    openReview(store.list(), ask.threadId, reviewerAgentId = reviewer.id, runningOnly = restart)?.let { return ReviewStarted(it.id, made = false) }
    val reviewed = store.get(ask.threadId) ?: return null
    if (!still()) return null
    val mode = reviewMode(reviewer, known)
    // One write makes it: nobody sees it as an ordinary thread, also after a crash.
    store.createIf(
      ask.threadId, { now -> if (same(now)) null else "changed" },
      ask.folder, reviewer.id, null, reviewTitle(ask.title, firstPrompt = reviewed.firstPrompt, secrets = secrets), wantsWorktree = false, permissionMode = mode,
      modeBeforePlan = PermissionMode.SUPERVISED.takeIf { mode == PermissionMode.PLAN },
      review = j3.threads.ReviewMark(of = ReviewOf(ask.threadId, ask.title, reviewNote(scopeWords, ask.files)), reviewer = j3.sessions.identityOf(reviewer), asked = asked),
    ).first ?: return null
  }
  send(made.id, reviewPromptFor(ask, startCommit, firstPrompt = store.get(ask.threadId)?.firstPrompt, secrets = secrets))
  return ReviewStarted(made.id, made = true)
}

/** The text `Send findings` puts into the reviewed thread's box: the reviewer's last answer as a quote, from [reviewTitle] at [turn]. [running] says whether a turn of the review runs. Null when there is no answer yet. */
fun findingsQuote(reviewTitle: String, turn: Int?, items: List<j3.threads.TranscriptItem>, running: Boolean = true): String? =
  j3.talk.lastAnswer(items, running)?.let { j3.talk.quoteFor(reviewTitle, turn, it) }

const val REVIEW_NOT_OF_REVIEW: String = "A review thread is not reviewed again."
const val REVIEW_NOT_THIS_TURN: String = "Review compares a commit with the folder. Pick Uncommitted, Since start or the branch."

/** Whether Review is offered for [scope], for a thread that [isReview] or not; else why not. The last turn has no commit to compare with. */
fun reviewOffered(scope: j3.ui.right.ChangeScope, isReview: Boolean): Pair<Boolean, String?> = when {
  isReview -> false to REVIEW_NOT_OF_REVIEW
  scope == j3.ui.right.ChangeScope.THIS_TURN -> false to REVIEW_NOT_THIS_TURN
  else -> true to null
}

private val COMMIT_ID = Regex("[0-9a-f]{7,64}")

/** [reviewPrompt], and for the changes since the start the commit the thread started at, when it is a commit's id. */
fun reviewPromptFor(ask: ReviewAsk, startCommit: String?, firstPrompt: String? = null, secrets: Collection<String> = emptyList()): String {
  val prompt = reviewPrompt(ask, firstPrompt, secrets)
  val commit = startCommit?.takeIf { ask.scope == j3.ui.right.ChangeScope.SINCE_START && COMMIT_ID.matches(it) } ?: return prompt
  return "$prompt\nThe thread started at commit $commit: compare the folder with it."
}
