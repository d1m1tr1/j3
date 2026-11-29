package j3.repos

import j3.threads.J3Thread
import j3.threads.ThreadState

/** Where the user is: what the windows of j3 follow. [repos] are the repositories of the place. */
sealed interface Place {
  val repos: List<Repo>

  /** The thread in front. [project] is null for a thread with no project. [folder] is the folder the thread works in. */
  data class Thread(val threadId: String, val project: String?, val folder: String, override val repos: List<Repo>) : Place

  /** The project of the filter, with no thread in front. */
  data class Project(val project: String, override val repos: List<Repo>) : Place

  /** Neither: every project. */
  data class All(override val repos: List<Repo>) : Place
}

/** What the project chooser holds for the threads that have no project. */
const val NO_PROJECT_FILTER = "j3:scratch"

/** A thread as the rule of the place needs it: its [id], and its [project] as the chooser names it ([projectKeyOf]). */
data class ThreadRef(val id: String, val project: String)

/** The project of a thread as the chooser names it: its folder, or [NO_PROJECT_FILTER] for a thread with no project ([scratch]). */
fun projectKeyOf(projectPath: String, scratch: Boolean): String = if (scratch) NO_PROJECT_FILTER else projectPath.trimEnd('/').ifEmpty { "/" }

/**
 * Whether the thread in front is the place while the chooser is on [filter]: with no project chosen, and when the
 * thread belongs to the chosen project. The chooser is an act: it wins over a thread of another project.
 */
fun frontIsPlace(front: ThreadRef?, filter: String?): Boolean = front != null && (filter == null || front.project == filter)

/**
 * The thread to bring to the front after the chooser was set to [filter]; null to leave the front tab where it is.
 * [openThreads] are the threads with an open tab, the most recently used first, and [front] the thread in front.
 * The chosen project's most recently used open thread comes forward, unless a thread of it is in front already.
 * `All projects` ([filter] is null) moves nothing.
 */
fun afterFilterChange(filter: String?, openThreads: List<ThreadRef>, front: String?): String? {
  if (filter == null) return null
  if (front != null && openThreads.any { it.id == front && it.project == filter }) return null
  return openThreads.firstOrNull { it.project == filter }?.id
}

/**
 * What the chooser holds after the tab of [front] came to the front: the project of that thread, so that the
 * chooser says where the user is. On `All projects` ([filter] is null) it stays there.
 */
fun filterAfterFront(front: ThreadRef?, filter: String?): String? = if (filter == null || front == null) filter else front.project

/**
 * Whether the chooser follows the thread [front] that is in front now, when [last] was in front at the look before.
 * Not for a thread that was in front already when the user last set the chooser ([frontAtChoice]) and has come to
 * the front since the look before: that choice was made with this thread in sight, and stays.
 */
fun chooserFollows(front: ThreadRef?, last: ThreadRef?, frontAtChoice: String?): Boolean =
  front != last && !(front != null && front.id == frontAtChoice && last?.id != front.id)

/**
 * The thread that an action of the window acts on: [selected], when it was worked out for the tab thread [tab] and
 * the chooser [filter] as they are now ([selectedFor]). In the moment after a change of either, none: an action
 * then acts on nothing, never on the thread before.
 */
fun actionThread(selected: String?, selectedFor: Pair<String?, String?>?, tab: String?, filter: String?): String? =
  selected?.takeIf { selectedFor == (tab to filter) }

/**
 * The place: the thread in front [front] when it is the place under the filter [filter] ([frontIsPlace]), else the
 * project of the filter, else all projects. A thread of another project than the chosen one is not the place:
 * the chooser wins. [repos] are the repositories of each project, and [worktreeRepos] those of the worktree of
 * each open thread, by its id.
 *
 * A thread in a worktree has that worktree and its submodules as its repositories. A thread in the project folder
 * has those of the project. A thread whose worktree is not a root of the window has those of its project too: a
 * settled thread, and a thread whose folder is not among the [attached] roots, when they are given. A thread with
 * no project ([scratch]) has none.
 */
fun placeOf(
  front: J3Thread?, filter: String?, repos: Map<String, List<Repo>>, worktreeRepos: Map<String, List<Repo>>, attached: Set<String>? = null, scratch: Boolean = false,
): Place {
  val mine = front != null && frontIsPlace(ThreadRef(front.id, projectKeyOf(front.projectPath, scratch)), filter)
  if (front == null || !mine) return if (filter != null) Place.Project(filter, repos[filter].orEmpty()) else Place.All(repos.values.flatten())
  if (scratch) return Place.Thread(front.id, null, front.workDir, emptyList())
  val worktree = front.worktreePath
  val ofProject = repos[front.projectPath].orEmpty()
  if (worktree == null) return Place.Thread(front.id, front.projectPath, front.projectPath, ofProject)
  val away = front.state == ThreadState.SETTLED || (attached != null && worktree !in attached)
  val own = worktreeRepos[front.id]?.takeIf { it.firstOrNull()?.root == worktree } ?: listOf(Repo(worktree, front.projectPath, folderName(front.projectPath), RepoKind.SELF))
  return Place.Thread(front.id, front.projectPath, worktree, if (away) ofProject else own)
}

/** How many repositories [repos] are, a submodule that is not initialised too: one count for Files, Git log and Details. */
fun repoCount(repos: List<Repo>): Int = repos.size

private fun counted(repos: List<Repo>): String = when (val count = repoCount(repos)) {
  0 -> "no repository"
  1 -> "1 repository"
  else -> "$count repositories"
}

/**
 * What the header of a window says about [place]: `j3 · j3/paste-fix`, `sintick · 3 repositories`, `All projects`.
 * [branch] is the branch of the one repository of the place, when it is known. A thread that does not work in a
 * repository of its place says how many its project has: a thread in the folder of a project of several, and a
 * thread whose own repository is gone.
 */
fun placeTitle(place: Place, branch: String?): String = when (place) {
  is Place.All -> "All projects"
  is Place.Project -> {
    val name = folderName(place.project)
    if (place.repos.count { it.initialised } == 1) listOfNotNull(name, branch).joinToString(" · ") else "$name · ${counted(place.repos)}"
  }
  is Place.Thread -> {
    val name = place.project?.let { folderName(it) }
    when {
      name == null -> "No project"
      place.repos.any { it.root == place.folder } && place.repos.count { it.initialised && it.kind != RepoKind.SUBMODULE } == 1 -> listOfNotNull(name, branch).joinToString(" · ")
      else -> "$name · ${counted(place.repos)}"
    }
  }
}
