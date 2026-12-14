package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.changes.ThreadChanges
import j3.changes.TurnSnapshot

/**
 * Which changes the Changes tab lists. [label] is what the drop-down says for every scope but [BRANCH]: that one
 * names the branch it compares with ([scopeLabel]).
 */
enum class ChangeScope(val label: String) { SINCE_START("Since start"), THIS_TURN("This turn"), UNCOMMITTED("Uncommitted"), BRANCH("Branch") }

/** What the drop-down says for [scope]. [base] is the branch that the thread is compared with: `Branch vs develop`. */
fun scopeLabel(scope: ChangeScope, base: String?): String = if (scope == ChangeScope.BRANCH) "Branch vs ${base ?: "base"}" else scope.label

/**
 * The branch that the scope [ChangeScope.BRANCH] compares a thread with. It is the [recorded] base branch of the
 * thread when that is a local branch. Else, for a thread with a branch of its own ([ownBranch]), it is the branch
 * that the checkout of its project is on ([projectBranch]), when that is another branch. Else there is none.
 * [local] are the local branches of the repository among these names.
 */
fun branchBase(recorded: String?, ownBranch: String?, projectBranch: String?, local: Set<String>): String? = when {
  recorded != null && recorded in local -> recorded
  // A thread that works in the checkout itself is on the checkout's branch: there is no other branch to name.
  ownBranch != null && projectBranch != null && projectBranch != ownBranch && projectBranch in local -> projectBranch
  else -> null
}

/**
 * The scopes the tab offers, in the order of the drop-down. "This turn" only for a thread whose last turn has a
 * snapshot from before it, taken or on its way. The branch scope only for a thread with a [base] to compare with.
 */
fun scopesFor(turn: TurnSnapshot, base: String? = null): List<ChangeScope> = ChangeScope.entries.filter {
  when (it) {
    ChangeScope.THIS_TURN -> turn != TurnSnapshot.None
    ChangeScope.BRANCH -> base != null
    else -> true
  }
}

/** The scope the tab shows for the scope [picked]: a scope that is not offered gives way to since start. */
fun scopeShown(picked: ChangeScope, turn: TurnSnapshot, base: String? = null): ChangeScope = if (picked in scopesFor(turn, base)) picked else ChangeScope.SINCE_START

/** The scope drop-down beside the title of Changes: the scope that is shown, the scopes it offers, and the [base] that the branch scope names. */
data class ScopeMenu(val label: String, val entries: List<ChangeScope>, val base: String? = null)

fun scopeMenu(picked: ChangeScope, turn: TurnSnapshot, base: String? = null): ScopeMenu =
  ScopeMenu(scopeLabel(scopeShown(picked, turn, base), base), scopesFor(turn, base), base)

/** The left of the line for the branch scope: `18 files · 30 commits ahead`. [ahead] is null when the commits could not be counted. */
fun branchSummary(files: Int, ahead: Int?): String = filesText(files) + (ahead?.let { " · $it ${if (it == 1) "commit" else "commits"} ahead" } ?: "")

/**
 * The line under the header of Changes: `2 files  +102  −2` at the left, `branch: 18 files` at the right. For the
 * branch scope the left is `18 files · 30 commits ahead`, and the right is not there. [added]
 * and [removed] are null when nothing changed, for a list that is cut, and when the lines of a file could not be
 * counted: such totals are not those of the changes.
 */
data class ChangesSummary(val files: String, val added: String?, val removed: String?, val branch: String?)

/**
 * The totals in the header: the lines [added] and [removed] (`+12`, `−2`), and the count of files as [tip], which is
 * their tooltip.
 */
data class HeaderTotals(val added: String?, val removed: String?, val tip: String)

/** What the header says of the changes, at its right; null while nothing is read. */
fun headerTotals(summary: ChangesSummary?): HeaderTotals? = summary?.let { HeaderTotals(it.added, it.removed, it.files) }

/** The tooltip of the totals for [files] files: `1 file`, `4 files`. */
fun totalsTip(files: Int): String = if (files == 1) "1 file" else "$files files"

