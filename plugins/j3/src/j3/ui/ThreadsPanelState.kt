package j3.ui

import j3.agents.AgentDefinitions
import j3.attention.needsYou
import j3.palette.PaletteItem
import j3.threads.J3Thread
import j3.threads.Scratch
import j3.threads.SubagentState
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import j3.usage.duration
import j3.usage.isLimited
import kotlinx.coroutines.launch

private const val SCRATCH = "Scratch"

/** The heading of the section of pinned threads. */
const val PINNED = "Pinned"

/** What a thread is to the person looking at the list. */
enum class ThreadStatus(val label: String) {
  WORKING("Working"),
  /** The agent wants to do something and waits for a yes or no. */
  APPROVAL("Approval"),
  /** j3 itself is asking something. */
  QUESTION("Question"),
  /** The last turn finished and has not been looked at. */
  DONE_UNREAD("Done"),
  FAILED("Failed"),
  /** The last turn was ended by an account limit that has not reset yet. */
  LIMITED("Limited"),
  IDLE(""),
  SETTLED("Settled"),
}

/**
 * [selected] is true for the thread whose tab is in front: what happens there is seen as it happens, so it is never
 * unread. A failure is shown whether or not it was seen, because it says what state the thread is in.
 */
fun threadStatus(thread: J3Thread, selected: Boolean = false, nowMs: Long = System.currentTimeMillis()): ThreadStatus = when (thread.state) {
  ThreadState.WORKING -> ThreadStatus.WORKING
  ThreadState.WAITING -> if (thread.question) ThreadStatus.QUESTION else ThreadStatus.APPROVAL
  ThreadState.SETTLED -> ThreadStatus.SETTLED
  ThreadState.IDLE -> when {
    thread.outcome == TurnOutcome.FAILED -> ThreadStatus.FAILED
    // Like a failure, shown whether or not it was seen; unlike one, over by itself when the limit resets.
    isLimited(thread, nowMs / 1000) -> ThreadStatus.LIMITED
    thread.outcome == TurnOutcome.DONE && !selected && (thread.finishedAt ?: 0) > thread.readAt -> ThreadStatus.DONE_UNREAD
    else -> ThreadStatus.IDLE
  }
}

data class ThreadRow(
  val threadId: String, val title: String, val subtitle: String,
  val status: ThreadStatus = ThreadStatus.IDLE,
  /** For a running turn how long it has run, otherwise how long ago the last one ended. */
  val time: String = "",
  /** The thread whose tab is in front. */
  val selected: Boolean = false,
  /** The project's name, for searching. */
  val project: String = "",
  /** Something short about the status, at the row's right: `resets in 1h 12m`. */
  val note: String = "",
  /** Lines added and removed by the thread, for a row that is not working. Null when not counted, or nothing changed. */
  val lines: Pair<Int, Int>? = null,
  /** A pinned thread shown outside the Pinned section: the row carries a small pin. */
  val pinMark: Boolean = false,
  /** The thread's subagents that run, wait for the user or failed, under the row. */
  val children: List<SubagentRow> = emptyList(),
) {
  val statusLabel: String get() = status.label
  val live: Boolean get() = status == ThreadStatus.WORKING || status == ThreadStatus.APPROVAL || status == ThreadStatus.QUESTION
}

/**
 * A subagent under its thread's row: the [task] it was given in one line, a [word] for its state in the colour of
 * [status], and its clock. [key] is the key of its line in the conversation.
 */
data class SubagentRow(val key: String, val task: String, val status: ThreadStatus, val word: String, val time: String)

/** `3 subagents` while the thread has them, `3 subagents ran` afterwards. Null when it had none. */
fun subagentsText(thread: J3Thread): String? {
  val now = if (kept(thread)) thread.subagents.size else 0
  val count = if (now > 0) now else thread.subagentsRan
  if (count <= 0) return null
  return "$count ${if (count == 1) "subagent" else "subagents"}" + if (now > 0) "" else " ran"
}

private const val TASK_SHOWN = 120

/**
 * Whether the thread's list of subagents says how things are: its turn runs, or one of them failed. A turn that j3
 * did not see end (the app was closed in it) leaves subagents that look as if they still ran.
 */
