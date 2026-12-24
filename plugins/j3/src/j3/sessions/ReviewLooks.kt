package j3.sessions

import j3.checkpoints.Checkpoint
import j3.checkpoints.Checkpoints
import j3.checkpoints.ComparisonResult
import j3.checkpoints.HeadSeen
import j3.checkpoints.TakeResult
import j3.review.FolderLook
import j3.review.LookFound
import j3.review.LookGap
import j3.review.LookOther
import j3.review.LookDue
import j3.review.lookAdded
import j3.review.lookLine
import j3.threads.J3Thread
import j3.threads.ThreadStore
import j3.threads.TranscriptItem

/**
 * The looks at the folder of the review [threadId], before and after what each message to its agent set going (#93). One line for a message,
 * under its reply, always beside the folder as it was before the message. It reads git: used off the UI thread, one call at a time.
 */
internal class ReviewLooks(private val threadId: String, private val store: ThreadStore, private val checkpoints: (workDir: String) -> Checkpoints, private val now: () -> Long = System::currentTimeMillis) {
  /** The folder before the message of turn [turn], and all that was found since. */
  private class Base(val turn: Int, val folder: String?, val snapshot: Checkpoint?, val head: HeadSeen?, val gap: LookGap?, val at: Long) {
    val paths = LinkedHashSet<String>()
    var look = FolderLook(from = snapshot?.index)
    var done = false
    /** Something of it ran at the last look: one more is owed when that has ended. */
    var owed = false
    /** The message before, whose work still runs: it is the last one again when this one never goes. */
    var previous: Base? = null
  }

  @Volatile private var base: Base? = null

  /** The turn whose message still waits for its last look; null for none. */
  val open: Int? get() = base?.takeIf { !it.done }?.turn

  /** When the message of turn [turn] went, in epoch milliseconds; now for one that is not looked at. */
  fun began(turn: Int): Long = base?.takeIf { it.turn == turn }?.at ?: now()

  /** The message of turn [turn] goes now: the folder is as [taken] has it. */
  fun begin(turn: Int, folder: String?, taken: TakeResult) {
    val snapshot = (taken as? TakeResult.Done)?.taken?.snapshot
    val head = if (snapshot == null) null else head(folder)
    base = Base(turn, folder, snapshot, head, gapOf(taken), now()).also { it.previous = base?.takeIf { before -> !before.done && before.turn != turn } ?: base?.previous?.takeIf { _ -> base?.turn == turn } }
    due(LookDue(turn))
  }

  /** The folder is as [taken] has it, at an end of what the message of turn [turn] set going. [runs]: something of it still runs. [unknown]: how something of it ended is not known. */
  fun look(turn: Int, taken: TakeResult, runs: Boolean, unknown: Boolean = false) {
    val base = base?.takeIf { it.turn == turn } ?: return
    base.previous = null
    var gap = base.gap ?: gapOf(taken)
    val from = base.snapshot
    val to = (taken as? TakeResult.Done)?.taken?.snapshot
    if (from != null && to != null && base.folder != null) when (val compared = checkpoints(base.folder).compare(from, to)) {
      is ComparisonResult.Done -> {
        val head = head(base.folder)
        // Without the commit the look is no whole one, and what it found in the files counts all the same.
        if (head == null || base.head == null) gap = LookGap.FAILED
        base.paths += compared.paths
        base.look = lookAdded(base.look, LookFound(compared.paths, head != null && base.head != null && head != base.head, to.index), base.paths, others(base))
      }
      ComparisonResult.TimedOut -> gap = LookGap.TIME
      ComparisonResult.Unavailable -> gap = LookGap.NO_SNAPSHOTS
      ComparisonResult.Failed -> gap = LookGap.FAILED
    }
    if (gap == null && unknown) gap = LookGap.FAILED
    // What could not be looked at once stays said.
    if (gap != null) base.look = base.look.copy(gap = base.look.gap ?: gap)
    write(turn, base.look)
    base.done = !runs
    base.owed = runs
    due(if (runs) LookDue(turn, again = true) else null)
  }