/**
 * The tooltip of the Review icon: its [words] alone while it can be pressed, and the [reason] after them when it cannot.
 * The whole of what a press asks for is the accessible description.
 */
fun reviewTooltip(words: String, enabled: Boolean, reason: String): String =
  if (enabled || reason.isBlank() || reason == words) words else "$words: $reason"

/**
 * The words of the line under the header: the branch's count. The totals are the header's ([headerTotals]), and so is
 * the turning mark of a refresh that runs ([headerTurns]).
 */
@Suppress("UNUSED_PARAMETER")
fun belowHeader(summary: ChangesSummary?, busy: Boolean): List<String> =
  listOfNotNull(summary?.branch)

/** The summary of a place of several repositories: none while no repository of it was read ([anyRead]), so the header says no count. */
fun severalSummary(anyRead: Boolean, count: Int, added: String?, removed: String?): ChangesSummary? =
  if (!anyRead) null else ChangesSummary(filesText(count), added, removed, null)

private fun filesText(count: Int): String = totalsTip(count)

/** Every changed file of [changes], listed or not. */
private fun fileCount(changes: ThreadChanges): Int = changes.files.size + changes.notListed + changes.unnamed

/**
 * The line for [changes] read in [scope]. [sinceStart] is what the thread's branch changed since the thread started.
 * It is not said for the scope Since start, which is that list, for the branch scope, which is about the branch
 * itself, or while it is not read. Null while [changes] are not read, and when they cannot be read.
 */
fun changesSummary(scope: ChangeScope, changes: ThreadChanges?, sinceStart: ThreadChanges?): ChangesSummary? {
  if (changes == null || changes.problem != null) return null
  // A new file whose lines could not be counted makes the totals too small.
  val whole = changes.files.isNotEmpty() && changes.notListed == 0 && changes.unnamed == 0 && changes.uncounted == 0
  val ofBranch = scope == ChangeScope.SINCE_START || scope == ChangeScope.BRANCH
  val branch = sinceStart?.takeIf { !ofBranch && it.problem == null }?.let { "branch: ${filesText(fileCount(it))}" }
  val files = if (scope == ChangeScope.BRANCH) branchSummary(fileCount(changes), changes.ahead) else filesText(fileCount(changes))
  return ChangesSummary(files, if (whole) "+${changes.added}" else null, if (whole) "−${changes.removed}" else null, branch)
}

/**
 * What the user picked in a thread's Changes tab. [selected] is a path relative to the thread's folder. [notice] is a
 * line about a file that was asked for and cannot be shown. Kept in memory, for as long as the thread is there.
 */
data class ChangesChoice(
  val scope: ChangeScope = ChangeScope.SINCE_START, val selected: String? = null, val notice: String? = null,
  /** The groups that are closed, each by its key ([ChangeRow.Folder.key]). Every group is open at first. */
  val collapsed: Set<String> = emptySet(),
  /** The junk files are listed with the other files ([j3.changes.junkLine]). Off at first. */
  val showJunk: Boolean = false,
  /** In a place of several repositories: the root of the repository that was picked to commit in. */
  val commitIn: String? = null,
  /** The moved pointers of submodules that a commit leaves out, each by its key ([pointerKey]). Every pointer is ticked at first. */
  val pointersOff: Set<String> = emptySet(),
)

/** What the scope menu says under the pointer in a place of several repositories: the other scopes are of one tree. */
const val ONE_REPOSITORY_SCOPES = "Since start needs one repository"

/**
 * The scopes of a thread that works in [folder], in a place with the repositories [repos]. A thread whose folder is
 * itself a repository has every scope of [scopesFor], whatever else the place holds. A thread in a folder that only
 * holds repositories has what is uncommitted in each, and nothing else: the other scopes are of one tree.
 */
fun scopesIn(folder: String, repos: List<j3.repos.Repo>, turn: TurnSnapshot, base: String?): List<ChangeScope> =
  if (j3.changes.severalRepositories(repos, folder)) listOf(ChangeScope.UNCOMMITTED) else scopesFor(turn, base)

/** What the scope chip says under the pointer for a thread in [folder]. */
fun scopeTip(folder: String, repos: List<j3.repos.Repo>): String = if (j3.changes.severalRepositories(repos, folder)) ONE_REPOSITORY_SCOPES else "Which changes are listed"

