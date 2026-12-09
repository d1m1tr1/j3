package j3.sessions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.nio.file.Path

/**
 * Follows Claude's record of one agent session and tells how its background tasks end. One coroutine on
 * [Dispatchers.IO] does all the work. Each [pollMs] it does these steps:
 *
 * 1. When [exited] is complete, it calls [onExit] and ends.
 * 2. When [running] gives no task, it ends.
 * 3. It asks [file] for the record, reads what was added, and calls [onEnd] for each end of a task of [running].
 *
 * A record that is not there and a read that fails change nothing: the next round tries again. [sizeAtStart] is the
 * size of the record when the first task started. [job] ends also when [scope] ends.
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
) {
  val job: Job = scope.launch(Dispatchers.IO) {
    val reader = RecordReader(sizeAtStart)
    while (true) {
      if (exited != null && exited.isCompleted) {
        onExit()
        return@launch
      }
      if (running().isEmpty()) return@launch
      val lines = try {
        file()?.let(reader::read).orEmpty()
      }
      catch (_: IOException) {
        emptyList()
      }
      // Asked again for each line: a task that one line ended is not ended by a second line.
      for (line in lines) taskEnd(line, running())?.let(onEnd)
      delay(pollMs)
    }
  }
}
