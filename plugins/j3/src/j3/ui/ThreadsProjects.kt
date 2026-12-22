package j3.ui

import j3.threads.J3Thread
import j3.threads.Scratch
import j3.threads.ThreadState

// The projects of the thread list: the switcher, the filters, the title and the archived list. They ask the file
// system whether a folder is a scratch folder, so they are kept apart from the builder of the list, which reads no file.

internal fun projectKey(thread: J3Thread): String = if (Scratch.isScratch(thread.projectPath)) SCRATCH_PROJECT else thread.projectPath.trimEnd('/').ifEmpty { "/" }

/** The switcher's list: everything, then each project by name, then Scratch. Projects sharing a folder name show their parent folder too. */
fun projectChoices(threads: List<J3Thread>, registered: List<String> = emptyList()): List<ProjectChoice> {
  val byKey = threads.groupBy(::projectKey)
  // Projects the user added count too, before they have a thread: otherwise a project just added could not be found again.
  // A registered folder that is no project (j3's own workspace folder) is never a row.
  val paths = (byKey.keys.filter { it != SCRATCH_PROJECT } + registered.filterNot { Scratch.isScratch(it) }.map { it.trimEnd('/').ifEmpty { "/" } }).distinct()
  fun folder(path: String) = path.substringAfterLast('/').ifEmpty { path }
  val repeated = paths.groupBy(::folder).filter { it.value.size > 1 }.keys
  val projects = paths.map { path ->
    val name = folder(path)
    val shown = if (name in repeated) "$name (${path.substringBeforeLast('/').substringAfterLast('/')})" else name
    ProjectChoice(path, shown, byKey[path]?.size ?: 0)
  }.sortedBy { it.name.lowercase() }
  return listOf(ProjectChoice(null, "All projects", threads.size)) + projects +
         listOfNotNull(byKey[SCRATCH_PROJECT]?.let { ProjectChoice(SCRATCH_PROJECT, SCRATCH, it.size) })
}

/** The threads of the picked project; all of them for null. */
fun inProject(threads: List<J3Thread>, project: String?): List<J3Thread> =
  if (project == null) threads else threads.filter { projectKey(it) == project.trimEnd('/').ifEmpty { "/" } }

/**
 * What the list shows with [project] picked: its threads, and the idle pinned threads of every project. A pinned
 * thread stays at the top whatever is picked.
 */
fun shownInProject(threads: List<J3Thread>, project: String?): List<J3Thread> {
  if (project == null) return threads
  val key = project.trimEnd('/').ifEmpty { "/" }
  return threads.filter { projectKey(it) == key || (it.pinned && it.state == ThreadState.IDLE) }
}

/**
 * What the list shows with the filter popup's choices: the threads of [project] ([shownInProject]; null for all
 * projects), of them those with one of the [labels] that are on (none on: any label, and no label), and with
 * `Unread only` those that are unread ([isUnread]; [inFront] is the thread whose tab is in front). The three
 * narrow together. A pinned thread of another project stays only while it passes the labels and the unread choice.
 */
fun filterThreads(threads: List<J3Thread>, project: String?, labels: Set<String> = emptySet(), unreadOnly: Boolean = false, inFront: String? = null): List<J3Thread> =
  filterByMarks(shownInProject(threads, project), MarksFilter(labels = labels, unreadOnly = unreadOnly)) { ThreadMarks(it.id, it.projectPath, it.label, isUnread(it, inFront = it.id == inFront)) }

/**
 * The thread list of [all] (the listed threads; [everyone] has the archived ones too) with the switcher's [project]
 * and the filter popup's [marks]: the sections hold what passes, and their heads count it. The bottom bar
 * ([ThreadsPanelState.summary], the counts and the first thread that needs the user) counts every thread whatever
 * is filtered. [scratchIds] are the threads with no project, found by the caller off the UI thread.
 */
fun threadListState(
  all: List<J3Thread>, everyone: List<J3Thread>, project: String?, marks: MarksFilter, selected: String?, scratchIds: Set<String>,
  nowMs: Long = System.currentTimeMillis(), waiting: Map<String, Waiting> = emptyMap(), byProject: Boolean = false, kept: Map<String, String> = emptyMap(),
  doing: Map<String, ThreadNow> = emptyMap(), archived: Int = 0, before: (J3Thread) -> List<AgentBefore> = { emptyList() },
): ThreadsPanelState {
  val shown = threadsPanelState(
    filterThreads(all, project, marks.labels, marks.unreadOnly, selected), nowMs = nowMs, selectedId = selected, waiting = waiting, byProject = byProject, kept = kept,
    doing = doing, archived = archived, known = everyone, scratchIds = scratchIds, before = before,
  ).copy(filtered = marks.narrows)
  if (project == null && !marks.narrows) return shown
  // What needs the user is about every thread, whichever project is being looked at.
  val everything = threadsPanelState(all, nowMs = nowMs, selectedId = selected, waiting = waiting, known = everyone, scratchIds = scratchIds)
  return shown.copy(summary = everything.summary, needsYouId = everything.needsYouId, needsYouCount = everything.needsYouCount, workingCount = everything.workingCount)
}

fun toolbarTitle(thread: J3Thread?): ToolbarTitle {
  if (thread == null) return ToolbarTitle(null, "j3", null)
  val project = if (Scratch.isScratch(thread.projectPath)) SCRATCH
                else thread.projectPath.trimEnd('/').substringAfterLast('/').ifEmpty { thread.projectPath }
  return ToolbarTitle(project, thread.title, thread.branch)
}

/**
 * The archived list of [threads]: those of [thisProject] (a project's path, or [SCRATCH_PROJECT]), or of every
 * project with [all] or with no project in front. Asks the file system about the threads' folders.
 */
fun archivedList(threads: List<J3Thread>, thisProject: String?, all: Boolean, now: Long): ArchivedList {
  val facts = threads.filter { it.archivedAt != null }.map { j3.threads.ArchiveFacts(it.id, it.title, projectKey(it), it.archivedAt) }
  val scratch = facts.filter { it.projectPath == SCRATCH_PROJECT }.mapTo(HashSet()) { it.id }
  val wide = all || thisProject == null
  val rows = j3.threads.archivedRows(facts, if (wide) null else thisProject!!.trimEnd('/').ifEmpty { "/" }, now, { then, at -> archivedAgo(then, at) })
    // The folder of a thread with no project names nothing the user knows.
    .map { row -> if (row.id in scratch) row.copy(project = NO_PROJECT) else row }
  return ArchivedList(
    title = if (rows.isEmpty()) "Archived" else "Archived · ${rows.size}",
    rows = rows,
    scopes = thisProject != null && facts.isNotEmpty(),
    all = wide,
    empty = when {
      facts.isEmpty() -> j3.threads.ARCHIVED_EMPTY
      rows.isEmpty() -> ARCHIVED_NONE_HERE
      else -> null
    },
  )
}