/**
 * What the Changes tab shows. [selected] is one of [files], or null. [note] is a line above the list: a problem
 * when [problem] is true.
 */
data class ChangesTabState(
  val scope: ChangeScope, val files: List<FileChange>, val totals: String, val selected: String?, val note: String?, val problem: Boolean = false,
  /** The branch that the branch scope compares with. */
  val base: String? = null,
) {
  /** What the chip of the header says: the scope of the files that this state lists. */
  val scopeLabel: String get() = scopeLabel(scope, base)
}

/** The scope drop-down for the list that [state] holds: its label is the scope of that list, and of no other read. */
fun scopeMenu(state: ChangesTabState, turn: TurnSnapshot): ScopeMenu = ScopeMenu(state.scopeLabel, scopesFor(turn, state.base), state.base)

/**
 * The tab's state for [changes] read in [scope]; null [changes] are not read yet. A [selected] file that is not
 * among the changes gives way to the first file, and the note says so. [notice] comes first in the note. [base] is
 * the branch that the branch scope compares with; [project] is named when the list is empty ([emptyChangesWords]).
 */
fun changesTabState(scope: ChangeScope, changes: ThreadChanges?, selected: String?, notice: String? = null, base: String? = null, project: String = ""): ChangesTabState {
  if (changes == null) return ChangesTabState(scope, emptyList(), "", null, notice, base = base)
  if (changes.problem != null) return ChangesTabState(scope, emptyList(), "", null, listOfNotNull(notice, changes.problem).joinToString(" "), problem = true, base = base)
  val files = changes.files
  val shown = selected?.takeIf { path -> files.any { it.path == path } } ?: files.firstOrNull()?.path
  val notes = listOfNotNull(
    notice,
    selected?.takeIf { it != shown }?.let { "$it is not among the changes." },
    if (files.isEmpty() && changes.unnamed == 0) emptyChangesWords(scope, project, base) else null,
    changes.notListed.takeIf { it > 0 }?.let { "Only the first ${files.size} files are listed: $it more are not shown." },
    changes.unnamed.takeIf { it > 0 }?.let { if (it == 1) "1 file with a name j3 cannot show is left out." else "$it files with names j3 cannot show are left out." },
  )
  // The totals of a list that was cut off, or that leaves files out, are not the totals of the changes.
  val totals = if (files.isEmpty() || changes.notListed > 0 || changes.unnamed > 0) "" else "+${changes.added} −${changes.removed}"
  return ChangesTabState(scope, files, totals, shown, notes.joinToString(" ").ifEmpty { null }, base = base)
}

/**
 * What an empty list of changes says, in the words of Files › Changed (board `FilesStates`, section 4): `No changes
 * in j3.` The whole work of the thread, Since start, is the board's sentence itself; a narrower scope is named in it,
 * since the project may well have changes outside it: `No uncommitted changes in j3.`, `No changes in j3 in this
 * turn.`, `No changes in j3 against main.`
 */
fun emptyChangesWords(scope: ChangeScope, project: String, base: String?): String {
  val name = j3.git.lineOf(project.take(400), 80).trim()
  val inProject = if (name.isEmpty()) "" else " in $name"
  return when (scope) {
    ChangeScope.SINCE_START -> "No changes$inProject."
    ChangeScope.UNCOMMITTED -> "No uncommitted changes$inProject."
    ChangeScope.THIS_TURN -> "No changes$inProject in this turn."
    ChangeScope.BRANCH -> "No changes$inProject against " + (base?.let { j3.git.lineOf(it.take(400), 80).trim() }?.ifEmpty { null } ?: "the base branch") + "."
  }
}

/** The text of the button that comments on lines [startLine] to [endLine], counted from 1. */
fun commentRange(startLine: Int, endLine: Int): String {
  val first = minOf(startLine, endLine)
  val last = maxOf(startLine, endLine)
  return if (first == last) "Comment on line $first" else "Comment on lines $first–$last"
}

