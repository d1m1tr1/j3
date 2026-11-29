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

/**
 * The place for the thread in front [front], else the project of the filter [filter], else all projects. [repos]
 * are the repositories of each project, and [worktreeRepos] those of the worktree of each open thread, by its id.
 *
 * A thread in a worktree has that worktree and its submodules as its repositories. A thread in the project folder
 * has those of the project. A thread whose worktree is not a root of the window has those of its project too: a
 * settled thread, and a thread whose folder is not among the [attached] roots, when they are given. A thread with
 * no project ([scratch]) has none.
 */
fun placeOf(
  front: J3Thread?, filter: String?, repos: Map<String, List<Repo>>, worktreeRepos: Map<String, List<Repo>>, attached: Set<String>? = null, scratch: Boolean = false,
): Place {
  if (front == null) return if (filter != null) Place.Project(filter, repos[filter].orEmpty()) else Place.All(repos.values.flatten())
  if (scratch) return Place.Thread(front.id, null, front.workDir, emptyList())
  val worktree = front.worktreePath
  val ofProject = repos[front.projectPath].orEmpty()
  if (worktree == null) return Place.Thread(front.id, front.projectPath, front.projectPath, ofProject)
  val away = front.state == ThreadState.SETTLED || (attached != null && worktree !in attached)
  val own = worktreeRepos[front.id]?.takeIf { it.firstOrNull()?.root == worktree } ?: listOf(Repo(worktree, front.projectPath, folderName(front.projectPath), RepoKind.SELF))
  return Place.Thread(front.id, front.projectPath, worktree, if (away) ofProject else own)
}

private fun counted(repos: List<Repo>): String = when (val count = repos.count { it.initialised }) {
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
