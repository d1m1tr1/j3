package j3.ui.chat

import j3.sessions.TailRead
import j3.threads.BackgroundState

/** The title of the dialog of the background work. */
const val DETAILS_TITLE = "Background work"

/** One command in the dialog: its [state] words, and whether it runs, which gives it a `Stop` and a fresh output. */
data class BackgroundBlock(val taskId: String, val command: String, val state: String, val running: Boolean)

/**
 * The blocks of the dialog. [shown] holds the ids of the tasks that the dialog showed until now, in order. The
 * first of the pair is the new list: [shown], and at its end each task that runs now ([backgroundRunning]) and is
 * not in it, in the order they started. The second has a block for each id of that list that [rows] has. A task
 * that ended keeps its block, with its end in the state words. A task that ended before the dialog showed it gets
 * no block. A running task that no live session follows reads as ended with its session.
 */
fun detailsBlocks(shown: List<String>, rows: List<BackgroundRow>, followed: Set<String>, now: Long): Pair<List<String>, List<BackgroundBlock>> {
  val running = backgroundRunning(rows, followed).map { it.taskId }
  val all = shown + running.filter { it !in shown }.distinct()
  val blocks = all.mapNotNull { id ->
    // The last row of an id: the task that the live session can follow.
    val row = rows.lastOrNull { it.taskId == id } ?: return@mapNotNull null
    val runs = id in running && row.state == BackgroundState.RUNNING
    val read = if (row.state == BackgroundState.RUNNING && !runs) row.copy(state = BackgroundState.GONE) else row
    BackgroundBlock(id, row.command, detailsState(read, now), runs)
  }
  return all to blocks
}

/**
 * The state of [row] for the dialog, at the time [now]: `Running · 12m 04s`, `Finished (exit 0) · 16m 40s`,
 * `Failed (exit 1) · 41s`, `Stopped · 2h 05m`, `Ended with its session`. An exit code that is not known is left
 * out. An end with no time has no time.
 */
fun detailsState(row: BackgroundRow, now: Long): String {
  if (row.state == BackgroundState.RUNNING) return "Running · ${turnTime((now - row.startedAt) / 1000)}"
  val exit = row.exit?.let { " (exit $it)" }.orEmpty()
  val words = when (row.state) {
    BackgroundState.FINISHED -> "Finished$exit"
    BackgroundState.FAILED -> "Failed$exit"
    BackgroundState.STOPPED -> "Stopped"
    else -> "Ended with its session"
  }
  return row.endedAt?.let { "$words · ${turnTime((it - row.startedAt) / 1000)}" } ?: words
}

/** What the dialog says in the place of the output. Null when [read] has text: the text is shown. */
fun tailWords(read: TailRead): String? = when (read) {
  is TailRead.Text -> null
  TailRead.Empty -> "No output yet."
  TailRead.Unreadable -> "The output cannot be read."
}