/** The lines a comment is about, counted from 0: of the file as it is now when [now] is true, else of the file as it was. */
data class CommentLines(val now: Boolean, val first: Int, val last: Int)

/**
 * The lines of the file that a selection in the one-column diff covers. [selected] has, for each selected line of the
 * diff, its line in the file as it was and its line in the file as it is now, -1 where the line is not on that side.
 * The comment is about the file as it is now when any selected line is in it; a selection of removed lines only is
 * about the file as it was. Null when no selected line is on either side.
 */
fun commentLines(selected: List<Pair<Int, Int>>): CommentLines? {
  val now = selected.map { it.second }.filter { it >= 0 }
  if (now.isNotEmpty()) return CommentLines(true, now.min(), now.max())
  val before = selected.map { it.first }.filter { it >= 0 }
  if (before.isNotEmpty()) return CommentLines(false, before.min(), before.max())
  return null
}

const val CHANGES_PREVIOUS = "j3.Changes.PreviousChange"
const val CHANGES_NEXT = "j3.Changes.NextChange"
const val CHANGES_COMMENT = "j3.Changes.CommentOnLines"
const val CHANGES_OPEN = "j3.Changes.OpenInEditor"
const val CHANGES_COLLAPSE = "j3.Changes.CollapseUnchanged"
const val CHANGES_OPTIONS = "j3.Changes.DiffOptions"

/** The actions of the toolbar above the diff, in the order their buttons are drawn. */
val CHANGES_ACTION_IDS: List<String> = listOf(CHANGES_PREVIOUS, CHANGES_NEXT, CHANGES_COMMENT, CHANGES_OPEN, CHANGES_COLLAPSE, CHANGES_OPTIONS)

/** The names an [ActionView] gives its icon. The window maps each to a picture. */
val CHANGES_ICONS: Set<String> = setOf("previous", "next", "comment", "openInEditor", "collapse", "expand", "options", "refresh", "group", "expandAll", "collapseAll")

/**
 * One icon button as it is drawn. [id] is the id of its action in `plugin.xml`. [icon] is one of [CHANGES_ICONS].
 * [tooltip] is the name of the action, and its key when it has one. [reasonWhenDisabled] says why the button
 * cannot be pressed and what to do about it.
 */
data class ActionView(val id: String, val icon: String, val tooltip: String, val enabled: Boolean, val reasonWhenDisabled: String? = null) {
  /** What the button says under the pointer. */
  val hover: String get() = if (enabled) tooltip else reasonWhenDisabled ?: tooltip
}

/**
 * What the toolbar above the diff depends on. [thread] is false with no thread in front and for a thread with no
 * project. [selected] is the file that is chosen. [deleted] says that file is gone from the folder. [diff] is true
 * while a text diff of it is on screen. [lines] are the lines selected in the diff. [commenting] is true while the
 * comment box is open. [previous] and [next] say whether a change is above and below the caret. [collapsed] is
 * true while the unchanged lines are folded.
 */
data class ChangesActionsState(
  val thread: Boolean, val selected: String? = null, val deleted: Boolean = false, val diff: Boolean = false, val lines: CommentLines? = null,
  val commenting: Boolean = false, val previous: Boolean = false, val next: Boolean = false, val collapsed: Boolean = false,
)

/**
 * The icon buttons of the toolbar above the diff, in the order they are drawn. A button that can never work in
 * this view is not in the list. [shortcuts] gives the key of an action id as text.
 */