  /** Whether the message of turn [turn] is the last one that is looked at. */
  fun looksAt(turn: Int): Boolean = base?.turn == turn

  /** What the message of turn [turn] left running has ended: true for the first who comes to look, and only while it is the last message. One end, one look. */
  @Synchronized
  fun claim(turn: Int): Boolean {
    val base = base?.takeIf { it.turn == turn && !it.done && it.owed } ?: return false
    base.owed = false
    return true
  }

  /** The message of turn [turn] never went to the agent: nothing is looked at for it. The turn before it when something of that one still ran as this one was made ready; it is looked at again. */
  fun forget(turn: Int): Int? {
    val gone = base?.takeIf { it.turn == turn } ?: return null
    val before = gone.previous
    base = before
    due(before?.let { LookDue(it.turn, again = true) })
    return before?.turn
  }

  /** The message of turn [turn] set going something more: it is looked at once more when that has ended. */
  fun reopen(turn: Int) {
    val base = base?.takeIf { it.turn == turn && it.done } ?: return
    base.done = false
    due(LookDue(turn, again = true))
  }

  /** j3 was closed before the last look after a message: there is no second one, and the line says so. */
  fun closedMeanwhile() {
    if (base != null) return
    val left = store.get(threadId)?.lookDue ?: return
    val said = (store.transcript(threadId).firstOrNull { it.key == keyOf(left.turn) } as? TranscriptItem.Notice)?.look ?: FolderLook(looked = left.again)
    write(left.turn, said.copy(gap = said.gap ?: LookGap.CLOSED))
    due(null)
  }

  /** The snapshots that lines refer to. */
  fun referred(items: List<TranscriptItem>): Set<Int> = items.flatMapTo(HashSet()) { item -> (item as? TranscriptItem.Notice)?.look?.takeIf { it.shows }?.let { listOfNotNull(it.from, it.to) }.orEmpty() } + setOfNotNull(base?.snapshot?.index, base?.previous?.snapshot?.index)

  /** Only the snapshots [kept] are there: a line whose snapshots went loses its link, and stays. */
  fun pruned(kept: Set<Int>) {
    for (item in store.transcript(threadId)) {
      val look = (item as? TranscriptItem.Notice)?.look?.takeIf { it.shows } ?: continue
      if (look.from !in kept || look.to !in kept) store.append(threadId, item.copy(look = look.copy(gone = true)))
    }
  }

  private fun head(folder: String?): HeadSeen? = folder?.let { try { checkpoints(it).head() } catch (e: InterruptedException) { throw e } catch (_: Exception) { null } }

  private fun gapOf(taken: TakeResult): LookGap? = when (taken) {
    is TakeResult.Done -> null
    TakeResult.Unavailable -> LookGap.NO_SNAPSHOTS
    TakeResult.TimedOut -> LookGap.TIME
    TakeResult.Failed -> LookGap.FAILED
  }

  /** The other threads that had a turn in the folder since the message: one that runs now, or whose last turn ended after it. */
  private fun others(base: Base): List<LookOther> = store.list().filter { it.id != threadId && workedIn(it, base) }.map { LookOther(it.id, it.title) }

  private fun workedIn(thread: J3Thread, base: Base): Boolean =
    thread.workDir.trimEnd('/') == base.folder?.trimEnd('/') && (thread.turnStartedAt != null || (thread.turnEnd ?: 0) >= base.at)

  private fun keyOf(turn: Int) = "t$turn-looked"

  private fun write(turn: Int, look: FolderLook) {
    val line = lookLine(look) ?: return
    store.append(threadId, TranscriptItem.Notice(keyOf(turn), line, isError = false, look = look))
    store.flush(threadId)
  }

  /** A disk that refuses it costs the line after a crash, and nothing of the review. */
  private fun due(due: LookDue?) {
    try { store.setLookDue(threadId, due) } catch (_: java.io.IOException) { }
  }
}
