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

private const val TITLE_SHOWN = 120
private const val PATH_SHOWN = 500

private fun title(text: String, firstPrompt: String? = null, secrets: Collection<String> = emptyList()): String =
  lineOf(j3.sessions.titleWithoutSecrets(text.take(4 * TITLE_SHOWN), firstPrompt, secrets), TITLE_SHOWN).replace('"', '\'')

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

/** The action at the head of a review thread: its findings go into the message box of the thread it reviews, unsent. */
fun sendFindingsLabel(title: String): String = "Send findings to \"${title(title)}\""

/** What stands in the place of that action when the reviewed thread is gone. */
fun goneNotice(title: String): String = "\"${title(title)}\" is no longer there."