fun changesActions(state: ChangesActionsState, shortcuts: Map<String, String> = emptyMap()): List<ActionView> {
  if (!state.thread) return emptyList()
  fun named(id: String, name: String) = shortcuts[id]?.takeIf { it.isNotBlank() }?.let { "$name  $it" } ?: name
  fun on(id: String, icon: String, name: String) = ActionView(id, icon, named(id, name), true)
  fun off(id: String, icon: String, name: String, subject: String, why: String) = ActionView(id, icon, named(id, name), false, "$subject: $why")
  // Why the buttons that work on the diff do nothing, when there is no diff.
  val noDiff = when {
    state.selected == null -> "choose a file first"
    !state.diff -> "this file is not shown as a text diff"
    else -> null
  }
  val previous = when {
    noDiff != null -> off(CHANGES_PREVIOUS, "previous", "Previous Change", "Previous change", noDiff)
    !state.previous -> off(CHANGES_PREVIOUS, "previous", "Previous Change", "Previous change", "no change is above the caret")
    else -> on(CHANGES_PREVIOUS, "previous", "Previous Change")
  }
  val next = when {
    noDiff != null -> off(CHANGES_NEXT, "next", "Next Change", "Next change", noDiff)
    !state.next -> off(CHANGES_NEXT, "next", "Next Change", "Next change", "no change is below the caret")
    else -> on(CHANGES_NEXT, "next", "Next Change")
  }
  val range = state.lines?.let { commentRange(it.first + 1, it.last + 1) + if (it.now) "" else " (as it was)" }
  val comment = when {
    noDiff != null -> off(CHANGES_COMMENT, "comment", "Comment on lines", "Comment on lines", noDiff)
    range == null -> off(CHANGES_COMMENT, "comment", "Comment on lines", "Comment on lines", "select lines in the diff first")
    state.commenting -> off(CHANGES_COMMENT, "comment", range, range, "add or cancel the open comment first")
    else -> on(CHANGES_COMMENT, "comment", range)
  }
  val open = when {
    // The file is gone: there is nothing to open.
    state.deleted -> null
    state.selected == null -> off(CHANGES_OPEN, "openInEditor", "Open in Editor", "Open in editor", "choose a file first")
    else -> on(CHANGES_OPEN, "openInEditor", "Open in Editor")
  }
  val collapse = when {
    noDiff != null -> off(CHANGES_COLLAPSE, "collapse", "Collapse Unchanged Lines", "Collapse unchanged lines", noDiff)
    state.collapsed -> on(CHANGES_COLLAPSE, "expand", "Show Unchanged Lines")
    else -> on(CHANGES_COLLAPSE, "collapse", "Collapse Unchanged Lines")
  }
  val options = if (noDiff != null) off(CHANGES_OPTIONS, "options", "Diff Options", "Diff options", noDiff) else on(CHANGES_OPTIONS, "options", "Diff Options")
  return listOfNotNull(previous, next, comment, open, collapse, options)
}

/**
 * Whether the action of [view] runs now. [byName] is true for a press of its button and for a pick in the palette.
 * A key runs it only with the focus in the Changes window, and not while the user types a comment there.
 */
fun changesActionRuns(view: ActionView?, byName: Boolean, focusInChanges: Boolean, typing: Boolean): Boolean =
  view?.enabled == true && (byName || (focusInChanges && !typing))

/**
 * Whether [filter] lists the change at [path], from the top of the thread's folder: a turn by the very path of each of
 * its documents; a file by its path; a folder by `path/` as a start, and the top (an empty path) all.
 */
fun listedBy(filter: ChangesFilter, path: String): Boolean = when (filter) {
  is ChangesFilter.Turn -> path in filter.paths
  is ChangesFilter.Path -> if (!filter.folder) path == filter.path else filter.path.isEmpty() || path.startsWith(filter.path.trimEnd('/') + "/")
}

/** The changes among [all] that [filter] lists, in the order they had. A path is the very path of a change: no name alone. */
fun filterChanges(all: List<FileChange>, filter: ChangesFilter): List<FileChange> = all.filter { listedBy(filter, it.path) }

/**
 * The selection of a [ChangesFilter.Path]: the uncommitted files of [listed] that the read [changes] has, and no
 * pointer. A list that is cut off refuses, as Commit does with no filter; a read that failed takes nothing.
 */
fun filteredSelection(listed: List<FileChange>, changes: ThreadChanges?): j3.git.CommitSelection {
  val whole = j3.git.commitSelection(changes)
  if (whole.refusal != null || changes == null || changes.problem != null) return whole
  val shown = listed.mapTo(HashSet()) { it.path }
  val open = changes.files.filter { !it.committed && it.path in shown }
  return j3.git.CommitSelection(open.filter { !it.untracked }.map { it.path }, open.filter { it.untracked }.map { it.path }, null)
}