private fun kept(thread: J3Thread): Boolean =
  thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING || thread.subagents.any { it.state == SubagentState.FAILED }

private fun subagentRows(thread: J3Thread, nowMs: Long): List<SubagentRow> {
  if (thread.state == ThreadState.SETTLED) return emptyList()
  val live = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
  return thread.subagents.mapNotNull { sub ->
    val (status, word) = when (sub.state) {
      SubagentState.RUNNING -> if (live) ThreadStatus.WORKING to "running" else return@mapNotNull null
      SubagentState.WAITING -> if (live) ThreadStatus.APPROVAL to "needs you" else return@mapNotNull null
      SubagentState.FAILED -> ThreadStatus.FAILED to "failed"
      SubagentState.DONE -> return@mapNotNull null
    }
    // Its clock runs while it does; one that failed says how long it took. A time that is not known is left out.
    val until = if (sub.state == SubagentState.FAILED) sub.endedAt else nowMs
    val time = if (sub.startedAt != null && until != null) elapsed((until - sub.startedAt) / 1000) else ""
    SubagentRow(sub.key, j3.ui.chat.plain(sub.task, TASK_SHOWN, oneLine = true), status, word, time)
  }
}

/** The subagent rows drawn under [row]: none while the user has closed them with the row's `▾`. */
fun childrenShown(row: ThreadRow, closed: Set<String>): List<SubagentRow> = if (row.threadId in closed) emptyList() else row.children

/**
 * A section of the list. [id] is what the list tells its sections apart by: a project can have the name of one of
 * the list's own sections, and is still a section of its own.
 */
data class ThreadGroup(val title: String, val rows: List<ThreadRow>, val id: String = title)

data class ThreadsPanelState(
  val groups: List<ThreadGroup>,
  /** `2 working · 1 needs you`, or empty when nothing is going on. */
  val summary: String = "",
  /** The first thread waiting for the user, for the summary to lead to. */
  val needsYouId: String? = null,
  /** How many threads need the user and how many work, for the bottom bar. */
  val needsYouCount: Int = 0,
  val workingCount: Int = 0,
) {
  /**
   * The rows whose title or project contains [query], whatever the case; groups left without rows are dropped.
   * With a query of two characters or more, the threads of [messageHits] that were not found that way follow in a
   * section of their own, each once, with the snippet of its first hit as the subtitle. [messageHits] must have been
   * found for this query.
   */
  fun search(query: String, messageHits: List<PaletteItem.MessageItem> = emptyList()): ThreadsPanelState {
    val wanted = query.trim()
    if (wanted.isEmpty()) return this
    val kept = groups.mapNotNull { group ->
      group.rows.filter { it.title.contains(wanted, ignoreCase = true) || it.project.contains(wanted, ignoreCase = true) }
        .takeIf { it.isNotEmpty() }?.let { group.copy(rows = it) }
    }
    if (wanted.length < 2 || messageHits.isEmpty()) return copy(groups = kept)
    val found = kept.flatMap { group -> group.rows.map { it.threadId } }.toHashSet()
    val rows = groups.flatMap { it.rows }.associateBy { it.threadId }
    val byMessage = ArrayList<ThreadRow>()
    for (hit in messageHits) {
      // A thread the list does not show (another project is picked, or it is gone) is not found here either.
      val row = rows[hit.threadId] ?: continue
      if (found.add(hit.threadId)) byMessage += row.copy(subtitle = hit.snippet, lines = null)
    }
    return copy(groups = if (byMessage.isEmpty()) kept else kept + ThreadGroup("In messages", byMessage, MESSAGES_ID))
  }

  /** Every thread the list has a row for. */
  val threadIds: Set<String> get() = groups.flatMapTo(HashSet()) { group -> group.rows.map { it.threadId } }

  /** Whether anything shown counts time by the second. */
  val ticking: Boolean get() = groups.any { group ->
    group.rows.any { row -> row.live && row.time.isNotEmpty() || row.children.any { it.status != ThreadStatus.FAILED && it.time.isNotEmpty() } }
  }
}

/** The id of the section of threads that the search found by a message only. */
const val MESSAGES_ID = "j3:messages"

