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
  file: () -> Path?,
  sizeAtStart: Long,
  running: () -> Set<String>,
  exited: Deferred<Int>?,
  onEnd: (TaskEnd) -> Unit,
  onExit: () -> Unit,
  ownTurn: () -> OwnTurn? = { null },
  onTurnEnd: (OwnTurn) -> Unit = {},
  over: () -> Boolean = { true },
) {
  /** The callers of [round] that wait for a read. */
  private val asks = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)

  /**
   * Asks for one read of the record now, and returns when a read that started after this call is done. It returns
   * at once for a follower that ended, and when the follower ends first. The one coroutine of the follower does
   * the read.
   */
  suspend fun round() {
    if (!job.isActive) return
    val done = CompletableDeferred<Unit>()
    asks.trySend(done)
    select {
      done.onAwait {}
      job.onJoin {}
    }
  }

  val job: Job = scope.launch(Dispatchers.IO) {
    val reader = RecordReader(sizeAtStart)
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
    val asked = ArrayList<CompletableDeferred<Unit>>()
    while (true) {
      while (true) asked += asks.tryReceive().getOrNull() ?: break
      // The agent's process ended: the record is read once more, so an end that it wrote before its exit is told
      // as that end, and only then is the rest ended by [onExit].
      val exitedNow = exited != null && exited.isCompleted
      // The session can take an own turn after the line of its end was read.
      try {
        tell(ownTurn())
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
      }
      if (!exitedNow && running().isEmpty() && ownTurn() == null && over()) return@launch
      val lines = try {
        file()?.let(reader::read).orEmpty()
      }
      catch (_: IOException) {
        emptyList()
      }
      for (line in lines) {
        // Asked again for each line: a task that one line ended is not ended by a second line.
        val now = running()
        val own = ownTurn()
        turnEndAt(line)?.let { lastEnd = maxOf(it, lastEnd ?: it) }
        if (now.isEmpty() && own == null) {
          if (!exitedNow && over()) return@launch
          continue
        }
        try {
          taskEnd(line, now)?.let(onEnd)
          tell(own)
        }
        catch (e: Exception) {
          // The caller could not take this end, as when its thread was deleted. The follower goes on.
          rethrowControlFlowException(e)
        }
      }
      for (ask in asked) ask.complete(Unit)
      asked.clear()
      if (exitedNow) {
        onExit()
        return@launch
      }
      // The next read is after [pollMs], at once when a caller of [round] asks for it, or when the agent's process ends.
      select {
        asks.onReceive { asked += it }
        if (exited != null && !exited.isCompleted) exited.onAwait {}
        onTimeout(pollMs) {}
      }
    }
  }
}
