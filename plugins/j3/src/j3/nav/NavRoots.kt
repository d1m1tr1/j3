package j3.nav

import j3.code.CodeRoot
import j3.projects.J3Projects
import j3.repos.Repo
import j3.repos.RepoKind
import j3.threads.J3Thread
import j3.threads.Scratch
import j3.threads.ThreadState

/**
 * The folders navigation may read, as the code index knows them: every initialised repository of every project,
 * and the worktree of each thread whose tab is open and that is not settled, with the initialised submodules of
 * that worktree. They are the folders the window has attached as git roots ([j3.projects.wantedRoots]), and only
 * those of them that [attached] holds: nothing outside the attached roots is ever listed or read.
 *
 * A worktree names the repository it is a checkout of ([CodeRoot.mainCheckout]) when that repository is among the
 * roots: it shares the parsed files that are the same in both, and never resolves into it. A submodule of a
 * worktree names the same submodule of the project, by its path from the top.
 */
fun codeRoots(
  projects: List<String>, threads: List<J3Thread>, repos: Map<String, List<Repo>>, open: Set<String>, worktreeRepos: Map<String, List<Repo>>, attached: Set<String>,
): List<CodeRoot> {
  val known = repos.mapKeys { J3Projects.normalise(it.key) }
  val out = LinkedHashMap<String, CodeRoot>()
  fun add(root: CodeRoot) {
    if (root.root in attached && !Scratch.isScratch(root.root)) out.putIfAbsent(root.root, root)
  }
  for (project in projects.filter { !Scratch.isScratch(it) }.map(J3Projects::normalise).distinct()) {
    val found = known[project]?.filter { it.initialised }?.map { J3Projects.normalise(it.root) } ?: listOf(project)
    for (root in found) add(CodeRoot(root, project, null, null))
  }
  for (thread in threads) {
    if (thread.id !in open || thread.state == ThreadState.SETTLED) continue
    val worktree = thread.worktreePath?.let(J3Projects::normalise) ?: continue
    val project = J3Projects.normalise(thread.projectPath)
    add(CodeRoot(worktree, project, thread.id, project.takeIf { it in out && out[it]?.threadId == null }))
    for (sub in worktreeRepos[thread.id].orEmpty()) {
      if (!sub.initialised || sub.kind != RepoKind.SUBMODULE) continue
      val root = J3Projects.normalise(sub.root)
      // The same submodule in the project's own checkout, by its path from the top of the worktree.
      val main = root.removePrefix("$worktree/").takeIf { it != root }?.let { "$project/$it" }?.takeIf { it in out && out[it]?.threadId == null }
      add(CodeRoot(root, project, thread.id, main))
    }
  }
  return out.values.toList()
}

/** The line of the file an editor is to show, from a line counted from 1 ([line]) in a file of [lines] lines: counted from 0, and inside the file. Null for no line. */
fun caretLineFor(line: Int?, lines: Int): Int? = if (line == null || lines <= 0) null else (line - 1).coerceIn(0, lines - 1)
