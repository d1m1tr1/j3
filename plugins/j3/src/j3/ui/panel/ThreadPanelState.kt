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
  /** A thread in j3's own folder: that folder is no folder of the user's, and its path is never shown. */
  val ownFolder: Boolean = false,
  /** What the agent last reported about cost and limits, ready to show. The context is in [context]. */
  val usage: List<String> = emptyList(),
  /** The agent's own command that prints the account's usage and limits, if it has one. */
  val usageCommand: String? = null,
  /** How full the session's context is, drawn as a bar. Null before the agent has reported it. */
  val context: ContextMeter? = null,
  /** The changes since the thread started and the uncommitted ones, as read; each null while it is not read. */
  val sinceStart: ThreadChanges? = null,
  /** The baseCommit that [sinceStart] was read against, so Details never pairs an older comparison with a newer baseCommit. */
  val sinceStartBase: String? = null,
  val uncommitted: ThreadChanges? = null,
  /** What the transcript says about the snapshot from before the last turn. */
  val turnSnapshot: j3.changes.TurnSnapshot = j3.changes.TurnSnapshot.None,
  /** The changes of the last turn, read from that very snapshot; null while they are not read. */
  val thisTurn: ThreadChanges? = null,
  /** The branch that the scope Branch compares the thread with; null when there is none, and while it is not read. */
  val branchBase: String? = null,
  /** What the thread's branch has that [branchBase] lacks, as read; null while it is not read. */
  val branchScope: ThreadChanges? = null,
  /** The commit the folder is at, as its first 7 characters; null while it is not read, and when there is none. */
  val head: String? = null,
  /** The paths of the thread's folder that are marked as viewed and are still what they were when marked. */
  val viewed: Set<String> = emptySet(),
  /** The agent with the model and effort picked for the thread. */
  val agent: String = "",
  /** The active agent's id so Details re-reads Agent setup when the thread switches agents. */
  val agentId: String = "",
  /** When the thread was made and how many turns it has had. */
  val started: String = "",
  /** How the folder's branch stands against the thread's base; null when that is not known. */
  val branchState: j3.git.BranchState? = null,
  /** Goes up each time the folder is read again: what is shown from the files may be out of date although nothing here changed. */
  val folderReads: Long = 0,
  /** The thread's snapshots; null while they are not read. */
  val snapshots: SnapshotsSection? = null,
  /** The branch the folder is on, for a thread that works in the checkout itself; null while not read, and when it is on none. */
  val headBranch: String? = null,
  /** The thread works in a worktree j3 made. */
  val worktree: Boolean = false,
  /** The branch the thread's worktree started from, when the user picked one. */
  val baseBranch: String? = null,
  /** The name of the thread's project: its folder's name, or `Scratch`. */
  val project: String = "",
  /** The folder of the thread's project. */
  val projectPath: String = "",
  /** How many messages started a turn. */
  val turns: Int = 0,
  /**
   * For a thread whose folder holds several repositories: what is uncommitted in each, in the order of [repos].
   * Null for a thread whose folder is its one repository, and while nothing was read.
   */
  val repoChanges: List<j3.changes.RepoChanges>? = null,
  /** The repositories of the place of that thread, when it has more than the one the thread works in. */
  val repos: List<j3.repos.Repo> = emptyList(),
  /**
   * For a thread whose folder is itself a repository: what is uncommitted in each other repository of its place,
   * its submodules first of all. Each is a head of its own under the files of the thread.
   */
  val others: List<j3.changes.RepoChanges> = emptyList(),
  /** The submodules of the thread's own repository whose recorded commit is another now, and is not committed. */
  val ownPointers: List<j3.changes.PointerMove> = emptyList(),
  /** The thread is in plan mode. */
  val planning: Boolean = false,
  /** A turn of the thread runs. */
  val running: Boolean = false,
)

/** The characters of a commit id that the windows show. */
const val SHORT_ID = 7

/** The scripts of `j3.json` as Details names them: `dev-app, test`. Null when there is none. */
fun quickActionsFact(scripts: List<ProjectScript>): String? = scripts.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name }

