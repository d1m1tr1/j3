package j3.pulls

import j3.git.PushPlan

/*
 * `Commit & PR` and the Changes › Pull request block (boards `Ship` 1–3, `Pulls` 4), the pure part: the repository
 * a dev run names, the block's words, what the sheet says it will do, what it says while it runs, the order of the
 * steps and how a run ends. Nothing here starts git or `gh`.
 */

/**
 * The file beside a dev run's stand-in `gh` (`<j3 home>/fake-gh/slug`) that names the repository on github.com, one
 * line `owner/name`, for a dev run whose push goes to a local bare repository. Read in a dev home only.
 */
const val DEV_SLUG_FILE: String = "slug"

/**
 * The repository on github.com a pull request goes to: in a dev home ([devHome]) the one [readDev] names, when it
 * names one; else [origin]'s. Outside a dev home [readDev] is never called.
 */
fun shipSlug(devHome: Boolean, readDev: () -> String?, origin: () -> String?): String? {
  if (devHome) readDev()?.trim()?.takeIf { slugOk(it) && !it.startsWith(".") }?.let { return it }
  return origin()
}

/** The Changes › Pull request block: its chip, the line beside it, its button (null: none), the page `Open in browser` opens, and `read 2m ago`. */
data class PullBlock(val chip: String?, val tone: PullTone?, val line: String, val button: String?, val openUrl: String?, val readLine: String?)

const val PUSH_AND_CREATE: String = "Push & create PR…"

private fun readAgo(readAt: Long, now: Long): String {
  val minutes = (now - readAt).coerceAtLeast(0) / 60_000
  return when {
    minutes < 1 -> "read just now"
    minutes < 60 -> "read ${minutes}m ago"
    minutes < 24 * 60 -> "read ${minutes / 60}h ago"
    else -> "read ${minutes / (24 * 60)}d ago"
  }
}

/**
 * The block for a thread whose branch's pull request is [pull] as last read; [asked] says `gh` was asked and named
 * none. An open one is linked; a merged or closed one takes no more commits, so a new one can be made.
 */
fun pullBlock(pull: PullRef?, asked: Boolean, base: String?, now: Long): PullBlock {
  // A base the thread did not choose is not named here: the sheet asks git for the repository's own.
  val baseLine = base?.trim()?.takeIf { it.isNotEmpty() }?.let { "base ${oneLine(it.take(400), 100)}" }
  if (baseLine == null) {
    if (pull == null) return PullBlock(null, null, if (asked) "none yet" else "", PUSH_AND_CREATE, null, null)
    val open = pull.state == PullState.OPEN
    return PullBlock(pullChip(pull, true, null), pullTone(pull), "", if (open) null else PUSH_AND_CREATE, pull.url, readAgo(pull.readAt, now))
  }
  if (pull == null) return PullBlock(null, null, if (asked) "none yet · $baseLine" else baseLine, PUSH_AND_CREATE, null, null)
  val open = pull.state == PullState.OPEN
  return PullBlock(pullChip(pull, true, null), pullTone(pull), baseLine, if (open) null else PUSH_AND_CREATE, pull.url, readAgo(pull.readAt, now))
}

/** What the sheet shows before anything runs. A line is null for a step that is not taken. */
data class ShipSheet(
  val heading: String, val commitLine: String?, val pushLine: String?, val pullLine: String?, val title: String, val body: String, val button: String, val refusal: String?,
  val repositories: ShipRepositories? = null,
)

/** Where a push goes, as the sheet names it: `github.com/you/sintick-platform`, without scheme, user or `.git`; a local folder as it is. */
fun pushPlace(address: String): String {
  val text = j3.git.shownRemote(address).trim()
  val scp = Regex("^[A-Za-z0-9._-]+@([A-Za-z0-9.-]+):(.+)$").matchEntire(text)
  val place = when {
    scp != null -> scp.groupValues[1] + "/" + scp.groupValues[2]
    "://" in text -> text.substringAfter("://")
    else -> text
  }
  return oneLine(place.removeSuffix("/").removeSuffix(".git").take(1_200), 300)
}

