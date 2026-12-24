package j3.ui

import j3.attention.needsYou
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import j3.ui.panel.ThreadPanelState
import j3.ui.panel.shortPath

/** The colour of a status word in the title bar. */
enum class Tone {
  /** The thread needs the user. */
  AMBER,

  /** The thread works. */
  GREEN,
  DIM,
}

/**
 * [state] when it is about the thread [selectedId]. What the windows know follows the selected thread by a moment:
 * in that moment the bar shows nothing of the thread before.
 */
fun panelFor(state: ThreadPanelState?, selectedId: String?): ThreadPanelState? = state?.takeIf { it.threadId == selectedId }

/** The most characters of a thread's title in the run widget. */
private const val BAR_TITLE = 40

/** A thread's title as the run widget shows it: one line, cut when it is long, so the bar keeps its other parts. */
fun barTitle(title: String): String {
  val words = j3.ui.windows.headerWords(title, BAR_TITLE)
  return if (words.endsWith("…") && words.getOrNull(words.lastIndex - 1)?.isHighSurrogate() == true) words.dropLast(2) + "…" else words
}

/** The run widget of a thread, as the title bar keeps it between two looks at the threads. */
data class RunBar(val threadId: String, val widget: RunWidget)

/** The branch widget of the title bar: the branch the thread in front works on, and whether in a worktree j3 made. */
data class BranchWidget(val text: String, val worktree: Boolean)

/** Null with no thread in front, for a thread with no project, and while the branch of the folder is not known. */
fun branchWidget(state: ThreadPanelState?): BranchWidget? {
  if (state == null || state.scratch) return null
  val branch = state.branch ?: state.headBranch ?: return null
  return BranchWidget(branch, state.worktree)
}

/** What the popup of the branch widget says above its entries: the folder, then the branch and what it started from. */
fun branchPopupLines(state: ThreadPanelState): List<String> {
  val branch = state.branch ?: state.headBranch
  val from = state.baseBranch ?: state.branchState?.base
  return listOfNotNull(shortPath(state.folder, max = 60), branch?.let { name -> if (from == null || from == name) name else "$name · from $from" })
}

/** A row of the popup of the branch widget: words that only say something ([info]), or an action. */
data class BranchPopupRow(val text: String, val info: Boolean)

const val COPY_PATH = "Copy Path"
const val SHOW_GIT_LOG = "Show Git Log"

/**
 * The rows of the popup of the branch widget: each of [branchPopupLines] as a row that cannot be picked, then the
 * actions. Rows and not separators: of several separators in a row the platform keeps only the last.
 */
fun branchPopupRows(state: ThreadPanelState): List<BranchPopupRow> =
  branchPopupLines(state).map { BranchPopupRow(it, info = true) } + BranchPopupRow(COPY_PATH, info = false) + BranchPopupRow(SHOW_GIT_LOG, info = false)

/** A running time as the title bar says it: `48s`, `6m`, `1h 5m`. */
fun runElapsed(seconds: Long): String {
  val s = seconds.coerceAtLeast(0)
  return when {
    s < 60 -> "${s}s"
    s < 3600 -> "${s / 60}m"
    else -> "${s / 3600}h ${s % 3600 / 60}m"
  }
}

/** The run widget of the title bar: a thread, a word for where it stands, and whether a turn of it can be stopped. */
data class RunWidget(val title: String, val status: String, val tone: Tone, val stoppable: Boolean)

/**
 * The widget for [thread]; null for none. The thread is the one in front, so a turn that ended is seen: it is
 * `done`, never unread. A turn runs also while it waits for the user, and can be stopped then.
 */
fun runWidget(thread: J3Thread?, nowMs: Long = System.currentTimeMillis()): RunWidget? {
  if (thread == null) return null
  val (status, tone) = when (threadStatus(thread, selected = true, nowMs = nowMs)) {
    ThreadStatus.APPROVAL -> "needs approval" to Tone.AMBER
    ThreadStatus.QUESTION -> "question" to Tone.AMBER
    ThreadStatus.CONTINUE -> ThreadStatus.CONTINUE.label.lowercase() to Tone.AMBER
    ThreadStatus.WORKING -> (thread.turnStartedAt?.let { "working · ${runElapsed((nowMs - it) / 1000)}" } ?: "working") to Tone.GREEN
    ThreadStatus.FAILED -> "failed" to Tone.DIM
    ThreadStatus.LIMITED -> "limited" to Tone.DIM
    ThreadStatus.SETTLED -> "settled" to Tone.DIM
    ThreadStatus.DONE_UNREAD, ThreadStatus.IDLE -> when {
      thread.outcome == TurnOutcome.STOPPED -> "stopped"
      thread.outcome == null && thread.sessionId == null -> "not started"
      else -> "done"
    } to Tone.DIM
  }
  return RunWidget(thread.title, status, tone, stoppable = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING)
}

/** A thread in the popup of the run widget. */
data class RunRow(val threadId: String, val title: String, val status: String, val tone: Tone)

/** The popup of the run widget: the threads that need the user, then the ones that work. Empty when nothing goes on. */
fun runMenu(threads: List<J3Thread>, nowMs: Long = System.currentTimeMillis()): List<RunRow> {
  // No thread counts as seen here: the list is about all of them, the one in front too.
  val waiting = needsYou(threads, null, nowMs)
  // A thread whose background subagent runs works too, with no turn open.
  val working = threads.filter { threadStatus(it, nowMs = nowMs) == ThreadStatus.WORKING }
  val workingIds = working.mapTo(HashSet()) { it.id }
  return (waiting + working).distinctBy { it.id }.mapNotNull { thread ->
    runWidget(thread, nowMs)?.let { RunRow(thread.id, thread.title, it.status, if (thread.id in workingIds) it.tone else Tone.AMBER) }
  }
}

/** Only draw a complete status or shortcut. A dot still shows the state when the pill has room for the title alone. */
internal data class BarText(val title: String, val note: String)

internal fun fitBarText(title: String, note: String, space: Int, noteWidth: Int, gap: Int, measure: (String) -> Int): BarText {
  val required = if (title.isEmpty()) 0 else minOf(measure(title), measure("…"))
  val noteRoom = noteWidth + if (title.isEmpty()) 0 else gap
  val keep = note.isNotEmpty() && space >= required + noteRoom
  val available = if (keep) space - noteRoom else space
  val shown = when {
    available < required -> ""
    measure(title) <= available -> title
    else -> {
      // The input is bounded by barTitle. Remove whole code points, including emoji.
      var end = title.length
      while (end > 0 && measure(title.substring(0, end) + "…") > available) end = title.offsetByCodePoints(end, -1)
      title.substring(0, end).trimEnd() + "…"
    }
  }
  return BarText(shown, if (keep) note else "")
}
