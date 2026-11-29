package j3.ui.windows

import j3.repos.Place
import j3.repos.Repo

/**
 * The roots that the Git log shows for [place], among the [attached] roots of the window. A place shows its own
 * initialised repositories. With [allProjects] those of every project are shown too ([all], by project). The
 * worktrees of threads ([worktrees], each root with its project) are shown only with [threadBranches]: those of
 * the project of the place, and all of them where every project is shown. [picked] is what the chooser has
 * ticked: it narrows the roots, and does not count when it holds none of them.
 *
 * The answer is empty only when nothing is attached: a place with nothing attached falls back to its project, and
 * then to every project.
 */
fun logRoots(
  place: Place, allProjects: Boolean, picked: Set<String>?, threadBranches: Boolean, attached: Set<String>,
  all: Map<String, List<Repo>> = emptyMap(), worktrees: Map<String, String> = emptyMap(),
): Set<String> {
  fun roots(repos: List<Repo>) = repos.filter { it.initialised && it.root in attached }.mapTo(LinkedHashSet()) { it.root }
  val everything = roots(all.values.flatten())
  val project = when (place) {
    is Place.Thread -> place.project
    is Place.Project -> place.project
    is Place.All -> null
  }
  val whole = allProjects || place is Place.All
  var shown: Set<String> = roots(place.repos) + if (whole) everything else emptySet()
  if (shown.isEmpty()) shown = project?.let { roots(all[it].orEmpty()) }.orEmpty()
  if (shown.isEmpty()) shown = everything
  if (threadBranches) shown = shown + worktrees.filter { (root, of) -> root in attached && (whole || of == project) }.keys
  if (shown.isEmpty()) shown = attached
  val narrowed = picked?.let { shown.intersect(it) }.orEmpty()
  return narrowed.ifEmpty { shown }
}

/** A row of the chooser of repositories in the header of the Git log. */
sealed interface ChooserRow {
  /** The head of the repositories of one project: its [name], with the colour dot of [project]. */
  data class Head(val name: String, val project: String) : ChooserRow

  /**
   * One repository. A submodule stands one [indent] under its repository, and is called by its path in it. A
   * repository that cannot be ticked is not [enabled], and [note] says why.
   */
  data class Item(val root: String, val label: String, val indent: Int, val ticked: Boolean, val enabled: Boolean, val note: String?) : ChooserRow
}

/**
 * The rows of the chooser: the repositories of each project of [all] under the head of the project, in their
 * order. [shown] are the roots the log shows now, and [attached] the roots of the window. A repository that is not
 * initialised, or is not attached, has no box.
 */
fun chooserRows(all: Map<String, List<Repo>>, shown: Set<String>, attached: Set<String>): List<ChooserRow> = all.filterValues { it.isNotEmpty() }.flatMap { (project, repos) ->
  listOf<ChooserRow>(ChooserRow.Head(j3.repos.folderName(project), project)) + repos.map { repo ->
    val parent = repo.parent?.let { root -> repos.firstOrNull { it.root == root } }
    val note = if (!repo.initialised) "not initialised" else if (repo.root !in attached) "not attached" else null
    ChooserRow.Item(
      repo.root, if (parent == null) repo.name else repo.root.removePrefix(parent.root).trim('/'), indent = generateSequence(parent) { up -> up.parent?.let { root -> repos.firstOrNull { it.root == root } } }.count(),
      ticked = note == null && repo.root in shown, enabled = note == null, note = note,
    )
  }
}

/** What the chooser has ticked after the box of [root] was set to [on], from the roots that were [shown]. The last tick stays. */
fun pickedAfter(shown: Set<String>, root: String, on: Boolean): Set<String> = if (on) shown + root else (shown - root).ifEmpty { shown }

/**
 * The branches that the log is filtered by for [place]: the [branch] of the thread in front and its [base], when
 * the thread works in a repository of its place and both are known. None for any other place.
 */
fun logBranches(place: Place, branch: String?, base: String?): List<String> =
  if (place is Place.Thread && branch != null && base != null && branch != base && place.repos.any { it.root == place.folder }) listOf(branch, base) else emptyList()

/** What a place is, whatever its repositories are just now: a pick of the chooser holds for a place by this key, also after a rescan. */
fun placeKey(place: Place): String = when (place) {
  is Place.Thread -> "thread:${place.threadId}"
  is Place.Project -> "project:${place.project}"
  is Place.All -> "all"
}

/** What to do about the branch filter of the log: [set] is the filter to set, empty to take it off, null to leave it. [installed] are the branches that are j3's own after that. */
data class BranchFilter(val set: List<String>?, val installed: List<String>)

/**
 * The branch filter after a look. [now] are the branches of the filter that the log has, [installed] those that j3
 * last put there, and [wanted] those of the place. j3 sets and removes only its own filter: a filter that is there
 * and is not the one j3 installed is the user's, and stays, also when it names the same branches.
 */
fun branchFilterAfter(now: List<String>, installed: List<String>, wanted: List<String>): BranchFilter = when {
  now.isEmpty() -> if (wanted.isEmpty()) BranchFilter(null, emptyList()) else BranchFilter(wanted, wanted)
  installed.isNotEmpty() && now == installed -> if (wanted == installed) BranchFilter(null, installed) else BranchFilter(wanted, wanted)
  else -> BranchFilter(null, emptyList())
}

/** The roots of the root filter for the [wanted] roots among the roots the log has ([known]); null for no filter: every root of the log is wanted. */
fun rootFilterFor(wanted: Set<String>, known: Set<String>): Set<String>? = wanted.intersect(known).takeIf { it != known }

/** Whether the log names the repository on each row: only while it shows more than one. With one, the name says nothing. */
fun rootNamesShown(roots: Set<String>): Boolean = roots.size > 1

/**
 * Whether j3 sets the names of the repositories on the log now: when other [roots] are shown than at the last time
 * ([lastRoots]), or the log is a new one. Between those the user's own choice in the log's settings stays.
 */
fun rootNamesDue(lastRoots: Set<String>?, roots: Set<String>, sameLog: Boolean): Boolean = !sameLog || lastRoots != roots
