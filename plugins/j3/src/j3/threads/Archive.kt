package j3.threads

import j3.git.lineOf

/*
 * Archive, the pure parts: when a thread may be archived, what a press writes, the link under Settled and the
 * rows of the archived list. Archiving deletes nothing and is by hand only; restoring gives a thread back as
 * Settled. The rules take a thread's facts as plain values, so they hold whatever the stored thread looks like.
 */

/** Whether a thread in [state], archived at [archivedAt] or not (null), can be archived: settled and not archived. */
fun canArchive(state: ThreadState, archivedAt: Long?): Boolean = state == ThreadState.SETTLED && archivedAt == null

/** Whether [thread] can be archived: settled and not archived. */
fun canArchive(thread: J3Thread): Boolean = canArchive(thread.state, thread.archivedAt)

/**
 * Archives the thread [threadId] ([archive]) or restores it, decided on the thread as it is at the write, as
 * settling is. Returns the thread when it is now as asked; null when it is gone or was left as it was.
 */
fun archiveInStore(store: ThreadStore, threadId: String, archive: Boolean, now: Long): J3Thread? = store.setArchived(threadId, archive, now)

/** What a press of `Archive` or `Restore` writes to the thread. */
sealed interface ArchiveStep {
  /** The thread's new `archivedAt` and state. */
  data class Write(val archivedAt: Long?, val state: ThreadState) : ArchiveStep

  /** The thread is left as it is: it is no longer what the press was made on. */
  data object Leave : ArchiveStep
}

/**
 * The step for a thread as it is at the write ([state], [archivedAt]), as settling is decided: [archive] marks a
 * settled thread with [now]; a thread that began a turn between the look and the write, or is archived already, is
 * left. Restoring ([archive] false) takes the mark off an archived thread and gives it back as Settled; a thread
 * that is not archived is left.
 */
fun archiveStep(state: ThreadState, archivedAt: Long?, archive: Boolean, now: Long): ArchiveStep = when {
  archive -> if (canArchive(state, archivedAt)) ArchiveStep.Write(now, ThreadState.SETTLED) else ArchiveStep.Leave
  archivedAt != null -> ArchiveStep.Write(null, ThreadState.SETTLED)
  else -> ArchiveStep.Leave
}

/** Whether a thread whose mark is now [archivedAt] is in the state that was asked for: what `archiveInStore` gives back the thread for, and null otherwise. */
fun archiveDone(archivedAt: Long?, archive: Boolean): Boolean = (archivedAt != null) == archive

/** The link under Settled: `Archived · 14`; null with nothing archived. */
fun archivedLink(count: Int): String? = if (count > 0) "Archived · $count" else null

const val ARCHIVED_EMPTY: String = "Nothing is archived."

/** What the archived list needs to know of a thread. */
data class ArchiveFacts(val id: String, val title: String, val projectPath: String, val archivedAt: Long?)

/** One row of the archived list: the thread, its project by its folder's name, and how long ago it was archived. Its actions are `Restore` and `Delete…`. */
data class ArchivedRow(val id: String, val title: String, val project: String, val ago: String)

private fun folderName(path: String): String = lineOf(path.takeLast(1_000).trimEnd('/').substringAfterLast('/'), 120)

/**
 * The archived threads among [threads], newest archived first; with a [project] (its path) only that project's.
 * [ago] says how long ago a time was (the palette's `ago`); what it says is shown on one line, and a clock that
 * fails loses no row.
 */
fun archivedRows(threads: List<ArchiveFacts>, project: String?, now: Long, ago: (thenMs: Long, nowMs: Long) -> String): List<ArchivedRow> =
  threads.filter { it.archivedAt != null && (project == null || it.projectPath == project) }.sortedByDescending { it.archivedAt }.map {
    val said = try {
      ago(it.archivedAt!!, now)
    }
    catch (_: Exception) {
      ""
    }
    ArchivedRow(it.id, lineOf(it.title.take(1_200), 300), folderName(it.projectPath), lineOf(said.take(200), 40))
  }

/** What the list's sections are built from: everything not archived. [archivedAt] reads a thread's mark. */
fun <T> listed(threads: List<T>, archivedAt: (T) -> Long?): List<T> = threads.filter { archivedAt(it) == null }

/** How many of [threads] are archived, for [archivedLink]. */
fun <T> archivedCount(threads: List<T>, archivedAt: (T) -> Long?): Int = threads.count { archivedAt(it) != null }

/** The list's bar when a thread link names an archived thread: no tab opens for it. */
fun archivedOpenNotice(title: String): String = "\"${lineOf(title.take(480), 120)}\" is archived: restore it from Archived to open it."

/** The list's bar when a thread was not archived because it is no longer settled. */
fun notArchivedNotice(title: String): String = "\"${lineOf(title.take(480), 120)}\" was not archived: it is working again."
