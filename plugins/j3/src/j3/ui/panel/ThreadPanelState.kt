package j3.ui.panel

import j3.actions.ProjectActions
import j3.actions.ProjectScript
import j3.changes.FileChange
import j3.changes.ThreadChanges
import j3.threads.J3Thread
import j3.threads.Scratch
import j3.agents.AgentDefinitions
import j3.usage.usageLines
import j3.ui.chat.ContextMeter
import j3.ui.chat.contextMeter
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
  /** What the thread changed since it started, committed or not. */
  val changes: List<FileChange> = emptyList(),
  /** A line above the list: totals, "No changes yet", or why the changes cannot be listed. Empty while not read yet. */
  val changesSummary: String = "",
  val changesProblem: Boolean = false,
  val baseCommit: String? = null,
  /** A thread with no project: nothing about git or project scripts applies to it. */
  val scratch: Boolean = false,
  /** What the agent last reported about limits, ready to show. Context and cost are in [context]. */
  val usage: List<String> = emptyList(),
  /** The agent's own command that prints the account's usage and limits, if it has one. */
  val usageCommand: String? = null,
  /** How full the session's context is, drawn as a bar. Null before the agent has reported it. */
  val context: ContextMeter? = null,
)

/**
 * A folder as the panel shows it: the home folder as `~`, and a path longer than [max] cut at the front, where it
 * says least.
 */
fun shortPath(path: String, home: String = System.getProperty("user.home"), max: Int = 44): String {
  val short = when {
    path == home -> "~"
    path.startsWith("$home/") -> "~" + path.removePrefix(home)
    else -> path
  }
  return if (short.length <= max) short else "…" + short.takeLast(max - 1)
}

/**
 * The changes summary split for the section's heading: the totals (`+61 −4`), and the note that the list was cut
 * off, which must stay in sight or a partial list reads as the whole of it.
 */
fun changesHeading(summary: String): Pair<String, String?> {
  val parts = summary.split(" · ")
  val totals = parts.first().takeIf { it.startsWith("+") } ?: ""
  return totals to parts.firstOrNull { it.endsWith("more not shown") }
}

/** A changed file as its name and the folder it is in, so two files of the same name can be told apart. */
fun changeName(path: String): Pair<String, String> = path.substringAfterLast('/') to path.substringBeforeLast('/', "")

fun threadPanelState(
  thread: J3Thread?, actions: ProjectActions?, status: WorktreeStatus?, changes: ThreadChanges? = null,
  nowSeconds: Long = System.currentTimeMillis() / 1000,
): ThreadPanelState? {
  if (thread == null) return null
  val scratch = Scratch.isScratch(thread.projectPath)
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
    folderLabel = when {
      scratch -> "Scratch folder"
      thread.worktreePath != null -> "Worktree"
      else -> "Project folder"
    },
    folder = thread.workDir,
    branch = thread.branch,
    scripts = actions?.scripts.orEmpty(),
    problem = actions?.problem,
    worktreeNote = note,
    changes = if (scratch) emptyList() else changes?.files.orEmpty(),
    changesSummary = when {
      changes == null || scratch -> ""
      changes.problem != null -> changes.problem
      changes.files.isEmpty() -> "No changes yet"
      else -> "+${changes.added} −${changes.removed} · ${changes.files.size} ${if (changes.files.size == 1) "file" else "files"}" +
              (if (changes.notListed > 0) " · ${changes.notListed} more not shown" else "")
    },
    changesProblem = changes?.problem != null,
    baseCommit = thread.baseCommit,
    scratch = scratch,
    // The meter says the cost too; without a context reading there is no meter, and the cost keeps its line.
    usage = usageLines(thread.usage, nowSeconds, session = contextMeter(thread.usage) == null),
    context = contextMeter(thread.usage),
    usageCommand = AgentDefinitions.byId(thread.agentId)?.usageCommand,
  )
}