private fun heading(steps: List<ShipStep>, open: PullRef?): String {
  val commit = ShipStep.COMMIT in steps
  if (ShipStep.CREATE in steps) return when {
    commit -> "Commit, push and create a pull request"
    ShipStep.PUSH in steps -> "Push and create a pull request"
    else -> "Create a pull request"
  }
  val to = if (open != null) " to pull request #${open.number}" else ""
  return if (commit) "Commit and push$to" else "Push$to"
}

/**
 * What the sheet says for [plan]: [files] files committed with [message] (its first line in the Commit row; the
 * pull request's title and body start from it, else from the thread's title), [branch] pushed by [pushTo], the
 * pull request made in [slug] into [base]. [open] is the branch's open pull request, which takes the commit.
 */
fun shipSheet(plan: ShipPlan, files: Int, message: String, threadTitle: String, branch: String, pushTo: PushPlan, slug: String?, base: String, open: PullRef? = null): ShipSheet {
  val steps = if (plan.refusal == null) plan.steps else stepsOf(plan.button)
  val lines = message.replace("\r\n", "\n").split('\n')
  val subject = lines.firstOrNull().orEmpty()
  val body = lines.drop(1).joinToString("\n")
  val (title, text) = pullDraft(subject, body, threadTitle)
  val openRef = open ?: Regex("#(\\d+)$").find(plan.button)?.groupValues?.get(1)?.toIntOrNull()?.let { PullRef(it, PullState.OPEN, false, "", 0) }
  return ShipSheet(
    heading = heading(steps, openRef),
    commitLine = if (ShipStep.COMMIT in steps) (if (files == 1) "1 file" else "$files files") + oneLine(subject.take(1_200), 300).trim().let { if (it.isEmpty()) "" else " · $it" } else null,
    pushLine = if (ShipStep.PUSH in steps) "${oneLine(branch.take(1_000), 250)} → origin" + ((pushTo as? PushPlan.Ready)?.let { " · ${pushPlace(it.address)}" } ?: "") else null,
    pullLine = if (ShipStep.CREATE in steps && slug != null) "in $slug · into ${oneLine(base.take(400), 100)}" else null,
    title = title, body = text, button = plan.button, refusal = plan.refusal,
  )
}

/** The steps a button's words name: for a sheet that cannot run, which still says what was wanted. */
private fun stepsOf(button: String): List<ShipStep> = listOfNotNull(
  ShipStep.COMMIT.takeIf { button.startsWith("Commit") },
  ShipStep.PUSH.takeIf { "push" in button.lowercase() },
  ShipStep.CREATE.takeIf { "create" in button.lowercase() },
)

/** The words of the sheet's button for [steps] alone: what a run that stopped half-way offers again. */
fun shipButton(steps: List<ShipStep>): String = when {
  ShipStep.CREATE in steps && ShipStep.COMMIT in steps -> "Commit, push and create PR"
  ShipStep.CREATE in steps && ShipStep.PUSH in steps -> "Push and create PR"
  ShipStep.CREATE in steps -> "Create PR"
  ShipStep.COMMIT in steps -> "Commit and push"
  else -> "Push"
}

/** While it runs: each step that is [done] (true) with what came of it, then the one that runs now (null). */
fun shipProgress(steps: List<ShipStep>, done: List<ShipStep>, commit: String?, branch: String): List<Pair<Boolean?, String>> {
  val name = oneLine(branch.take(1_000), 250)
  val out = ArrayList<Pair<Boolean?, String>>()
  for (step in steps) {
    if (step in done) out += true to when (step) {
      ShipStep.COMMIT -> if (commit != null) "Committed $commit" else "Committed"
      ShipStep.PUSH -> "Pushed $name"
      ShipStep.CREATE -> "Created the pull request"
    }
    else {
      out += null to when (step) {
        ShipStep.COMMIT -> "Committing"
        ShipStep.PUSH -> "Pushing $name"
        ShipStep.CREATE -> "Creating the pull request"
      }
      break
    }
  }
  return out
}

/** How one step ended: done, with the commit made or the pull request's number; or failed, with one plain sentence. */
sealed interface StepEnd {
  data class Done(val commit: String? = null, val number: Int? = null) : StepEnd
  data class Failed(val reason: String) : StepEnd
}

