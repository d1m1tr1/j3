package j3.ui.right

import j3.git.CommitResult
import j3.git.CommitSelection
import j3.git.CommitState

/** What is typed for the next commit of a thread: the message, and whether Amend is ticked. Kept in memory only. */
data class CommitDraft(val message: String = "", val amend: Boolean = false)

/**
 * The commit area at the bottom of Changes as it is drawn. [commit] says the two commit buttons can be pressed, and
 * [whyNot] why they cannot. [pushShown] says `Commit and Push…` is drawn. [amend] says Amend can be
 * ticked, in the More menu. [note] is the one line under the buttons, a problem when [problem] is true. [running] says a commit of
 * the thread runs: the note then has a Stop link.
 */
data class CommitAreaState(
  val shown: Boolean, val commit: Boolean, val pushShown: Boolean, val amend: Boolean, val note: String?, val problem: Boolean, val running: Boolean,
  val whyNot: String? = null,
  /** `Commit in: backend`: the one repository a commit acts on, in a place of several. Null where the thread's folder is its one repository. */
  val commitIn: String? = null,
  /** The repositories to choose from, each as its root and its name; empty when there is nothing to choose. */
  val repositories: List<Pair<String, String>> = emptyList(),
  /** What to commit before this repository: a submodule of it has changes of its own. */
  val before: String? = null,
)

/**
 * [state] for a place of several repositories: it names [target], the one repository that a commit acts on, as
 * [repos] name it. [choices] are the repositories with something uncommitted: they are offered when there is more
 * than one. [before] is what to commit first. With no [target] the state is as it was.
 */
fun inRepository(state: CommitAreaState, target: j3.repos.Repo?, choices: List<j3.repos.Repo>, repos: List<j3.repos.Repo>, before: String?): CommitAreaState {
  if (target == null) return state
  return state.copy(
    // The target is among the choices also when it has nothing uncommitted: the user picked it, and can pick another.
    commitIn = "Commit in: ${j3.repos.repoLabel(target, repos)}",
    repositories = repos.filter { repo -> repo.root == target.root || choices.any { it.root == repo.root } }.takeIf { it.size > 1 }?.map { it.root to j3.repos.repoLabel(it, repos) }.orEmpty(), before = before,
  )
}

/** The rows of the commit message box for a text of [lines] lines as they are drawn: two, more with the text, and eight at most. */
fun messageRows(lines: Int): Int = lines.coerceIn(2, 8)

/** What the `Commit` button says: `Amend commit` while Amend is on, so the user sees that the last commit changes. */
fun commitLabel(amend: Boolean): String = if (amend) "Amend commit" else "Commit"

/** The value of Amend after a wish to set it to [wanted]: it changes only where [allowed] says Amend can be ticked. */
fun amendAfter(allowed: Boolean, now: Boolean, wanted: Boolean): Boolean = if (allowed) wanted else now

/**
 * The words of the commit box on their ground in the theme that is [dark] or light: the placeholder, `Generate`, and
 * the label of the filled button, which is the window ground on the text colour. For the test of their contrast.
 */
fun commitBoxInks(dark: Boolean): List<j3.ui.Ink> {
  val palette = j3.ui.J3Palette
  return listOf(
    j3.ui.ink("Commit message placeholder", palette.boxDim, palette.window, dark),
    j3.ui.ink("Generate", palette.boxDim, palette.window, dark),
    // The label of the outline button is the one the painter uses: the look says it.
    j3.ui.Ink("Commit button", j3.ui.diff.buttonLook(main = false, on = false, enabled = true, hover = false, dark = dark).text, if (dark) palette.window.dark else palette.window.light),
    j3.ui.ink("Commit and Push… button", palette.window, palette.text, dark),
  )
}

/** What the note says while a commit runs. */
const val COMMITTING = "Committing…"

/** What the note says while a turn of the thread runs. A commit then takes the files as they are on disk at the press. */
const val TURN_RUNS_NOTE = "A turn is running. Files can still change."

