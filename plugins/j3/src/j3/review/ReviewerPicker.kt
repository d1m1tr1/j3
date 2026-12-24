package j3.review

import j3.agents.AgentDefinition
import j3.agents.Readiness
import j3.git.lineOf
import j3.permissions.PermissionMode
import j3.threads.J3Thread
import j3.threads.ReviewerPick
import j3.ui.details.FactLink
import j3.ui.details.FactRow
import j3.ui.details.FactStyle

/*
 * What the user picks a reviewer from, and what the rows and the button say of the one that is picked (#93, board `ThreadReviewer`, R1 to R5).
 * Worked out here from what j3 knows; nothing here starts an agent or stores anything.
 */

/** What a reviewer is picked for: the row in Details ([Thread]), a press of Review for [Changes], or the card of the pull request [Pull]. */
sealed interface PickFor {
  data object Thread : PickFor
  data class Changes(val files: Int) : PickFor
  data class Pull(val number: Int) : PickFor
}

/** One row of the picker. [pick] is what a press picks, null for None. [note] stands under the name: the reason of a row that is not [enabled], or that it is the thread's own agent. */
data class PickerRow(val id: String?, val name: String, val pick: ReviewerPick?, val enabled: Boolean, val chosen: Boolean, val note: String? = null)

/** The picker: its [title], strong where it [asks], the [hint] under it, the rows, and `More agents…` with what stands beside it ([moreHint]) when there are [more]. */
data class ReviewerChoices(val title: String, val asks: Boolean, val hint: String, val rows: List<PickerRow>, val more: Boolean, val moreHint: String?)

/** Why an agent stands under `More agents…` and not in the list: something is to be done for it in Settings first. */
private val UNDER_MORE = setOf(ReviewNo.NOT_INSTALLED, ReviewNo.TOO_OLD, ReviewNo.SIGNED_OUT, ReviewNo.NO_ANSWER, ReviewNo.NO_ACP)

/**
 * The picker for [what], in a thread of the agent [threadAgent] whose reviewer is [picked]. [agents] are those of Settings in the order of the
 * other pickers, [off] the ones that are turned off there. The agents that can review stand first, the thread's own after them (first for a
 * pull request, which has no thread yet), then those that cannot be kept to reading, dim. The picked one is always listed. A Replay thread is
 * reviewed by Replay alone, and no other one by it.
 */
fun reviewerChoices(
  what: PickFor, threadAgent: String, picked: ReviewerPick?, agents: List<AgentDefinition>, off: Set<String>, book: Map<String, Readiness>, known: (AgentDefinition) -> Set<PermissionMode>?,
  /** The agent of the thread can ask its reviewer too (#92). */
  agentAsks: Boolean = false,
  hint: (ids: List<String>, none: Boolean) -> String? = { ids, none -> j3.settings.pickerHint(ids, book, none) },
): ReviewerChoices {
  val replay = j3.agents.AgentDefinitions.replay.id
  val offered = agents.filter { if (threadAgent == replay) it.id == replay else it.id != replay }
  val kept = picked.takeIf { what !is PickFor.Pull }
  class Listed(val row: PickerRow, val group: Int)
  val rows = offered.mapNotNull { agent ->
    val isPicked = kept?.agent?.id == agent.id
    val own = agent.id == threadAgent
    // As it is now: one whose command was changed since it was picked can be picked again, when nothing else is wrong.
    val now = whoCanReview(reviewerPick(agent), agent, book[agent.id], known(agent))
    val since = if (isPicked) whoCanReview(kept!!, agent, book[agent.id], known(agent)) else now
    val no = now as? ReviewFit.No
    if (!isPicked && (agent.id in off || no?.why in UNDER_MORE)) return@mapNotNull null
    val note = no?.words ?: (since as? ReviewFit.No)?.words ?: reviewerWord("pick.own").takeIf { own && what !is PickFor.Pull }
    val group = when {
      own && no == null -> if (what is PickFor.Pull) 0 else 2
      no == null || isPicked -> 1
      else -> 3
    }
    Listed(PickerRow(agent.id, agent.name, reviewerPick(agent), no == null, isPicked, note), group)
  }.sortedBy { it.group }.map { it.row }
  val gone = kept?.takeIf { pick -> agents.none { it.id == pick.agent.id } }?.let { PickerRow(it.agent.id, it.name, null, false, true, reviewerWord("no.gone", it.name)) }
  val none = PickerRow(null, reviewerWord("row.none"), null, true, picked == null).takeIf { what == PickFor.Thread }
  val nobody = rows.none { it.enabled }
  val ids = offered.map { it.id }
  return ReviewerChoices(
    when (what) {
      PickFor.Thread -> reviewerWord("pick.title")
      is PickFor.Changes -> if (what.files == 1) reviewerWord("pick.file") else reviewerWord("pick.files", what.files)
      is PickFor.Pull -> reviewerWord("pick.pull", what.number.toString())
    },
    asks = what != PickFor.Thread,
    hint = if (nobody) reviewerWord("pick.nobody") else reviewerWord(when (what) { PickFor.Thread -> if (agentAsks) "pick.hint.asks" else "pick.hint"; is PickFor.Changes -> "pick.files.hint"; is PickFor.Pull -> "pick.pull.hint" }),
    rows = listOfNotNull(none, gone) + rows,
    more = threadAgent != replay && j3.settings.pickerChoices(offered.map { it.id to it.name }, book, off, kept?.agent?.id).second,
    moreHint = hint(ids, nobody),
  )
}