/**
 * How many files changed in all while the filter of a turn is on, each once: the files the list shows without the
 * filter ([shown], where a file that a repository beside lists too is left out), those the reading did not list or
 * could not name, and those of the repositories beside ([beside]), where the shadowed file is counted.
 */
fun filteredTotal(shown: Int, notListed: Int, unnamed: Int, beside: Int): Int = shown + notListed + unnamed + beside

/**
 * The line under the header while the filter of a turn is on: the [listed] files among [all] that changed, `4 of 6
 * files`, and the lines of the listed ones when they are [counted].
 */
fun filteredSummary(listed: List<FileChange>, all: Int, counted: Boolean, unit: Boolean = true): ChangesSummary {
  val lines = counted && listed.isNotEmpty()
  // A path filter says `1 of 4`, as the board draws it; the filter of a turn names the files.
  return ChangesSummary("${listed.size} of $all${if (!unit) "" else if (all == 1) " file" else " files"}", if (lines) "+${listed.sumOf { it.added }}" else null, if (lines) "−${listed.sumOf { it.removed }}" else null, null)
}

/** Every changed file of [changes], listed or not, as the line under the header counts them. */
fun changedFiles(changes: ThreadChanges): Int = fileCount(changes)

/** What one Changes tab lists alone, of the thread [threadId]. View state of the tab: gone with its thread. */
sealed interface ChangesFilter {
  val threadId: String

  /** The documents that turn [turn] wrote: their [paths] from the top of the thread's folder. Changes has no Commit then. */
  data class Turn(override val threadId: String, val turn: Int, val paths: Set<String>) : ChangesFilter

  /** One file, or one folder ([folder]; the top for an empty [path]), from the top of the thread's folder. Commit takes what it lists. */
  /** [workDir]: the folder the thread worked in when the filter was made; in another one the path names another file. */
  data class Path(override val threadId: String, val path: String, val folder: Boolean, val workDir: String = "") : ChangesFilter
}

/**
 * [all], the other repositories of the thread's [folder], with the files alone whose path from the top of that
 * folder is one of [paths]. A repository with none of them is left out, and so is one that is not below the folder
 * or was not read. A moved pointer is no document.
 */
fun filterRepoChanges(all: List<j3.changes.RepoChanges>, folder: String, filter: ChangesFilter): List<j3.changes.RepoChanges> {
  val top = folder.trimEnd('/')
  return all.mapNotNull { repo ->
    val below = repo.repo.root.trimEnd('/').takeIf { it.startsWith("$top/") }?.removePrefix("$top/") ?: return@mapNotNull null
    val changes = repo.changes ?: return@mapNotNull null
    val files = changes.files.filter { listedBy(filter, "$below/${it.path}") }
    if (files.isEmpty()) null else repo.copy(changes = changes.copy(files = files), pointers = emptyList())
  }
}

/**
 * The repository among [roots] (real paths, below the thread's [folder]) that holds [path] from the folder's top: the
 * deepest one; null for the thread's own.
 */
fun repoOfPath(folder: String, path: String, roots: List<String>): String? {
  val top = folder.trimEnd('/')
  return roots.filter { root ->
    val below = root.trimEnd('/').takeIf { it.startsWith("$top/") }?.removePrefix("$top/") ?: return@filter false
    path == below || path.startsWith("$below/")
  }.maxByOrNull { it.length }
}

/** Whether the repository beside the thread's own that holds the path of [filter] was not read, or its read failed. */
fun pathNotRead(filter: ChangesFilter.Path, folder: String, all: List<j3.changes.RepoChanges>): Boolean {
  val root = repoOfPath(folder, filter.path, all.map { it.repo.root }) ?: return false
  val changes = all.firstOrNull { it.repo.root == root }?.changes
  return changes == null || changes.problem != null
}

/**
 * Whether the empty words of [filter] are said: another change is listed, or a path filter's scope was [read] and has
 * nothing under it. While the scope is read, nothing is said of it: a read that has not ended is not "no change".
 */
fun filterEmptySaid(filter: ChangesFilter?, anyChange: Boolean, read: Boolean): Boolean = anyChange || (filter is ChangesFilter.Path && read)