/**
 * The commit area for the scope [scope] of a thread. It is not drawn for a thread with no project ([scratch]) and
 * in the scope Branch, where the merge button has its place. [selection] are the files a commit would take,
 * [message] and [amend] what the user typed and ticked, [amendRefusal] why the last commit is not amended,
 * [turnRuns] whether a turn of the thread runs, [branch] the branch of the thread's own, and [state] where its
 * commit is.
 *
 * A commit needs a message, no commit that runs, no refusal, and a file to commit or Amend ticked. A running turn
 * does not turn the buttons off: the note says the files can still change. One note at a time, the first that
 * applies: where the commit is, why the list is not committed from, why the last commit is not amended, that
 * there is nothing to commit, that a turn runs.
 */
fun commitAreaState(
  scope: ChangeScope, scratch: Boolean, selection: CommitSelection, message: String, amend: Boolean, amendRefusal: String?, turnRuns: Boolean, branch: String?,
  state: CommitState,
  /** The line of a path filter ([pathCommitLine]): said when no other note is. */
  pathLine: String? = null,
): CommitAreaState {
  if (scratch || scope == ChangeScope.BRANCH) return CommitAreaState(shown = false, commit = false, pushShown = false, amend = false, note = null, problem = false, running = false)
  val running = state is CommitState.Running
  val nothing = selection.paths.isEmpty() && !amend
  val whyNot = when {
    running -> "Commit: a commit of this thread is running. Wait until it ends, or stop it"
    selection.refusal != null -> "Commit: ${selection.refusal}"
    amend && amendRefusal != null -> "Commit: $amendRefusal"
    nothing -> "Commit: nothing to commit. No listed file has an uncommitted change"
    message.isBlank() -> "Commit: write a commit message first"
    else -> null
  }
  val (note, problem) = when {
    state is CommitState.Running -> COMMITTING to false
    state is CommitState.Done -> state.text to false
    state is CommitState.Failed -> state.reason to true
    selection.refusal != null -> selection.refusal to true
    amend && amendRefusal != null -> amendRefusal to true
    nothing -> "Nothing to commit." to false
    turnRuns -> TURN_RUNS_NOTE to false
    pathLine != null -> pathLine to false
    else -> null to false
  }
  return CommitAreaState(shown = true, commit = whyNot == null, pushShown = branch != null, amend = !running, note = note, problem = problem, running = running, whyNot = whyNot)
}

/** What the two commit buttons say under the pointer, with their keys. A button that cannot be pressed says why. While [amend] is on, `Commit` says it amends the last commit. */
fun commitTooltips(state: CommitAreaState, commitKey: String, pushKey: String, amend: Boolean = false): Pair<String, String> {
  fun keyed(words: String, key: String) = if (key.isBlank()) words else "$words ($key)"
  val why = state.whyNot
  return if (why != null) why to why.replaceFirst("Commit:", "Commit and Push:")
  else keyed(if (amend) "Amend the last commit" else "Commit the selected changes", commitKey) to keyed("Commit, then choose where to push", pushKey)
}


/**
 * What the area knows of the last commit while Amend is ticked: why it is not amended, and its message for an empty
 * box. [root] is the repository that commit is of: null for the folder of the thread.
 */
data class AmendView(
  val refusal: String?, val message: String?, val root: String? = null,
  /** The tick of Amend that this was read for: each tick has its own. */
  val token: Long = 0,
)

/**
 * [all] after the last commit was read for one tick of Amend of [threadId]. What was read ([read]) is taken only
 * while that very tick still waits for it: its token and its repository are those of [read]. A reading for a tick
 * that was taken back, or made again since, changes nothing.
 */
fun amendRead(all: Map<String, AmendView>, threadId: String, read: AmendView): Map<String, AmendView> {
  val waiting = all[threadId] ?: return all
  return if (waiting.token == read.token && waiting.root == read.root) all + (threadId to read) else all
}

/** What Amend says while the last commit is read: nothing is amended before it is known. */
const val AMEND_READING = "Reading the last commit…"

/** What Amend says when it was ticked while the commit area named another repository. */
const val AMEND_ELSEWHERE = "Amend was ticked for another repository. Untick it, and tick it again here."

/**
 * Why the last commit of the repository at [root] is not amended, with [amend] ticked; null when it is. While
 * it is not read yet nothing is amended. What is known of a last commit ([view]) holds for the repository it was read in alone.
 */
fun amendRefusalFor(amend: Boolean, view: AmendView?, root: String?): String? = when {
  !amend -> null
  view == null -> AMEND_READING
  view.root != root -> AMEND_ELSEWHERE
  else -> view.refusal
}

