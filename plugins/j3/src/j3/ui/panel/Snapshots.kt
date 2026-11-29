package j3.ui.panel

import j3.threads.J3Thread
import j3.threads.ThreadState

/**
 * One snapshot of a thread's folder as read from the repository. [changed] is how many files differ from the
 * snapshot before it: what led to this one. Null for the oldest, and when git could not say.
 */
data class SnapshotFacts(val index: Int, val label: String, val takenAt: Long, val changed: Int?)

/** A snapshot as the Details tab lists it. */
data class SnapshotRow(
  val index: Int, val title: String, val detail: String,
  /** The label the snapshot was taken with (`before turn 3`), and how long ago that was (`6m`). */
  val label: String = "", val age: String = "",
)

/**
 * The Snapshots section of the Details tab. [rows] are newest first, the newest [SNAPSHOT_ROWS] only: [older] more
 * are kept and not listed. [note] stands in place of the list when there is none. [whyNotCompare] and
 * [whyNotRestore] say why the action is not on offer; null when it is.
 */
data class SnapshotsSection(
  val rows: List<SnapshotRow>, val older: Int = 0, val note: String? = null,
  val whyNotCompare: String? = null, val whyNotRestore: String? = null,
)

/** How many snapshots the section lists. */
const val SNAPSHOT_ROWS = 8

/**
 * The section for [thread] with its [snapshots], oldest first as they are read. Null while they are not read yet.
 * [scratch] says the thread has no project, and [repository] that its folder is the top of a git checkout.
 */
fun snapshotsSection(thread: J3Thread, snapshots: List<SnapshotFacts>?, nowMillis: Long, scratch: Boolean, repository: Boolean): SnapshotsSection? {
  if (scratch) return SnapshotsSection(emptyList(), note = "Not for a thread without a project: it has no snapshots.")
  if (snapshots == null) return null
  if (!repository) return SnapshotsSection(emptyList(), note = "This thread's folder is not a git repository, so it has no snapshots.")
  if (snapshots.isEmpty()) return SnapshotsSection(emptyList(), note = "A snapshot of the folder is taken before the first message and when a turn ends.")
  val running = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
  val rows = snapshots.asReversed().take(SNAPSHOT_ROWS).map { SnapshotRow(it.index, snapshotTitle(it.label), snapshotDetail(it, nowMillis), it.label, snapshotAge(it, nowMillis)) }
  return SnapshotsSection(
    rows, older = snapshots.size - rows.size,
    whyNotCompare = if (running) "Not while a turn runs." else null,
    whyNotRestore = when {
      running -> "Not while a turn runs."
      // In the project folder the user's own work lies beside the agent's: a restore would take both back.
      thread.worktreePath == null -> "Restoring is only for threads that work in their own worktree."
      else -> null
    },
  )
}

/** The snapshot the actions are for: the one the user picked while it is listed, the newest otherwise. */
fun selectedSnapshot(section: SnapshotsSection, picked: Int?): Int? = section.rows.firstOrNull { it.index == picked }?.index ?: section.rows.firstOrNull()?.index

/** A snapshot's label as a title: `After turn 6`, and the one before the first turn as `Before the first message`. */
fun snapshotTitle(label: String): String =
  if (label == "before turn 1") "Before the first message" else label.replaceFirstChar { it.uppercase() }

private fun snapshotAge(snapshot: SnapshotFacts, nowMillis: Long): String {
  val seconds = ((nowMillis - snapshot.takenAt) / 1000).coerceAtLeast(0)
  return when {
    seconds < 60 -> "now"
    seconds < 3600 -> "${seconds / 60}m"
    seconds < 86_400 -> "${seconds / 3600}h"
    else -> "${seconds / 86_400}d"
  }
}

private fun snapshotDetail(snapshot: SnapshotFacts, nowMillis: Long): String {
  val age = snapshotAge(snapshot, nowMillis)
  val files = snapshot.changed?.takeIf { it > 0 }?.let { " · $it ${if (it == 1) "file" else "files"}" } ?: ""
  return age + files
}

/**
 * What is asked before the files go back to the snapshot titled [title], when [changed] files differ from it.
 * Null when there is nothing to ask: no file differs.
 */
fun restoreQuestion(title: String, changed: Int): String? {
  if (changed <= 0) return null
  val files = if (changed == 1) "1 file returns" else "$changed files return"
  return "$files to how ${if (changed == 1) "it was" else "they were"} at “$title”. The folder as it is now is kept as a snapshot first, so this can be taken back. " +
         "Only files in the thread's folder change: nothing the agent ran, committed or pushed is undone, and the conversation stays as it is."
}

/**
 * The two texts a comparison shows for one file: as the snapshot has it and as the folder had it. A side is empty
 * where there is no file. Null when a side cannot be shown as text: nothing is shown as if it were empty.
 */
fun comparedSides(before: j3.checkpoints.SnapshotText, now: j3.checkpoints.SnapshotText): Pair<String, String>? {
  fun side(text: j3.checkpoints.SnapshotText): String? = when (text) {
    is j3.checkpoints.SnapshotText.Text -> text.text
    j3.checkpoints.SnapshotText.Missing -> ""
    j3.checkpoints.SnapshotText.Unreadable -> null
  }
  return (side(before) ?: return null) to (side(now) ?: return null)
}
