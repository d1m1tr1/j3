package j3.sessions

import com.intellij.diagnostic.rethrowControlFlowException
import j3.agents.OwnTurn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.io.IOException
import java.nio.file.Path

/**
 * Follows Claude's record of one agent session. It tells how the background tasks of the session end, and when a
 * turn that the agent started by itself ended. One coroutine on [Dispatchers.IO] does all the work. Each [pollMs]
 * it does these steps. It does them also at once when [round] asks for a read.
 *
 * 1. When [exited] is complete, it calls [onExit] and ends.
 * 2. When [running] gives no task and [ownTurn] gives no turn, it asks [over]. With the answer true, it ends.
 * 3. It asks [file] for the record, and reads what was added. It calls [onEnd] for each end of a task of [running].
 *    It calls [onTurnEnd] for a line that tells the end of a turn ([turnEndAt]) at a time that is not before
 *    the start of [ownTurn], once for each own turn. One line ends one own turn. A line that was read before the
 *    own turn was open counts also: only its time is kept. An own turn that ended already takes no end.
 *
 * [ownTurn] is the own turn that is open now. Null when none is open. [over]
 * lets the owner refuse the end, in one step with its own record of the follower.
 *
 * A record that is not there and a read that fails change nothing: the next round tries again. An [onEnd] that
 * throws does not end the follower. [sizeAtStart] is the size of the record when the follower started. [job] ends
 * also when [scope] ends.
 */