/** The word after the name of a picked reviewer that cannot review: what is wrong. */
private fun shortReason(why: ReviewNo): String = reviewerWord(when (why) {
  ReviewNo.SIGNED_OUT -> "row.signedOut"
  ReviewNo.NOT_INSTALLED -> "row.notInstalled"
  ReviewNo.TOO_OLD -> "row.old"
  ReviewNo.REMOVED -> "row.removed"
  ReviewNo.NO_ASKING -> "row.cannot"
  ReviewNo.CHANGED -> "row.changed"
  ReviewNo.NOT_SEEN, ReviewNo.NO_ANSWER, ReviewNo.NO_ACP -> "row.notReady"
})

/** What a press on the value of the row asks for. */
const val REVIEWER_ACTION: String = "reviewer"

/**
 * The row Reviewer of [thread]; null for a review, which is not reviewed again. [fit] is what j3 knows of the picked one, null while it was not
 * looked at. [review] is the review of the thread whose reply runs. One word stands after the name: what is wrong, else that it reviews now,
 * else that it is the thread's own agent.
 */
fun reviewerRow(thread: J3Thread, fit: ReviewFit?, review: J3Thread?): FactRow? {
  if (thread.isReview) return null
  val pick = thread.reviewer ?: return FactRow(reviewerWord("row.name"), reviewerWord("row.none"), style = FactStyle.DIM, action = REVIEWER_ACTION, arrow = true)
  val name = (fit as? ReviewFit.Can)?.agent?.name ?: pick.name
  val runs = review?.takeIf { it.agentId == pick.agent.id }
  val wrong = (fit as? ReviewFit.No)?.why
  return FactRow(
    reviewerWord("row.name"), name, agent = pick.agent.id, action = REVIEWER_ACTION, arrow = true, warns = wrong != null,
    dim = when {
      wrong != null -> "· " + shortReason(wrong)
      runs != null -> "· " + reviewerWord("row.reviewing")
      pick.agent.id == thread.agentId -> "· " + reviewerWord("row.own")
      else -> ""
    },
    link = if (wrong == null && runs != null) FactLink(reviewerWord("row.open"), runs.agentId, opens = runs.id) else null,
  )
}

/** The review of [threadId] whose reply runs now; null for none. */
fun runningReview(threads: List<J3Thread>, threadId: String): J3Thread? =
  openReview(threads, threadId)?.takeIf { it.state == j3.threads.ThreadState.WORKING || it.state == j3.threads.ThreadState.WAITING }

/**
 * The Review button in the head of the changes: [files] in the [scope] shown (the drop-down's words, `Branch vs main`), who is [picked] and
 * whether that one can review ([fit]; null while it was not looked at), and whether this thread's review is [open] already: then the press
 * opens it and starts nothing. With nobody who can review, the press opens the picker.
 */
fun reviewButton(files: Int, picked: ReviewerPick?, fit: ReviewFit?, scope: String, open: Boolean): ReviewButton {
  if (open) return ReviewButton(true, REVIEW_OPEN)
  if (files <= 0) return ReviewButton(false, REVIEW_NOTHING)
  val counted = if (files == 1) "1 file" else "$files files"
  val shown = lineOf(scope.take(400), 80)
  return ReviewButton(true, when {
    picked == null -> reviewerWord("button.pick", counted, shown)
    fit is ReviewFit.No -> reviewerWord("button.not", lineOf(fit.words.take(800), 200))
    else -> reviewerWord("button.ask", lineOf(((fit as? ReviewFit.Can)?.agent?.name ?: picked.name).take(400), 60).ifEmpty { lineOf(picked.agent.id.take(400), 60) }, counted, shown)
  })
}

/** What stands under the pointer on `read-only` in the head of a review by [agentId], called [name], in [mode]: what holds it, and what j3 looks at. */
fun readOnlyTip(agentId: String, name: String, mode: PermissionMode): String = when {
  agentId == "codex" -> reviewerWord("tip.codex")
  agentId == "claude" && mode == PermissionMode.PLAN -> reviewerWord("tip.claude")
  else -> reviewerWord("tip.other", lineOf(name.take(400), 60))
} + " " + reviewerWord("tip.looks")

/**
 * The Enter or Space that opened a picker does not pick, also while it is held down. [byKey]: a key opened it. The key counts again once it was
 * let go, or when so much time passed since it was last heard that it was let go where nobody saw it.
 */
class OpeningKey(byKey: Boolean, private val now: () -> Long = System::currentTimeMillis) {
  private var held = byKey
  private var heard = now()

  /** A key that picks went down: whether it may pick. */
  fun down(): Boolean {
    if (held && now() - heard > REPEAT_MS) held = false
    heard = now()
    return !held
  }

  /** It was let go: whether this ends a press that may pick. */
  fun up(): Boolean = !held.also { held = false }

  private companion object {
    /** Longer than the wait before a held key repeats. */
    const val REPEAT_MS = 1_500L
  }
}
