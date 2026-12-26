package j3.pulls

/*
 * The Pull requests window (board `Pulls`, 1 to 3), the pure part: when `gh` is asked, the rows, the line under the
 * head, the empty words and what one answer of `gh` makes of the window. Titles and branches are other people's
 * text: each is shown on one line and cut.
 */

/** `gh` is asked for a repository across both choices at most this often, whatever asks: the window shown, Refresh, a press. */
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

  data class Shown(val slug: String, val rows: List<PullRow>, val readAt: Long, val mine: Boolean, val own: Boolean = true) : PullsView

  data class Grouped(val folder: String, val groups: List<PullGroup>, val readAt: Long?, val mine: Boolean) : PullsView

  /**
   * `gh` could not answer, or the project is no repository on github.com: one sentence, and what kind of problem.
   * [compare] is the compare page offered instead when `gh` is not installed.
   */
  data class Failed(val sentence: String, val problem: GhProblem, val compare: String? = null,
                    val multiple: Boolean = false, val choices: List<CompareChoice> = emptyList()) : PullsView
}

const val PULLS_NO_PROJECT: String = "Open a thread or pick a project to see its pull requests."

private val BIDI = Regex("[‪-‮⁦-⁩‎‏]")

internal fun shown(text: String, max: Int): String = oneLine(text.replace(BIDI, "").take(4 * max), max)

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

/** How the chip of [ref] is drawn. */
fun pullTone(ref: PullRef): PullTone = when (ref.state) {
  PullState.MERGED -> PullTone.MERGED
  PullState.CLOSED -> PullTone.CLOSED
  PullState.OPEN -> if (ref.draft) PullTone.DRAFT else PullTone.OPEN
}

/**
 * The pull requests of threads, from a list `gh` gave ([pulls]): the thread on a branch ([branchThreads]) whose head
 * a pull request is gets it, read at [now]. A thread whose branch has none in the list is not named: the list holds
 * only open ones, and a pull request that was merged is not in it.
 */
fun threadPulls(branchThreads: Map<String, String>, pulls: List<Pull>, now: Long): Map<String, PullRef> =
  pulls.mapNotNull { pull -> branchThreads[pull.head]?.let { it to PullRef(pull.number, pull.state, pull.draft, pull.url, now) } }.toMap()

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

/** The words of the choice beside the title: `Open` for all open pull requests, `Mine` for the user's own. */
fun pullsChoiceLabel(mine: Boolean): String = if (mine) "Mine" else "Open"

/** The heading and the sentence of a message that fills the window. [sentence] is null where there is none. */
data class PullsMessage(val heading: String?, val sentence: String?)

/** The heading of a failure: gh missing and gh signed out say so, any other failure says the list was not read. */
fun pullsFailureHeading(problem: GhProblem): String = when (problem) {
  GhProblem.NotInstalled -> "gh is not installed"
  GhProblem.NotSignedIn -> "gh is not signed in"
  else -> "Could not read the pull requests"
}

/** What fills the window for [view], or null when it shows rows. [hasProject] is false when no project is in front. */
fun pullsMessage(view: PullsView, hasProject: Boolean): PullsMessage? = when {
  !hasProject -> PullsMessage("No project in front", PULLS_NO_PROJECT)
  view is PullsView.Waiting -> PullsMessage("Reading the pull requests\u2026", null)
  view is PullsView.Failed && view.multiple && view.problem == GhProblem.NotThisRepository -> PullsMessage(pullWords("none"), view.sentence)
  view is PullsView.Failed -> PullsMessage(pullsFailureHeading(view.problem), view.sentence)
  view is PullsView.Shown && view.rows.isEmpty() -> PullsMessage("No pull requests", pullsEmpty(view.slug, view.mine))
  else -> null
}

/** The second line of a row: `#45 · j3/paste-fix → main · 2h`. The link to the thread is drawn after it. */
fun pullLine(row: PullRow): String = "#${row.number} \u00b7 ${row.line}"

/** The state of a row as one word: `Open`, `Draft`, `Merged` or `Closed`. */
fun pullStateWord(tone: PullTone): String = when (tone) {
  PullTone.OPEN -> "Open"
  PullTone.DRAFT -> "Draft"
  PullTone.MERGED -> "Merged"
  PullTone.CLOSED -> "Closed"
}

