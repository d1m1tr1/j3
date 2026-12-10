package j3.sessions

import com.intellij.diagnostic.rethrowControlFlowException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.nio.file.Path

/**
 * Follows Claude's record of one agent session. It tells how the background tasks of the session end, and when a
 * turn that the agent started by itself ended. One coroutine on [Dispatchers.IO] does all the work. Each [pollMs]
 * it does these steps:
 *
 * 1. When [exited] is complete, it calls [onExit] and ends.
 * 2. When [running] gives no task and [ownTurn] gives no turn, it asks [over]. With the answer true, it ends.
 * 3. It asks [file] for the record, and reads what was added. It calls [onEnd] for each end of a task of [running].
 *    It calls [onTurnEnd] for a line that tells the end of a turn ([turnEndAt]) at a time that is not before
 *    [ownTurn], once for each own turn.
 *
 * [ownTurn] is the start of the own turn that is open now, in epoch milliseconds. Null when none is open. [over]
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
  ownTurn: () -> Long? = { null },
  onTurnEnd: (startedAt: Long) -> Unit = {},
  over: () -> Boolean = { true },
) {
  val job: Job = scope.launch(Dispatchers.IO) {
    val reader = RecordReader(sizeAtStart)
    // The start of the own turn whose end was told.
    var told: Long? = null
    while (true) {
      if (exited != null && exited.isCompleted) {
        onExit()
        return@launch
      }
      if (running().isEmpty() && ownTurn() == null && over()) return@launch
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
        if (now.isEmpty() && own == null) {
          if (over()) return@launch
          continue
        }
        try {
          taskEnd(line, now)?.let(onEnd)
          if (own != null && own != told && turnEndAt(line)?.let { it >= own } == true) {
            told = own
            onTurnEnd(own)
          }
        }
        catch (e: Exception) {
          // The caller could not take this end, as when its thread was deleted. The follower goes on.
          rethrowControlFlowException(e)
        }
      }
      delay(pollMs)
    }
  }
}
