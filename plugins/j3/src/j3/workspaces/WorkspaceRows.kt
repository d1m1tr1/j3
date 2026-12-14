package j3.workspaces

import j3.threads.J3Thread

/**
 * A row of the Workspaces window (board `Workspaces`, 1): its [mark] letter, its [name], whether its window is
 * [open], its [projects] in words, how many of its threads are [working] (said green), the [rest] of its line, and
 * the words of its [button].
 */
data class WorkspaceRow(
  val id: String, val name: String, val mark: Char, val open: Boolean, val projects: String, val working: Int, val rest: String, val button: String,
)

/**
 * The rows of [workspaces] in their order, with the threads of [threads] each shows; [open] are the ids with a window.
 * [registered] is `projects.json`, for the projects Default has ([projectsOf]). [removed] are the folders taken out of j3:
 * their threads and the folders are left out.
 */
fun workspaceRows(
  workspaces: List<Workspace>, threads: List<J3Thread>, open: Set<String>, now: Long, noProject: (String) -> Boolean, registered: List<String> = emptyList(), removed: Set<String> = emptySet(),
): List<WorkspaceRow> =
  workspaces.map { workspace ->
    val shown = threadsIn(threads, workspace, workspaces, noProject, removed)
    val isOpen = workspace.id in open
    // As its window has them: Default's also the projects of j3 that are in no workspace.
    val has = projectsOf(workspace, workspaces, registered, noProject, removed)
    val projects = if (has.isEmpty()) "no projects · threads without a project"
                   else has.joinToString(" · ") { samePlace(it).substringAfterLast('/').ifEmpty { it } }
    val working = shown.count { it.state == j3.threads.ThreadState.WORKING }
    val waiting = shown.count { it.state == j3.threads.ThreadState.WAITING }
    val rest = listOfNotNull(
      if (waiting > 0) "$waiting waiting for you" else null,
      if (shown.size == 1) "1 thread" else "${shown.size} threads",
      if (isOpen) null else lastUsedWords(workspace.lastUsed, now),
    ).joinToString(" · ")
    WorkspaceRow(workspace.id, workspace.name, workspace.name.trim().firstOrNull()?.uppercaseChar() ?: '?', isOpen, projects, working, rest, if (isOpen) "Show" else "Open")
  }

/** When a workspace was last used, in words; null when it never was. */
fun lastUsedWords(lastUsed: Long?, now: Long): String? {
  val days = ((now - (lastUsed ?: return null)).coerceAtLeast(0) / DAY_MS).toInt()
  return when (days) {
    0 -> "last used today"
    1 -> "last used yesterday"
    else -> "last used ${days}d ago"
  }
}

private const val DAY_MS = 86_400_000L

/** The foot of the Workspaces window: said only while a thread works. */
fun workingNote(threads: List<J3Thread>): String? =
  if (threads.any { it.state == j3.threads.ThreadState.WORKING }) "agents keep working while this window is the only one open" else null
