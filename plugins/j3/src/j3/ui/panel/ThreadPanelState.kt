package j3.ui.panel

import j3.actions.ProjectActions
import j3.actions.ProjectScript
import j3.threads.J3Thread
import j3.worktrees.WorktreeStatus

/** What the thread panel shows for the selected thread. */
data class ThreadPanelState(
  val threadId: String,
  val title: String,
  val folderLabel: String,
  val folder: String,
  val branch: String?,
  val scripts: List<ProjectScript>,
  /** What is wrong with the repository's `j3.json`, when something is. */
  val problem: String?,
  /** A line about the thread's worktree; null when there is nothing to say. */
  val worktreeNote: String?,
)

fun threadPanelState(thread: J3Thread?, actions: ProjectActions?, status: WorktreeStatus?): ThreadPanelState? {
  if (thread == null) return null
  val note = when {
    thread.worktreePath == null -> if (thread.wantsWorktree) "A worktree will be created with the first message." else null
    status == null -> null
    !status.exists -> "The worktree folder is gone."
    status.safeToRemove -> "Nothing unsaved."
    else -> listOfNotNull(
      status.uncommittedFiles.takeIf { it > 0 }?.let { "$it uncommitted ${if (it == 1) "file" else "files"}" },
      status.unsavedCommits.takeIf { it > 0 }?.let { "$it ${if (it == 1) "commit" else "commits"} not saved elsewhere" },
    ).joinToString(" · ")
  }
  return ThreadPanelState(
    threadId = thread.id,
    title = thread.title,
    folderLabel = if (thread.worktreePath != null) "Worktree" else "Project folder",
    folder = thread.workDir,
    branch = thread.branch,
    scripts = actions?.scripts.orEmpty(),
    problem = actions?.problem,
    worktreeNote = note,
  )
}
