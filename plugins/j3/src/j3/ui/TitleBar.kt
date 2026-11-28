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
  val working = threads.filter { it.state == ThreadState.WORKING }
  return (waiting + working).distinctBy { it.id }.mapNotNull { thread ->
    runWidget(thread, nowMs)?.let { RunRow(thread.id, thread.title, it.status, if (thread.state == ThreadState.WORKING) it.tone else Tone.AMBER) }
  }
}