/** The shade of the state word of a row: green, dim, purple or red. It reads at 4.5 to 1 on the window ground and on the hover ground. */
fun pullStateShade(tone: PullTone): j3.ui.kit.KitColor = when (tone) {
  PullTone.OPEN -> j3.ui.kit.KitColor.Success
  PullTone.DRAFT -> j3.ui.kit.KitColor.InkMuted
  PullTone.MERGED -> j3.ui.kit.KitColor.PrMerged
  PullTone.CLOSED -> j3.ui.kit.KitColor.Danger
}

/** What a screen reader says of a row: the number, the title and the state. */
fun pullRowSaid(row: PullRow): String = "Pull request #${row.number}, ${row.title}, ${pullStateWord(row.tone)}"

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

/** What the window asked for: the pull requests of the project [folder], `Mine` or not. */
data class PullsAsk(val folder: String, val mine: Boolean)

/** Whether a read [asked] for is still wanted when it would start: the window is on that very project and choice ([now]) and shown. */
fun pullsStillWanted(asked: PullsAsk, now: PullsAsk?, visible: Boolean): Boolean = visible && now == asked

const val PULLS_TOO_SOON: String = "gh was asked less than a minute ago. Refresh in a moment."

/** The repository ([slug], null when there is none) of a project whose `gh` list is to be read now. */
class PullsClaim(val slug: String?)

/**
 * Decides whether `gh` is asked for the project [folder] at [at]. Not when the window left it or hid ([stillWanted],
 * checked before and after [slugOf], which runs git) or when it was asked less than a minute ago in [asked]. The ask is
 * noted in [asked] only when `gh` is about to run: a read that was dropped, or a project without a repository, does not block `gh` for a minute.
 */
fun pullsClaim(asked: MutableMap<String, Long>, folder: String, at: Long, stillWanted: () -> Boolean, slugOf: () -> String?): PullsClaim? {
  if (!stillWanted() || !pullsDue(asked[folder], at)) return null
  val slug = slugOf()
  // Asked again after git: the window may have been hidden or left while git waited.
  if (!stillWanted()) return null
  if (slug != null) asked[folder] = at
  return PullsClaim(slug)
}

/**
 * What the window shows until its read ends: what was read for this very project and choice ([read]); else nothing
 * of another's. When `gh` was asked for the project less than a minute ago ([askedLately]) and nothing was read for
 * this choice, it says so: `gh` is not asked again so soon.
 */
fun pullsMeanwhile(read: PullsView?, askedLately: Boolean): PullsView = when {
  read != null -> read
  askedLately -> PullsView.Failed(PULLS_TOO_SOON, GhProblem.Other(PULLS_TOO_SOON))
  else -> PullsView.Waiting
}

/**
 * The `PATH` on which `gh` is looked for: null for the user's j3 (the login environment's, unchanged). In a dev home
 * ([devHome]) never the user's own `gh`: the folder of the stand-in of this run ([devGh]), or no folder at all —
 * then `gh` is not installed, whatever an earlier run left in the dev repository.
 */
fun pullsGhPath(devHome: Boolean, devGh: java.nio.file.Path?): String? = when {
  !devHome -> null
  devGh == null -> ""
  else -> devGh.parent?.toString().orEmpty()
}

/**
 * The pull requests of threads after a read of the open list: [threadPulls] for those in it; a thread whose stored
 * pull request ([stored]) was open and is in the list no more is null (merged or closed, not known which: no chip
 * says what was not read). A chip of a merged or closed one stays as it was read. Only the threads whose chip changes.
 * A list that is not [whole] (`gh` returned as many entries as it was asked for) may lack open pull requests: then
 * none is cleared.
 */
fun threadPullsAfter(
  branchThreads: Map<String, String>,
  stored: Map<String, PullRef?>,
  pulls: List<Pull>,
  now: Long,
  whole: Boolean,
): Map<String, PullRef?> {
  val found = threadPulls(branchThreads, pulls, now)
  val out = HashMap<String, PullRef?>()
  for (id in branchThreads.values) {
    val was = stored[id]
    // Stored after the list was asked (by a run that made it): newer than what the list says, and left as it is.
    if (was != null && was.readAt > now) continue
    val now0 = found[id] ?: if (whole && was?.state == PullState.OPEN) null else was
    if (now0 != was) out[id] = now0
  }
  return out
}