/** How a run ended: what was [done], the step that [failed] and why, and the steps [left] to offer again. */
data class ShipEnd(val done: List<ShipStep>, val failed: ShipStep?, val reason: String?, val commit: String?, val number: Int?, val left: List<ShipStep>) {
  /** The sentence the sheet and the block say: `Committed 59819cb. Pushed j3/paste-fix. The pull request was not created: …` */
  fun sentence(branch: String?): String = shipEnded(done, failed, reason, commit, number, branch)
}

/**
 * Runs [steps] in order with [act], telling [progress] what is done before each; the first that fails ends the run.
 * What did not run is left to offer again.
 */
fun runShip(steps: List<ShipStep>, act: (ShipStep) -> StepEnd, progress: (List<ShipStep>) -> Unit): ShipEnd {
  val done = ArrayList<ShipStep>()
  var commit: String? = null
  var number: Int? = null
  for ((at, step) in steps.withIndex()) {
    progress(done.toList())
    // A step that throws ends the run as one that failed: nothing after it runs, and the sheet says so.
    val result = try {
      act(step)
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (_: Exception) {
      StepEnd.Failed(SHIP_STEP_BROKE)
    }
    when (val end = result) {
      is StepEnd.Done -> {
        done += step
        end.commit?.let { commit = it }
        end.number?.let { number = it }
      }
      is StepEnd.Failed -> return ShipEnd(done.toList(), step, end.reason, commit, number, steps.drop(at))
    }
  }
  return ShipEnd(done.toList(), null, null, commit, number, emptyList())
}

/**
 * The pull request of [branch] among [pulls] (`gh`'s list of every state for that head): an open one if there is
 * one, else the newest by number. Null for none.
 */
fun branchPull(pulls: List<Pull>, branch: String, now: Long): PullRef? {
  val mine = pulls.filter { it.head == branch }
  val pull = mine.firstOrNull { it.state == PullState.OPEN } ?: mine.maxByOrNull { it.number } ?: return null
  return PullRef(pull.number, pull.state, pull.draft, pull.url, now)
}

/** What a step that broke inside j3 says. */
const val SHIP_STEP_BROKE: String = "j3 could not finish this step. Nothing after it was done."

/** [next], a run of what [previous] left, as one run: what both did, and how the last one ended. */
fun continued(previous: ShipEnd, next: ShipEnd): ShipEnd =
  ShipEnd(previous.done + next.done, next.failed, next.reason, next.commit ?: previous.commit, next.number ?: previous.number, next.left)

/** The title as `gh pr create` takes it: one line of at most 300 characters, no control character. Empty: none. */
fun shipTitle(text: String): String = oneLine(text.take(4_000), 300).trim()

/**
 * The repository a pull request goes to, of the very address the push goes to ([address]): in a dev home the one
 * [readDev] names when it names one; else the address's own on github.com. Outside a dev home [readDev] is never called.
 */
fun slugForPush(devHome: Boolean, readDev: () -> String?, address: String): String? = shipSlug(devHome, readDev) { repoSlug(address) }

const val SHIP_NO_BASE: String = "j3 cannot tell which branch the pull request goes into: the repository names no default branch. Choose a base for the thread first."

/**
 * The branch a pull request goes into: the thread's [chosen] base; else the repository's own default branch as git
 * knows it locally ([originHead], what `refs/remotes/origin/HEAD` points at); null when neither says one. Never a guess.
 */
fun pullBase(chosen: String?, originHead: String?): String? {
  chosen?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
  val name = originHead?.trim()?.removePrefix("refs/remotes/")?.removePrefix("origin/")?.takeIf { it.isNotEmpty() } ?: return null
  return name.takeIf { !it.startsWith("-") && ".." !in it && it.none { c -> c.isWhitespace() || c.isISOControl() || c in "~^:?*[\\" } }
}

data class ShipRepositories(val name: String, val slug: String?, val note: String?)

internal fun shipRepositories(repos: List<j3.repos.Repo>, folder: String, slug: String?, changed: Set<String>): ShipRepositories? {
  if (repos.size < 2) return null
  val own = j3.changes.ownRepo(folder, repos) ?: return null
  val others = repos.filter { it.root != folder && it.root in changed }.map { shown(j3.repos.repoLabel(it, repos), 200) }
  val note = if (others.isEmpty()) null else pullWords("excluded", others.joinToString(", "))
  return ShipRepositories(shown(own.name, 200), slug, note)
}
