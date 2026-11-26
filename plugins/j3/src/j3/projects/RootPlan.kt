package j3.projects

import j3.threads.J3Thread
import j3.threads.Scratch
import j3.threads.ThreadState

/**
 * The folders that should be attached to the window: every project, and the worktree of every thread that is still in
 * use. A settled thread's worktree is left on disk but taken out of the window, so finished work does not keep adding
 * roots for the platform to watch.
 */
fun wantedRoots(projects: List<String>, threads: List<J3Thread>): List<String> {
  val worktrees = threads.filter { it.state != ThreadState.SETTLED }.mapNotNull { it.worktreePath }
  // A scratch thread's folder is not a repository and must not be offered to the platform as one.
  return (projects + worktrees).filter { !Scratch.isScratch(it) }.map(J3Projects::normalise).distinct()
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