/** Whether Changes has its Commit: not while it lists the documents of a turn alone, since a commit would take files that are not listed. */
fun commitShown(filter: ChangesFilter?): Boolean = filter !is ChangesFilter.Turn

/** What Changes says in place of Commit while the filter is on. */
const val FILTER_NO_COMMIT = "Show all changes to commit: a commit takes files that are not listed here."

/** The name of the file or folder of [filter] on one line: its last name, [top] for the top. */
private fun nameOf(filter: ChangesFilter.Path, top: String): String = j3.git.lineOf(filter.path.trimEnd('/').substringAfterLast('/').ifEmpty { top }, 80)

/** What the chip of [filter] says in the header of Changes: `Documents of turn 4 · 12`, `feed.go`, or `docs/`; [top] is the name of the thread's folder. */
fun filterChip(filter: ChangesFilter, top: String = ""): String = when (filter) {
  is ChangesFilter.Turn -> "Documents of turn ${filter.turn} · ${filter.paths.size}"
  is ChangesFilter.Path -> nameOf(filter, top) + if (filter.folder) "/" else ""
}

/** What the chip says under the pointer: the whole path from the top, for a file or a folder; null for a turn and the top. */
fun filterTip(filter: ChangesFilter): String? = (filter as? ChangesFilter.Path)?.takeIf { it.path.isNotEmpty() }?.let { it.path.trimEnd('/') + if (it.folder) "/" else "" }

/** The line under Commit while [filter] is on: `Commits feed.go alone, on j3/paste-fix.` or `Commits 7 files in docs/, on j3/paste-fix.` */
fun pathCommitLine(filter: ChangesFilter.Path, files: Int, branch: String?, top: String = ""): String {
  val on = branch?.let { ", on ${j3.git.lineOf(it, 80)}" }.orEmpty()
  return if (!filter.folder) "Commits ${nameOf(filter, top)} alone$on."
  else "Commits $files ${if (files == 1) "file" else "files"} in ${nameOf(filter, top)}/$on."
}

/** What the cross of the chip is called. */
const val FILTER_OFF = "Show all changes"

/**
 * The filter after the cross of the chip, or after a scope is picked from the chat: none.
 * Then Review lists every file that the row of files changed counts.
 */
@Suppress("UNUSED_PARAMETER")
fun filterAfterScopePicked(filter: ChangesFilter?): ChangesFilter? = null

/** [filter] while the thread [threadId] is in front; none for another thread and for no thread: the filter is dropped with its thread. */
fun filterFor(filter: ChangesFilter?, threadId: String?, folder: String? = null): ChangesFilter? = filter?.takeIf {
  // A path filter is also of the folder it was made for: a thread that works in a worktree now drops it.
  it.threadId == threadId && (it !is ChangesFilter.Path || it.workDir.isEmpty() || folder == null || it.workDir.trimEnd('/') == folder.trimEnd('/'))
}

/** What Changes says when no change of [filter] is listed in the scope that is shown; [uncommitted] when that is Uncommitted. */
fun filterEmpty(filter: ChangesFilter, uncommitted: Boolean = true, top: String = ""): String = when (filter) {
  is ChangesFilter.Turn ->
    if (filter.paths.size == 1) "The document of turn ${filter.turn} is not among these changes."
    else "None of the ${filter.paths.size} documents of turn ${filter.turn} is among these changes."
  is ChangesFilter.Path -> {
    val name = nameOf(filter, top)
    when {
      filter.folder && uncommitted -> "Nothing in $name has an uncommitted change."
      filter.folder -> "Nothing in $name is among these changes."
      uncommitted -> "$name has no uncommitted change."
      else -> "$name is not among these changes."
    }
  }
}

/**
 * The line above the list with the [filter] on: the filter's words when it leaves out every change ([listedEmpty]
 * while there is [anyChange]); else the [note], so that an empty read says the empty words of its scope.
 */
fun filteredNote(filter: ChangesFilter?, listedEmpty: Boolean, anyChange: Boolean, note: String?, uncommitted: Boolean = true, top: String = ""): String? =
  if (filter != null && listedEmpty && anyChange) filterEmpty(filter, uncommitted, top) else note
