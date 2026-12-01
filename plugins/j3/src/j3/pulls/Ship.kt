package j3.pulls

import j3.git.PushPlan

/*
 * `Commit & PR`, the pure parts: which of the three steps a press of the sheet's button does, what the button says
 * (it names every step, since one press does them all), and the sentence of how it ended. Nothing here starts
 * git or `gh`.
 */

enum class ShipStep { COMMIT, PUSH, CREATE }

/**
 * What the sheet's button does: [steps] in the order they run, the words of the [button], and why nothing can be
 * done ([refusal]; then [steps] is empty and the button still says what was wanted).
 */
data class ShipPlan(val steps: List<ShipStep>, val button: String, val refusal: String?)

const val SHIP_NO_MESSAGE: String = "Write a commit message first."
const val SHIP_NO_COMMITS: String = "The branch has no commits of its own, so there is nothing to make a pull request from."

private fun label(steps: List<ShipStep>, open: PullRef?): String {
  val commit = ShipStep.COMMIT in steps
  if (ShipStep.CREATE in steps) return if (commit) "Commit, push and create PR" else if (ShipStep.PUSH in steps) "Push and create PR" else "Create PR"
  val to = if (open != null) " to PR #${open.number}" else ""
  return if (commit) "Commit and push$to" else "Push$to"
}

/**
 * The steps for [files] chosen files with the commit [message], a branch that is [ahead] of its base by so many
 * commits (null: not known) and whose head is on the remote or not ([pushed]), the branch's pull request as last
 * read ([pull]), what is wrong with `gh` ([gh]; null: nothing), the repository on github.com ([slug]; null: none)
 * and what a push would do ([push]).
 *
 * Files are committed; a commit, or a head that is not on the remote, is pushed; a pull request is created unless
 * the branch has an open one (a merged or closed one takes no more commits). `gh` and the repository are needed
 * only to create.
 */
fun shipPlan(files: Int, message: String, ahead: Int?, pushed: Boolean, pull: PullRef?, gh: GhProblem?, slug: String?, push: PushPlan): ShipPlan {
  val open = pull?.takeIf { it.state == PullState.OPEN && it.number > 0 }
  val commit = files > 0
  val steps = ArrayList<ShipStep>(3)
  if (commit) steps += ShipStep.COMMIT
  if (commit || !pushed) steps += ShipStep.PUSH
  if (open == null) steps += ShipStep.CREATE
  val create = open == null
  val button = label(steps, open)
  val refusal = when {
    steps.isEmpty() -> "Nothing to commit or push. PR #${open!!.number} is open."
    create && gh != null -> ghSentence(gh)
    create && (slug == null || slug.length > 300 || !slugOk(slug)) -> ghSentence(GhProblem.NotThisRepository)
    commit && message.isBlank() -> SHIP_NO_MESSAGE
    ShipStep.PUSH in steps && push is PushPlan.Refused -> oneLine(push.reason, REASON_MAX).ifEmpty { "The branch cannot be pushed." }
    create && !commit && ahead != null && ahead <= 0 -> SHIP_NO_COMMITS
    else -> null
  }
  return if (refusal == null) ShipPlan(steps, button, null) else ShipPlan(emptyList(), button, refusal)
}

private const val REASON_MAX = 300
private val HASH = Regex("[0-9a-f]{7,40}")

private fun why(reason: String?): String {
  val text = oneLine(reason.orEmpty().take(4 * REASON_MAX), REASON_MAX).trimEnd('.', ' ')
  return if (text.isEmpty()) "." else ": $text."
}

/**
 * One line of how the sheet ended, for the place that asked: what was [done], in order, then the step that
 * [failed] with its [reason] — `Committed 59819cb. Pushed j3/paste-fix. The pull request was not created: gh is
 * not signed in.` The [commit] is shown only when it is a hash, the [number] only when it is one, the [branch]
 * and the reason on one line and cut. The caller passes a reason that holds nothing of what `gh` printed
 * ([ghSentence]) and git's line through `shownLine`.
 */
fun shipEnded(done: List<ShipStep>, failed: ShipStep?, reason: String?, commit: String?, number: Int?, branch: String? = null): String {
  val parts = ArrayList<String>(4)
  for (step in ShipStep.entries) {
    if (step !in done || step == failed) continue
    parts += when (step) {
      ShipStep.COMMIT -> if (commit != null && commit.length <= 40 && HASH.matches(commit)) "Committed $commit." else "Committed."
      ShipStep.PUSH -> oneLine(branch.orEmpty().take(4 * REASON_MAX), 250).let { if (it.isEmpty()) "Pushed." else "Pushed $it." }
      ShipStep.CREATE -> if (number != null && number > 0) "Created pull request #$number." else "Created the pull request."
    }
  }
  when (failed) {
    ShipStep.COMMIT -> parts += "Nothing was committed" + why(reason)
    ShipStep.PUSH -> parts += "The branch was not pushed" + why(reason)
    ShipStep.CREATE -> parts += "The pull request was not created" + why(reason)
    null -> Unit
  }
  return if (parts.isEmpty()) "Nothing was done." else parts.joinToString(" ")
}
