package j3.review

import j3.git.lineOf
import j3.ui.right.ChangeScope

/*
 * The Review button, the pure parts: who reviews, what the reviewer is asked, what the button and the review
 * thread say. A review starts only on a press; nothing here starts one. A thread's title, a branch's name and a
 * folder's path are shown on one line each, so none of them can add a line to what the reviewer is asked.
 */

/** What a press of Review asks for: the thread [threadId] called [title], its changes in [scope] (against [base] for the branch scope), [files] of them, in [folder]. */
data class ReviewAsk(val threadId: String, val title: String, val scope: ChangeScope, val base: String?, val files: Int, val folder: String)

/**
 * The agent that reviews a thread of [threadAgent]: the [chosen] one when it is [ready]; else the first ready agent
 * that is not the thread's; else the thread's own; null with none ready. The [chosen] one counts also while it was
 * [notChecked] yet: the start checks for itself. No other one is taken from those.
 */
fun reviewerFor(threadAgent: String, chosen: String?, ready: List<String>, notChecked: Set<String> = emptySet()): String? {
  val agents = ready.filter { it.isNotBlank() }
  if (chosen != null && chosen.isNotBlank() && chosen in notChecked) return chosen
  if (chosen != null && chosen in agents) return chosen
  return agents.firstOrNull { it != threadAgent } ?: threadAgent.takeIf { it in agents }
}

private const val TITLE_SHOWN = 120
private const val PATH_SHOWN = 500

private fun title(text: String, firstPrompt: String? = null, secrets: Collection<String> = emptyList()): String =
  lineOf(j3.sessions.titleWithoutSecrets(text, firstPrompt, secrets).take(4 * TITLE_SHOWN), TITLE_SHOWN).replace('"', '\'')

private fun counted(files: Int): String = if (files == 1) "1 file" else "$files files"

/**
 * The first message of a review thread, shown as the user's: what to compare (`the branch against main`, `the
 * uncommitted changes`, …), where, that nothing is to be changed, and the form of a finding (file, line, why, how
 * sure). Four lines, whatever the title, the base and the folder hold.
 */
fun reviewPrompt(ask: ReviewAsk, firstPrompt: String? = null, secrets: Collection<String> = emptyList()): String {
  val what = when (ask.scope) {
    ChangeScope.BRANCH -> "the branch against " + (ask.base?.let { lineOf(it.take(1_000), 250) }?.ifEmpty { null } ?: "its base")
    ChangeScope.UNCOMMITTED -> "the uncommitted changes"
    ChangeScope.THIS_TURN -> "the changes of the thread's last turn"
    ChangeScope.SINCE_START -> "the changes since the thread started"
  }
  val count = if (ask.files > 0) ": ${counted(ask.files)} changed" else ""
  return listOf(
    "Review $what in the folder ${lineOf(ask.folder.take(4 * PATH_SHOWN), PATH_SHOWN)}$count.",
    "It is the work of the thread \"${title(ask.title, firstPrompt, secrets)}\".",
    "Change nothing: no file, no commit, nothing that changes the folder. This is a review only.",
    "Give each finding as: the file, the line, what is wrong and why, and how sure you are. Say so if you find nothing.",
  ).joinToString("\n")
}

/** The title of the review thread of a thread called [title]: `Review: Fix paste into composer`. */
fun reviewTitle(title: String, firstPrompt: String? = null, secrets: Collection<String> = emptyList()): String =
  title(title, firstPrompt, secrets).take(TITLE_SHOWN - 8).trim().let { if (it.isEmpty()) "Review" else "Review: $it" }

data class ReviewButton(val enabled: Boolean, val tooltip: String)

const val REVIEW_NOTHING: String = "Nothing to review"
const val REVIEW_OPEN: String = "Open the review"
const val REVIEW_NO_AGENT: String = "No agent is ready to review. See Settings › Agents."

/**
 * The Review button in the head of the changes: [files] in the [scope] shown (the drop-down's words, `Branch vs
 * main`), the [reviewer] by id and name, and whether this thread's review is [open] already (then the press opens
 * it and starts nothing).
 */
fun reviewButton(files: Int, reviewer: String?, reviewerName: String?, scope: String, open: Boolean): ReviewButton {
  if (open) return ReviewButton(true, REVIEW_OPEN)
  if (files <= 0) return ReviewButton(false, REVIEW_NOTHING)
  if (reviewer.isNullOrBlank()) return ReviewButton(false, REVIEW_NO_AGENT)
  val name = lineOf((reviewerName ?: "").take(400), 60).ifEmpty { lineOf(reviewer.take(400), 60) }
  return ReviewButton(true, "Ask $name to review ${counted(files)} (${lineOf(scope.take(400), 80)}). Starts a read-only thread.")
}

/** The action at the head of a review thread: its findings go into the message box of the thread it reviews, unsent. */
fun sendFindingsLabel(title: String): String = "Send findings to \"${title(title)}\""

/** What stands in the place of that action when the reviewed thread is gone. */
fun goneNotice(title: String): String = "\"${title(title)}\" is no longer there."

/**
 * Whether an agent in [state] may review: it answered as an agent does (a program whose help names no ACP mode,
 * or one that did not answer, never does) and is not known to be signed out.
 */
fun readyToReview(state: j3.agents.AgentState?): Boolean = state != null && state.found && !j3.agents.handshakeFailed(state) && state.signedIn != false

/**
 * The agents of [ids] that may review, by what is known of each ([book]): the program is there and accepted, and it
 * answered as [readyToReview] says. None that the user turned [off].
 */
fun readyReviewers(ids: List<String>, book: Map<String, j3.agents.Readiness>, off: Set<String> = emptySet()): List<String> =
  ids.filter { id -> id !in off && book[id]?.let { it.state == j3.agents.ReadyState.CHECKED && readyToReview(it.check) } == true }

/** The agents of [ids] that were not checked yet: only the user's own choice of a reviewer is taken from them. */
fun notCheckedYet(ids: List<String>, book: Map<String, j3.agents.Readiness>): Set<String> =
  ids.filterTo(HashSet()) { id -> book[id].let { it == null || it.state == j3.agents.ReadyState.NOT_CHECKED } }
