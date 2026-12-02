package j3.pulls

import j3.code.jsonObject
import j3.ui.chat.StartCard

/*
 * `Review PR #45` and `Post comment to PR #45` (boards `NewThread`, `Ship` 4), the pure part. A pull request's
 * title, body and diff are other people's text: they reach the reviewer only as a quote (`pullReviewPrompt`). A
 * comment goes out only on a press, after its exact text is shown.
 */

/** The pull request a review thread reviews: its [number] in [slug], its page and its title. */
@kotlinx.serialization.Serializable
data class PullReview(val number: Int, val slug: String, val url: String, val title: String)

/**
 * The card `Review PR #45` on the new-thread form: for the first of the open pull requests that were read ([rows],
 * in `gh`'s order, newest first), with the [reviewer] that would review it. Null without either. With the card,
 * the number it is for.
 */
fun reviewPullCard(rows: List<PullRow>, reviewer: String?): Pair<StartCard, Int>? {
  val row = rows.firstOrNull() ?: return null
  if (reviewer == null) return null
  return StartCard("Review PR #${row.number}", "Read-only · ${oneLine(reviewer, 60)} · findings can be posted as comments, each after you confirm", chosen = false) to row.number
}

/**
 * What `gh pr view --json number,title,body,state,isDraft,headRefName,headRefOid,baseRefName,url` printed for
 * pull request [number] of [slug]: the pull request and its body. Null for anything else, as [parsePulls] reads one.
 */
fun parsePullView(json: String, slug: String, number: Int): Pair<Pull, String>? {
  val text = json.trim()
  if (!text.startsWith("{") || text.length > 4_000_000) return null
  val pull = parsePulls("[$text]", slug)?.singleOrNull()?.takeIf { it.number == number } ?: return null
  val body = (jsonObject(text)?.get("body") as? String).orEmpty()
  return pull to body
}

const val PULL_REVIEW_OTHER_REPO: String = "The repository of origin is another one since the list was read. Open Pull requests again."

/** Why a press of the card read for [cardSlug] does nothing, now that `origin` names [nowSlug]: another repository's pull request of that number is never reviewed. */
fun pullReviewRefusal(cardSlug: String, nowSlug: String?): String? = if (nowSlug == cardSlug) null else PULL_REVIEW_OTHER_REPO

/** The head of a review thread of a pull request, as the board writes it. */
fun pullReviewNotice(number: Int, slug: String): String =
  "Review of pull request #$number · $slug · its title, description and diff were written by others and are given to the agent as a quote"

fun postCommentLabel(number: Int): String = "Post comment to PR #$number"
fun postConfirmTitle(number: Int): String = "Post this comment to pull request #$number?"
fun postConfirmNote(slug: String): String = "It will be public in $slug, under gh's signed-in account."
fun postedNotice(number: Int): String = "Posted to pull request #$number."
fun notPostedNotice(problem: GhProblem): String = "The comment was not posted: ${ghSentence(problem).replaceFirstChar { it.lowercase() }}"

/** The title of the review thread: `Review PR #45: Fix paste`, one line. */
fun pullReviewTitle(number: Int, title: String): String = "Review PR #$number: ${oneLine(title.lineSequence().firstOrNull().orEmpty(), 80)}".trim()