/** What the message index found for [query]. Kept with its query: the field may say something else by now. */
data class MessageHits(val query: String = "", val items: List<PaletteItem.MessageItem> = emptyList()) {
  /** The hits, if they were found for what the field says now. */
  fun forQuery(typed: String): List<PaletteItem.MessageItem> = if (query.isNotEmpty() && query == typed.trim()) items else emptyList()
}

/** What stands for "threads without a project" where a project's folder is expected. */
const val SCRATCH_PROJECT = "j3:scratch"

/** One entry of the project switcher. [path] is null for "All projects" and [SCRATCH_PROJECT] for threads without one. */
data class ProjectChoice(val path: String?, val name: String, val threads: Int)

private fun projectKey(thread: J3Thread): String = if (Scratch.isScratch(thread.projectPath)) SCRATCH_PROJECT else thread.projectPath.trimEnd('/').ifEmpty { "/" }

/** The switcher's list: everything, then each project by name, then Scratch. Projects sharing a folder name show their parent folder too. */
fun projectChoices(threads: List<J3Thread>, registered: List<String> = emptyList()): List<ProjectChoice> {
  val byKey = threads.groupBy(::projectKey)
  // Projects the user added count too, before they have a thread: otherwise a project just added could not be found again.
  val paths = (byKey.keys.filter { it != SCRATCH_PROJECT } + registered.map { it.trimEnd('/').ifEmpty { "/" } }).distinct()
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

/** The title text beside the project switcher: the thread in front and its branch. */
fun titleText(title: ToolbarTitle): String =
  if (title.project == null) "" else title.title + (title.branch?.let { "   ⎇ $it" } ?: "")

/** What the window's title bar says: `postplan / Add expiring draft share links` and the branch, if the thread has one. */
data class ToolbarTitle(val project: String?, val title: String, val branch: String?)

fun toolbarTitle(thread: J3Thread?): ToolbarTitle {
  if (thread == null) return ToolbarTitle(null, "j3", null)
  val project = if (Scratch.isScratch(thread.projectPath)) SCRATCH
                else thread.projectPath.trimEnd('/').substringAfterLast('/').ifEmpty { thread.projectPath }
  return ToolbarTitle(project, thread.title, thread.branch)
}

/** The bar shown for a few seconds after a thread is settled. [text] is one line; [full] is the same with nothing cut short, for a tooltip. */
data class SettleBar(val threadId: String, val text: String, val canUndo: Boolean, val full: String = text)

/**
 * Undo is offered only while it really undoes: once the thread's worktree folder has been removed, bringing the
 * thread back would not bring that back, so the bar says what happened instead.
 */
fun settleBar(threadId: String, title: String, worktreeRemoved: Boolean, kept: String? = null): SettleBar {
  val shown = if (title.length > 40) title.take(40).trimEnd() + "…" else title
  val worktree = when {
    worktreeRemoved -> " · worktree removed"
    // Why the worktree stays: the rule of the clean-up keeps it, so removing it was not offered.
    kept != null -> " · worktree kept: ${kept.trimEnd('.')}"
    else -> ""
  }
  return SettleBar(threadId, "Settled \u201c$shown\u201d$worktree", canUndo = !worktreeRemoved, full = "Settled \u201c$title\u201d$worktree")
}

/**
 * The bar after news of a settling that came some time after it, [update]. The news is shown while the bar is still
 * of that thread, or gone. A bar of a thread that was settled meanwhile stays: its Undo is the newer offer.
 */
fun barAfter(current: SettleBar?, update: SettleBar): SettleBar? = if (current == null || current.threadId == update.threadId) update else current

/**
 * The bar shown after a thread was settled. It is taken away again after [shownMs], unless a newer one has
 * replaced it by then.
 */
class SettleBars(private val scope: kotlinx.coroutines.CoroutineScope, private val shownMs: Long) {
  private val _bar = kotlinx.coroutines.flow.MutableStateFlow<SettleBar?>(null)

  val bar: kotlinx.coroutines.flow.StateFlow<SettleBar?> = _bar

  private val lock = Any()

  /** The number of the showing in force. Under [lock]. */
  private var shown = 0L

  /** The settling in force of each thread that has one, by its number. Under [lock]. */
  private val settlements = HashMap<String, Long>()
  private var settled = 0L

  /** Shows the bar of a thread that was settled now. Gives the number of this settling, for [showLater]. */
  fun show(bar: SettleBar): Long {
    var settlement = 0L
    // One step with the showing: no news of an earlier settling of the thread comes between them.
    synchronized(lock) {
      put {
        settlement = ++settled
        settlements[bar.threadId] = settlement
        bar
      }
    }
    return settlement
  }

  /**
   * News of the settling [settlement] of a thread that comes some time after it: see [barAfter]. News of a settling
   * that is over is not shown: the thread was brought back since, or settled once more.
   */
  fun showLater(bar: SettleBar, settlement: Long) {
    put { current -> if (settlements[bar.threadId] != settlement) null else barAfter(current, bar).takeIf { it === bar } }
  }

  /**
   * Shows the bar that [next] gives for the bar in force, and nothing new when it gives none. The look at the bar
   * in force, the new bar and the number of its showing are one step: no other bar comes between them.
   */
  private fun put(next: (SettleBar?) -> SettleBar?) {
    // Each showing has its own number, and a timer only takes away the bar it was started for: two bars can be
    // equal, and an earlier timer that has already woken up must not remove a later one.
    val mine = synchronized(lock) {
      _bar.value = next(_bar.value) ?: return
      ++shown
    }
    scope.launch {
      kotlinx.coroutines.delay(shownMs)
      synchronized(lock) { if (shown == mine) _bar.value = null }
    }
  }

  /** The thread was brought back: a bar of it has nothing left to offer, and news of its settling is no longer shown. */
  fun takeAway(threadId: String) {
    synchronized(lock) {
      settlements.remove(threadId)
      if (_bar.value?.threadId == threadId) _bar.value = null
    }
  }
}

/**
 * The automatic clean-up that followed the settling [settlement] of a thread has ended. When it removed the
 * thread's worktree and the thread is [stillSettled], the bar says so. That is late news: it does not take the
 * place of the bar of a thread that was settled meanwhile.
 */
fun cleanedAfterSettle(bars: SettleBars, settlement: Long, threadId: String, title: String, removed: Boolean, stillSettled: Boolean) {
  if (removed && stillSettled) bars.showLater(settleBar(threadId, title, worktreeRemoved = true), settlement)
}

/**
 * Whether the worktree asked about when [asked] was settled may still be removed, given the thread as it is [now].
 * The question stays open for as long as the user likes; in that time the thread may have been brought back.
 */
fun mayRemoveWorktree(asked: J3Thread, now: J3Thread?): Boolean =
  now != null && now.state == ThreadState.SETTLED && now.turnStartedAt == null && now.finishedAt == asked.finishedAt &&
  now.worktreePath == asked.worktreePath

/** What the question before a deletion says about the thread's worktree. [clean]: the settings remove such worktrees. */
fun deletedWorktreeNote(worktree: String, branch: String?, clean: Boolean): String =
  if (clean) "Its worktree $worktree is removed when nothing in it would be lost. The branch $branch stays."
  else "Its worktree $worktree and branch $branch stay as they are."

/** `+48` and `−6`: the signs say which is which, also without the colours. */
fun linesText(lines: Pair<Int, Int>): Pair<String, String> = "+${lines.first}" to "\u2212${lines.second}"

/** How long something has been going on: `24s`, `1m 12s`, `1h 5m`. */
fun elapsed(seconds: Long): String {
  val s = seconds.coerceAtLeast(0)
  return when {
    s < 60 -> "${s}s"
    s < 3600 -> "${s / 60}m ${s % 60}s"
    else -> "${s / 3600}h ${s % 3600 / 60}m"
  }
}

/** How long ago something happened, roughly: `now`, `7m`, `4h`, `1d`. */
private fun age(seconds: Long): String = when {
  seconds < 60 -> "now"
  seconds < 3600 -> "${seconds / 60}m"
  seconds < 86_400 -> "${seconds / 3600}h"
  else -> "${seconds / 86_400}d"
}

/**
 * How the thread list is laid out: the idle threads the user pinned, then what is running, whatever project either
 * belongs to, then each project's other idle threads under the project's folder name, then everything the user has
 * settled. A pinned thread that works is with what is running, and a settled one with the settled. Empty groups are
 * left out.
 */
fun threadsPanelState(threads: List<J3Thread>, nowMs: Long = System.currentTimeMillis(), selectedId: String? = null): ThreadsPanelState {
  // Asked once per thread and not once per use: the answer comes from the file system.
  val scratchIds = threads.filter { Scratch.isScratch(it.projectPath) }.map { it.id }.toSet()
  fun project(thread: J3Thread) =
    if (thread.id in scratchIds) SCRATCH else thread.projectPath.trimEnd('/').substringAfterLast('/').ifEmpty { thread.projectPath }
  fun agent(thread: J3Thread) = AgentDefinitions.byId(thread.agentId)?.name ?: thread.agentId
  fun row(thread: J3Thread, withProject: Boolean, inPinned: Boolean = false): ThreadRow {
    val status = threadStatus(thread, selected = thread.id == selectedId, nowMs = nowMs)
    val live = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
    val about = when {
      withProject -> "${project(thread)} · ${agent(thread)}"
      status == ThreadStatus.FAILED && thread.problem != null -> thread.problem
      thread.branch != null -> "${thread.branch} · ${agent(thread)}"
      else -> agent(thread)
    }
    return ThreadRow(
      threadId = thread.id,
      title = thread.title,
      // The count comes first: the end of a long subtitle is cut off.
      subtitle = listOfNotNull(subagentsText(thread), about).joinToString(" · "),
      children = subagentRows(thread, nowMs),
      status = status,
      selected = thread.id == selectedId,
      project = project(thread),
      pinMark = thread.pinned && !inPinned,
      lines = if (live) null else thread.linesAdded?.let { added -> thread.linesRemoved?.let { removed -> (added to removed).takeIf { added > 0 || removed > 0 } } },
      note = if (status == ThreadStatus.LIMITED) thread.limitedUntil?.let { "resets in ${duration(it - nowMs / 1000)}" } ?: "" else "",
      time = when {
        live -> thread.turnStartedAt?.let { elapsed((nowMs - it) / 1000) } ?: ""
        else -> thread.finishedAt?.let { age(((nowMs - it) / 1000).coerceAtLeast(0)) } ?: ""
      },
    )
  }

  val groups = ArrayList<ThreadGroup>()
  val pinned = threads.filter { it.pinned && it.state == ThreadState.IDLE }
  if (pinned.isNotEmpty()) groups += ThreadGroup(PINNED, pinned.map { row(it, withProject = true, inPinned = true) })
  val working = threads.filter { it.state == ThreadState.WORKING || it.state == ThreadState.WAITING }
  if (working.isNotEmpty()) groups += ThreadGroup("Working", working.map { row(it, withProject = true) })
  val idle = threads.filter { it.state == ThreadState.IDLE && !it.pinned }
  val (scratch, inProjects) = idle.partition { it.id in scratchIds }
  // A project's section goes by an id of its own kind: its name may be that of one of the list's own sections.
  for ((name, ofProject) in inProjects.groupBy(::project).toSortedMap()) groups += ThreadGroup(name, ofProject.map { row(it, withProject = false) }, id = "project:$name")
  // Threads with no project have nothing to be grouped by, so they share one group after the projects.
  if (scratch.isNotEmpty()) groups += ThreadGroup(SCRATCH, scratch.map { row(it, withProject = false) })
  val settled = threads.filter { it.state == ThreadState.SETTLED }
  if (settled.isNotEmpty()) groups += ThreadGroup("Settled", settled.map { row(it, withProject = true) })
  val needsYou = needsYou(threads, selectedId, nowMs)
  val workingCount = threads.count { it.state == ThreadState.WORKING }
  val summary = listOfNotNull(
    workingCount.takeIf { it > 0 }?.let { "$it working" },
    needsYou.size.takeIf { it > 0 }?.let { if (it == 1) "1 needs you" else "$it need you" },
  ).joinToString(" · ")
  return ThreadsPanelState(groups, summary, needsYou.firstOrNull()?.id, needsYou.size, workingCount)
}
