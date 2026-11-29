package j3.projects

import j3.repos.Repo
import j3.repos.RepoKind
import j3.threads.J3Thread
import j3.threads.Scratch
import j3.threads.ThreadState

/**
 * The folders that should be attached to the window as git roots. Every initialised repository of every project:
 * [repos] has what the scan of each project found, and the project folder itself is among them only when it is a
 * repository. A project that was not scanned yet is wanted as its own folder. Then the worktree of each thread
 * whose tab is open ([open] has the ids) and that is not settled, with the initialised submodules of that worktree
 * ([worktreeRepos], by the id of the thread). A worktree of a thread that is closed or settled stays on disk and
 * out of the window: finished work does not keep adding roots for the platform to watch.
 */
fun wantedRoots(
  projects: List<String>, threads: List<J3Thread>, repos: Map<String, List<Repo>>, open: Set<String>, worktreeRepos: Map<String, List<Repo>> = emptyMap(),
): List<String> {
  val known = repos.mapKeys { J3Projects.normalise(it.key) }
  // A scratch thread's folder is not a repository and must not be offered to the platform as one.
  val ofProjects = projects.filter { !Scratch.isScratch(it) }.map(J3Projects::normalise).distinct().flatMap { project ->
    known[project]?.filter { it.initialised }?.map { it.root } ?: listOf(project)
  }
  val ofThreads = threads.filter { it.id in open && it.state != ThreadState.SETTLED }.flatMap { thread ->
    val worktree = thread.worktreePath ?: return@flatMap emptyList()
    listOf(worktree) + worktreeRepos[thread.id].orEmpty().filter { it.initialised && it.kind == RepoKind.SUBMODULE }.map { it.root }
  }
  return (ofProjects + ofThreads).filter { !Scratch.isScratch(it) }.map(J3Projects::normalise).distinct()
}

/** Which folders to add to and remove from the window's version-control roots. */
data class RootPlan(val attach: List<String>, val detach: List<String>)

/**
 * Compares the folders j3 wants attached with the ones that are.
 *
 * A folder is attached only if it exists and is a git repository. It is detached when nobody wants it any more, or
 * when it has disappeared from disk: the platform keeps a vanished root and logs an error on every refresh, so j3
 * has to drop it. [attached] must hold only roots that j3 itself manages; anything else is not j3's to remove.
 */
fun rootPlan(wanted: List<String>, attached: List<String>, exists: (String) -> Boolean, isGitRepo: (String) -> Boolean): RootPlan {
  val wantedSet = wanted.map(J3Projects::normalise).distinct()
  val attachedSet = attached.map(J3Projects::normalise).distinct()
  val attach = wantedSet.filter { it !in attachedSet && exists(it) && isGitRepo(it) }
  val detach = attachedSet.filter { it !in wantedSet || !exists(it) }
  return RootPlan(attach, detach)
}