/** The scope the commit area is drawn for: that in front for the thread's own repository, and Uncommitted for another one, which has no other. */
fun commitScope(inFront: ChangeScope, ownTarget: Boolean): ChangeScope = if (ownTarget) inFront else ChangeScope.UNCOMMITTED

/**
 * The branch a push sends. From the folder of the thread ([root] is null) it is the branch of the thread's own;
 * from another repository it is the branch that repository is on. Null where there is nothing to push: no button is drawn.
 */
fun pushBranchIn(root: String?, threadBranch: String?, repoBranch: String?): String? = if (root == null) threadBranch else repoBranch

/**
 * The commits each thread made through the commit area in the repositories that are not its own, each with the
 * commit it was made on. Only such a commit is amended there: a commit that someone else put on top is not the
 * thread's. Kept in memory.
 */
class OwnCommits {
  private val made = HashMap<Triple<String, String, String>, String?>()

  /** Remembers that [threadId] made the commit [id] in [root], on top of [parent]. */
  fun note(threadId: String, root: String, id: String, parent: String?) = synchronized(this) {
    made[Triple(threadId, root, id)] = parent
  }

  /** Whether [head], the commit [root] is at, is one that [threadId] made there. */
  fun owns(threadId: String, root: String, head: String?): Boolean = synchronized(this) { head != null && Triple(threadId, root, head) in made }

  /** The commit that [id] was made on. */
  fun parentOf(threadId: String, root: String, id: String): String? = synchronized(this) { made[Triple(threadId, root, id)] }

  fun retain(threadIds: Set<String>) = synchronized(this) {
    made.keys.removeAll { it.first !in threadIds }
    Unit
  }
}

/**
 * Why the last commit of a repository that is not the thread's own is not amended; null when it is. [head] is the
 * commit it is at, [owned] says the thread made that very commit, and [onRemote] that a branch of a remote has it.
 */
fun amendRefusalElsewhere(head: String?, owned: Boolean, onRemote: Boolean): String? = when {
  head == null -> "There is no commit to amend."
  !owned -> "The last commit was not made in this thread, so j3 does not amend it."
  onRemote -> "The last commit is already on a remote, so j3 does not amend it."
  else -> null
}

/** The merge button merges the branch of the thread, in its own repository: it is not drawn while the commit area names another one. */
fun mergeFor(button: MergeButton?, ownTarget: Boolean): MergeButton? = button.takeIf { ownTarget }

/** Whether a push is asked for after a commit: only after one that was made, when the user pressed `Commit and Push…`, for a thread with a branch of its own. */
fun afterCommit(result: CommitResult?, andPush: Boolean, branch: String?): Boolean =
  // The commit went to the branch the folder is on. When that is not the thread's branch, a push of the thread's branch would not send it.
  result is CommitResult.Done && andPush && branch != null && result.branch == branch

/** What an entry of the More menu of Changes does. */
enum class MoreKey { GROUP, EXPAND_ALL, COLLAPSE_ALL, AMEND, PUSH, GIT_LOG, COMMIT_WINDOW }

/** One entry of the More menu of Changes. A null [key] is a separator. [checked] is null for an entry that has no tick. */
data class MoreEntry(val key: MoreKey?, val label: String, val checked: Boolean? = null)

/**
 * The entries of the More menu in the header of Changes, in their order. [grouped] and [amend] say the two ticks.
 * `Push…` is there only for a thread with a [branch] of its own.
 */
fun changesMore(branch: String?, grouped: Boolean, amend: Boolean): List<MoreEntry> = listOfNotNull(
  MoreEntry(MoreKey.GROUP, "Group by folder", grouped),
  MoreEntry(MoreKey.EXPAND_ALL, "Expand all"),
  MoreEntry(MoreKey.COLLAPSE_ALL, "Collapse all"),
  MoreEntry(null, ""),
  MoreEntry(MoreKey.AMEND, "Amend", amend),
  MoreEntry(MoreKey.PUSH, "Push…").takeIf { branch != null },
  MoreEntry(MoreKey.GIT_LOG, "Show Git Log"),
  MoreEntry(MoreKey.COMMIT_WINDOW, "Open Commit Window"),
)