/** When a thread started, as the panel says it: `today 13:40 · 6 turns`. Turns are left out when there were none. */
fun startedText(createdAtMillis: Long, nowMillis: Long, turns: Int, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
  val made = java.time.Instant.ofEpochMilli(createdAtMillis).atZone(zone)
  val today = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
  val day = when (made.toLocalDate()) {
    today -> "today"
    today.minusDays(1) -> "yesterday"
    else -> made.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH))
  }
  val time = made.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
  return "$day $time" + if (turns > 0) " · $turns ${if (turns == 1) "turn" else "turns"}" else ""
}

/**
 * A folder as the panel shows it: the home folder as `~`, and a path longer than [max] cut at the front, where it
 * says least.
 */
fun shortPath(path: String, home: String = j3.userHome(), max: Int = 44, windows: Boolean = j3.agents.ON_WINDOWS): String {
  val short = when {
    path == home -> "~"
    path.startsWith("$home/") -> "~" + path.removePrefix(home)
    else -> path
  }
  val shown = j3.shownFullPath(short, windows)
  return if (shown.length <= max) shown else "…" + shown.takeLast(max - 1)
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
  uncommitted: ThreadChanges? = null, turns: Int = 0, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), folderReads: Long = 0,
  branchState: j3.git.BranchState? = null,
  /** The thread's snapshots as read, oldest first, and whether its folder is the top of a git checkout. */
  snapshots: List<SnapshotFacts>? = null, repository: Boolean = true,
  turnSnapshot: j3.changes.TurnSnapshot = j3.changes.TurnSnapshot.None, thisTurn: ThreadChanges? = null,
  headBranch: String? = null,
  branchBase: String? = null, branchScope: ThreadChanges? = null, head: String? = null, viewed: Set<String> = emptySet(),
  sinceStartBase: String? = null,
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
      changes.files.isEmpty() && changes.unnamed == 0 -> "No changes yet"
      else -> "+${changes.added} −${changes.removed} · ${changes.files.size} ${if (changes.files.size == 1) "file" else "files"}" +
              (if (changes.notListed + changes.unnamed > 0) " · ${changes.notListed + changes.unnamed} more not shown" else "")
    },
    changesProblem = changes?.problem != null,
    baseCommit = thread.baseCommit,
    scratch = scratch,
    ownFolder = scratch && Scratch.isOwnFolder(thread.projectPath),
    usage = usageLines(thread.usage, nowSeconds, context = false),
    context = contextMeter(thread.usage),
    usageCommand = AgentDefinitions.byId(thread.agentId)?.usageCommand,
    sinceStart = if (scratch) null else changes,
    sinceStartBase = if (scratch || changes == null) null else sinceStartBase,
    uncommitted = if (scratch) null else uncommitted,
    turnSnapshot = if (scratch) j3.changes.TurnSnapshot.None else turnSnapshot,
    thisTurn = if (scratch) null else thisTurn,
    branchBase = if (scratch) null else branchBase,
    branchScope = if (scratch || branchBase == null) null else branchScope,
    head = if (scratch) null else head?.take(SHORT_ID),
    viewed = if (scratch) emptySet() else viewed,
    agent = listOfNotNull(AgentDefinitions.byId(thread.agentId)?.name ?: thread.agentId, thread.modelId, thread.effortId).joinToString(" · "),
    agentId = thread.agentId,
    started = startedText(thread.createdAt, nowSeconds * 1000, turns, zone),
    folderReads = folderReads,
    branchState = if (scratch) null else branchState,
    snapshots = snapshotsSection(thread, snapshots, nowSeconds * 1000, scratch, repository),
    headBranch = if (scratch) null else headBranch,
    worktree = thread.worktreePath != null,
    baseBranch = thread.baseBranch,
    projectPath = thread.projectPath,
    project = if (scratch) "Scratch" else thread.projectPath.trimEnd('/').substringAfterLast('/').ifEmpty { thread.projectPath },
    turns = turns,
    planning = thread.permissionMode == j3.permissions.PermissionMode.PLAN,
    running = thread.state == j3.threads.ThreadState.WORKING || thread.state == j3.threads.ThreadState.WAITING,
  )
}