class BackgroundFollower(
  scope: CoroutineScope,
  pollMs: Long,
  private val file: () -> Path?,
  sizeAtStart: Long,
  private val running: () -> Set<String>,
  exited: Deferred<Int>?,
  private val onEnd: (TaskEnd) -> Unit,
  onExit: () -> Unit,
  ownTurn: () -> OwnTurn? = { null },
  onTurnEnd: (OwnTurn) -> Unit = {},
  over: () -> Boolean = { true },
) {
  /** The callers of [round] that wait for a read. */
  private val asks = Channel<CompletableDeferred<Boolean>>(Channel.UNLIMITED)

  /**
   * Asks for one read of the record now, and returns when a read that started after this call is done. It returns
   * at once for a follower that ended, and when the follower ends first. The one coroutine of the follower does
   * the read.
   */
  suspend fun round(): ReadOutcome {
    if (!job.isActive) return ReadOutcome(false, reads)
    val done = CompletableDeferred<Boolean>()
    asks.trySend(done)
    // The answer is of the read that started after this ask: an earlier read that ended meanwhile does not count.
    val ok = select {
      done.onAwait { it }
      job.onJoin { false }
    }
    return ReadOutcome(ok, reads)
  }

  /** The number of reads of the record that succeeded: the file was there and was read. */
  @Volatile var reads: Long = 0L
    private set

  /** The reader of the record, read under [readLock] only: by the coroutine and by [drainNow]. */
  private val reader = RecordReader(sizeAtStart)
  private val readLock = Any()

  /**
   * The ends that the record told of tasks that were not followed then, by task, the oldest first; at most
   * [UNCLAIMED_MAX]. A fast command can end, and its end be read, before the session read its start: the task
   * takes its end when it is followed. Guarded by [readLock].
   */
  private val unclaimed = LinkedHashMap<String, TaskEnd>()

  /** Tells the end of [line] when its task is followed now, and keeps it for later when it is not. Under [readLock]. */
  private fun take(line: String, now: Set<String>) {
    val end = taskEnd(line) { true } ?: return
    if (end.taskId in now) {
      unclaimed.remove(end.taskId)
      onEnd(end)
    }
    else {
      unclaimed[end.taskId] = end
      while (unclaimed.size > UNCLAIMED_MAX) unclaimed.remove(unclaimed.keys.first())
    }
  }

  /** Tells the kept ends of the tasks that are followed now. */
  private fun claim(): Unit = synchronized(readLock) {
    if (unclaimed.isEmpty()) return
    // Told in the step that takes them out, as [nextLine] does.
    for (end in running().mapNotNull { unclaimed.remove(it) }) {
      try {
        onEnd(end)
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
      }
    }
  }

  /**
   * The lines that were read and not looked at yet, the oldest first. The coroutine and [drainNow] both take from it, so
   * a line that one has read is never lost to the other. Guarded by [readLock].
   */
  private val unread = ArrayDeque<String>()

  /** Reads what was added to the record into [unread]. False when there is no record or the read failed: the next one tries again. */
  private fun readOnce(): Boolean = synchronized(readLock) {
    try {
      val path = file() ?: return false
      unread += reader.read(path)
      reads++
      true
    }
    catch (_: IOException) {
      false
    }
  }

  /**
   * Takes the next line of [unread] and tells its end when its task is followed, in one step: which tasks are followed
   * is asked in it too. Null when there is no line.
   */
  private fun nextLine(): Line? = synchronized(readLock) {
    val line = unread.removeFirstOrNull() ?: return null
    val now = running()
    try {
      take(line, now)
    }
    catch (e: Exception) {
      // The caller could not take this end, as when its thread was deleted. The follower goes on.
      rethrowControlFlowException(e)
    }
    Line(line, now.isNotEmpty())
  }

  /** A line that was taken, and whether a task was followed then. */
  private class Line(val text: String, val follows: Boolean)

  /**
   * One read of the record now, on the caller's thread, for the ends of tasks: before the session ends the rest as
   * gone, an end that the agent wrote before it went is told as that end. Reads a file: not for the UI thread.
   */
  fun drainNow() {
    claim()
    readOnce()
    while (nextLine() != null) Unit
    // A task can be followed since its line was taken.
    claim()
  }

  val job: Job = scope.launch(Dispatchers.IO) {
    // The own turn whose end was told.
    var told: OwnTurn? = null
    // The time of the last end of a turn that the record told, and that ended no own turn yet.
    var lastEnd: Long? = null
    // Tells the end of [own] when the record told an end that is not before its start. One line ends one turn.
    // A turn that ended already takes no end: the end stays for the next own turn.
    fun tell(own: OwnTurn?) {
      val end = lastEnd
      if (own == null || own === told || end == null || end < own.startedAt || own.endedBy != null) return
      told = own
      lastEnd = null
      onTurnEnd(own)
    }
    // The callers of [round] that the read of this round answers.
    val asked = ArrayList<CompletableDeferred<Boolean>>()
    while (true) {
      while (true) asked += asks.tryReceive().getOrNull() ?: break
      // The agent's process ended: the record is read once more, so an end that it wrote before its exit is told
      // as that end, and only then is the rest ended by [onExit].
      val exitedNow = exited != null && exited.isCompleted
      // A task that is followed now takes an end that was read before.
      claim()
      // The session can take an own turn after the line of its end was read.
      try {
        tell(ownTurn())
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
      }
      if (!exitedNow && running().isEmpty() && ownTurn() == null && over()) return@launch
      val read = readOnce()
      while (true) {
        // Asked again for each line: a task that one line ended is not ended by a second line.
        val own = ownTurn()
        val line = nextLine() ?: break
        turnEndAt(line.text)?.let { lastEnd = maxOf(it, lastEnd ?: it) }
        if (!line.follows && own == null) {
          if (!exitedNow && over()) return@launch
          continue
        }
        try {
          tell(own)
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
        }
      }
      // Each ask is answered by this read: whether it read the record.
      for (ask in asked) ask.complete(read)
      asked.clear()
      if (exitedNow) {
        // A task can be followed since its line was taken.
        claim()
        onExit()
        return@launch
      }
      // The next read is after [pollMs], at once when a caller of [round] asks for it, or when the agent's process ends.
      select {
        asks.onReceive { asked += it }
        // Registered also when it completed meanwhile: the select then returns at once, and the next round reads.
        if (exited != null) exited.onAwait {}
        onTimeout(pollMs) {}
      }
    }
  }
}

/** The most ends of tasks that were not followed when they were read, that a follower keeps. */
private const val UNCLAIMED_MAX = 64
