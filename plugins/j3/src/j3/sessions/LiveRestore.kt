package j3.sessions

import j3.threads.BackgroundKind
import j3.threads.LiveCounts
import j3.threads.ThreadStore
import j3.threads.backgroundKind
import j3.threads.runningBackground

/**
 * Phase 2 of the restart (#79 Call 8), after the store is built and off the UI thread: the counts of each thread are
 * rebuilt from the items that its transcript keeps as running (also for an old file that kept no counts, and after a
 * crash between the two writes). A transcript that cannot be read keeps the stored counts, and nothing is said. A
 * thread that was deleted meanwhile is skipped, and so is the write of a thread that has a session ([hasSession]):
 * that session's sweep writes its counts. Gives the threads that have running items, also when their write failed: their sessions decide,
 * item by item, what still runs ([ThreadSession.sweepBackground]). Reads files: not for the UI thread.
 */
internal fun restoreLiveCounts(store: ThreadStore, hasSession: (String) -> Boolean = { false }): List<String> {
  val out = ArrayList<String>()
  for (thread in store.list()) {
    val items = store.peekTranscriptOrNull(thread.id) ?: continue
    val running = runningBackground(items)
    val subagents = running.count { backgroundKind(it.kind) == BackgroundKind.SUBAGENT }
    val counts = if (running.isEmpty()) LiveCounts()
                 else LiveCounts(running.size - subagents, subagents, thread.live.since ?: running.minOf { it.startedAt })
    if (counts != thread.live && !hasSession(thread.id)) {
      try {
        // In the step of the write: a session that opened meanwhile has its counts from its sweep.
        store.update(thread.id) { if (it.live == thread.live && !hasSession(thread.id)) it.copy(live = counts) else it }
      }
      catch (e: Exception) {
        com.intellij.diagnostic.rethrowControlFlowException(e)
        // Deleted in this moment, or the disk refused: the next write of the thread puts its counts right. Its
        // running items still get their session.
        if (store.get(thread.id) == null) continue
      }
    }
    if (running.isNotEmpty()) out += thread.id
  }
  return out
}
