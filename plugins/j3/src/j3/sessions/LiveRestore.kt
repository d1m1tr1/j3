package j3.sessions

import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.LiveCounts
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.backgroundKind
import j3.threads.backgroundState
import j3.threads.endNoticeKey
import j3.threads.runningBackground
import j3.threads.turnNumberOf
import j3.threads.visibleItems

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

/**
 * What a transcript says of the work that ended: the number of the [turn] of the last reply that is shown, the items
 * that [ended] in it, and the keys of the items whose start a rewind [hid]. [cut]: a rewind stands after that reply.
 */
internal class ShownEnds(val turn: Long?, val ended: List<TranscriptItem.Background>, val hid: Set<String>, val cut: Boolean)

/**
 * The [ShownEnds] of [items], a whole transcript. The last reply is the last turn shown that is no Stop's own message
 * ([TranscriptItem.UserMessage.stop]). Work ended in it when its notice does not stand before that turn: a notice that a rewind hid
 * tells of an end after it.
 */
internal fun shownEnds(items: List<TranscriptItem>): ShownEnds {
  val work = items.filterIsInstance<TranscriptItem.Background>()
  val shown = visibleItems(items)
  val keys = shown.mapTo(HashSet()) { it.key }
  val hid = work.filter { it.key !in keys }.mapTo(HashSet()) { it.key }
  val from = shown.indexOfLast { j3.ui.chat.startsTurn(it) && !(it is TranscriptItem.UserMessage && it.stop) }
  if (from < 0) return ShownEnds(null, emptyList(), hid, cut = false)
  val before = shown.subList(0, from).mapTo(HashSet()) { it.key }
  val all = items.mapTo(HashSet()) { it.key }
  val ended = work.filter { item ->
    val notice = endNoticeKey(item)
    // With no notice at all nobody knows when it ended: it is of the reply only when it began in it.
    item.key !in hid && backgroundState(item.state) != BackgroundState.RUNNING && notice !in before && (notice in all || item.key !in before)
  }
  return ShownEnds(turnNumberOf(shown[from].key)?.toLong(), ended, hid, cut = shown.drop(from).any { it is TranscriptItem.Cut })
}
