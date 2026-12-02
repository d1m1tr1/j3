package j3.pulls

/*
 * The Pull requests window (board `Pulls`, 1 to 3), the pure part: when `gh` is asked, the rows, the line under the
 * head, the empty words and what one answer of `gh` makes of the window. Titles and branches are other people's
 * text: each is shown on one line and cut.
 */

/** `gh` is asked for a project and a choice (`Open` or `Mine`) at most this often, whatever asks: the window shown, Refresh, a press. */
const val PULLS_EVERY_MS: Long = 60_000

/** Whether `gh` may be asked again, last asked at [lastAsked] (null: never), at [now]. A clock that went back asks. */
fun pullsDue(lastAsked: Long?, now: Long): Boolean = lastAsked == null || now < lastAsked || now - lastAsked >= PULLS_EVERY_MS

/** How a row's chip is drawn. */
enum class PullTone { DRAFT, OPEN, MERGED, CLOSED }

/** One row: `#45`, its chip, its title, `j3/paste-fix → main · 2h`, the page it opens, and the thread whose branch it is (null for none). */
data class PullRow(val number: Int, val chip: String, val tone: PullTone, val title: String, val line: String, val url: String, val threadId: String?)

/** What the window shows. */
sealed interface PullsView {
  /** Nothing was read yet, or there is no project to read for. */
  data object Waiting : PullsView

  data class Shown(val slug: String, val rows: List<PullRow>, val readAt: Long, val mine: Boolean) : PullsView

  /**
   * `gh` could not answer, or the project is no repository on github.com: one sentence, and what kind of problem.
   * [compare] is the compare page offered instead when `gh` is not installed.
   */
  data class Failed(val sentence: String, val problem: GhProblem, val compare: String? = null) : PullsView
}

const val PULLS_NO_PROJECT: String = "Open a thread or pick a project to see its pull requests."

private val BIDI = Regex("[‪-‮⁦-⁩‎‏]")

private fun shown(text: String, max: Int): String = oneLine(text.replace(BIDI, "").take(4 * max), max)

/** How long ago, as a row says it: `now`, `5m`, `2h`, `3d`. */
private fun age(ms: Long): String {
  val minutes = ms.coerceAtLeast(0) / 60_000
  return when {
    minutes < 1 -> "now"
    minutes < 60 -> "${minutes}m"
    minutes < 24 * 60 -> "${minutes / 60}h"
    else -> "${minutes / (24 * 60)}d"
  }
}

/** The rows of [pulls], in `gh`'s order; [branchThreads] gives the thread whose branch a pull request's head is. */
fun pullRows(pulls: List<Pull>, branchThreads: Map<String, String>, now: Long): List<PullRow> = pulls.map { pull ->
  val (chip, tone) = when (pull.state) {
    PullState.MERGED -> "merged" to PullTone.MERGED
    PullState.CLOSED -> "closed" to PullTone.CLOSED
    PullState.OPEN -> if (pull.draft) "draft" to PullTone.DRAFT else "open" to PullTone.OPEN
  }
  val line = "${shown(pull.head, 80)} → ${shown(pull.base, 80)}" + (pull.updatedAt?.let { " · ${age(now - it)}" } ?: "")
  PullRow(pull.number, chip, tone, shown(pull.title, 300), line, pull.url, branchThreads[pull.head])
}

/** The line under the window's head: `you/sintick-platform · read 2m ago`. */
fun pullsHeader(slug: String, readAt: Long, now: Long): String {
  val minutes = (now - readAt).coerceAtLeast(0) / 60_000
  val read = when {
    minutes < 1 -> "just now"
    minutes < 60 -> "${minutes}m ago"
    minutes < 24 * 60 -> "${minutes / 60}h ago"
    else -> "${minutes / (24 * 60)}d ago"
  }
  return "$slug · read $read"
}

/** What a list without rows says: of the repository, or of the user's own. */
fun pullsEmpty(slug: String, mine: Boolean): String = if (mine) "None of the open pull requests are yours." else "No open pull requests in $slug."

/**
 * The window after one answer of `gh` ([result]) for [slug]: its rows, or one sentence. A project that is no
 * repository on github.com ([slug] null) asks nothing and says so. What `gh` printed that is no list is not shown.
 */
fun pullsView(slug: String?, result: GhResult?, mine: Boolean, branchThreads: Map<String, String>, now: Long, branch: String? = null): PullsView {
  if (slug == null) return PullsView.Failed(ghSentence(GhProblem.NotThisRepository), GhProblem.NotThisRepository)
  return when (result) {
    null -> PullsView.Waiting
    is GhResult.Problem -> PullsView.Failed(ghSentence(result.problem), result.problem, if (result.problem == GhProblem.NotInstalled) pullsCompareUrl(slug, branch) else null)
    is GhResult.Done -> parsePulls(result.output, slug)?.let { PullsView.Shown(slug, pullRows(it, branchThreads, now), now, mine) }
                        ?: PullsView.Failed(GH_UNREAD, GhProblem.Other(GH_UNREAD))
  }
}

/** The compare page of [slug] on github.com, of [branch] where one is given: where a pull request is opened without `gh`. */
fun pullsCompareUrl(slug: String, branch: String?): String? {
  if (!slugOk(slug)) return null
  return if (branch.isNullOrBlank()) "https://github.com/$slug/compare" else j3.git.compareUrl("https://github.com/$slug", branch, null)
}