/** Why Amend of the More menu cannot be ticked: the commit area is not there, or a commit runs. */
const val MORE_AMEND_OFF = "Amend needs the commit area, and no commit that runs."

/** An entry of the More menu as the popup lists it: whether it can run, and why not. A refused entry stays in the list. */
data class MoreItem(val entry: MoreEntry, val enabled: Boolean, val reason: String?)

/**
 * The items of the More menu for [entries]. [folds] gives the header action behind Group, Expand all and Collapse
 * all; one that cannot run says why. [amendEnabled] says whether Amend can be ticked.
 */
fun moreItems(entries: List<MoreEntry>, folds: Map<MoreKey, ActionView>, amendEnabled: Boolean): List<MoreItem> = entries.map { entry ->
  val view = entry.key?.let { folds[it] }
  when {
    entry.key == MoreKey.AMEND && !amendEnabled -> MoreItem(entry, false, MORE_AMEND_OFF)
    view != null && !view.enabled -> MoreItem(entry, false, view.reasonWhenDisabled)
    else -> MoreItem(entry, true, null)
  }
}

/** What each entry of the More menu does. */
class MoreHandlers(
  private val group: () -> Unit, private val expandAll: () -> Unit, private val collapseAll: () -> Unit, private val amend: () -> Unit,
  private val push: () -> Unit, private val gitLog: () -> Unit, private val commitWindow: () -> Unit,
) {
  /** Does what the entry [key] does. The caller has checked that it can run. */
  fun run(key: MoreKey) = when (key) {
    MoreKey.GROUP -> group()
    MoreKey.EXPAND_ALL -> expandAll()
    MoreKey.COLLAPSE_ALL -> collapseAll()
    MoreKey.AMEND -> amend()
    MoreKey.PUSH -> push()
    MoreKey.GIT_LOG -> gitLog()
    MoreKey.COMMIT_WINDOW -> commitWindow()
  }
}

/**
 * The button `Merge into main…' of the scope Branch as it is drawn. [tooltip] says what it does, or why it cannot be
 * pressed. [note] is the line under it, a problem when [problem] is true. [running] says the merge runs: the note
 * then has a Stop link. [settle] says the merge was made: the note then offers to settle the thread.
 */
data class MergeButton(val label: String, val enabled: Boolean, val tooltip: String, val note: String?, val problem: Boolean = false, val running: Boolean = false, val settle: Boolean = false)

/** What the line under the merge button offers after a merge: the thread is done, and the user is not left to find Settle. */
const val SETTLE_AFTER_MERGE = "Settle this thread"

/**
 * The merge button for the scope [scope] of a thread; null where it is not drawn: in every scope but Branch, and
 * with no [base] to merge into. [branch] is the branch of the thread's own, [ahead] the commits it has that [base]
 * lacks (null while they are not counted), and [state] where its merge is. The button can be pressed for a thread
 * with a branch of its own that is ahead of the base, while no merge of it is read or runs.
 */
fun mergeButton(scope: ChangeScope, branch: String?, base: String?, ahead: Int?, state: j3.git.MergeState): MergeButton? {
  if (scope != ChangeScope.BRANCH || base == null) return null
  val label = "Merge into $base…"
  val busy = state is j3.git.MergeState.Reading || state is j3.git.MergeState.Running || state is j3.git.MergeState.Asking
  val why = when {
    branch == null -> "this thread has no branch of its own"
    busy -> "a merge of this thread is under way"
    ahead == null -> "the commits of this branch are not counted yet"
    ahead == 0 -> "$base already has every commit of this branch"
    else -> null
  }
  val (note, problem) = when (state) {
    j3.git.MergeState.Idle, is j3.git.MergeState.Asking -> null to false
    j3.git.MergeState.Reading -> "Reading the branches…" to false
    is j3.git.MergeState.Running -> "Merging…" to false
    is j3.git.MergeState.Done -> state.text to false
    is j3.git.MergeState.Failed -> state.reason to true
  }
  return MergeButton(
    label, enabled = why == null, tooltip = if (why == null) "Merge this branch into $base locally" else "Merge into $base: $why", note = note, problem = problem,
    running = state is j3.git.MergeState.Running, settle = state is j3.git.MergeState.Done,
  )
}
