package j3.dev

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [read] once [work] is done, as a dev command looks at what the work changed; null when it is not done within
 * [timeoutMs].
 */
internal suspend fun <T> settled(work: kotlinx.coroutines.Job, timeoutMs: Long, read: () -> T): T? =
  // Work that was cancelled or failed changed nothing to look at.
  if (withTimeoutOrNull(timeoutMs) { work.join() } == null || work.isCancelled) null else read()

/**
 * Runs the dev command [name] so that it never looks like silence. A command that throws is given to [report].
 * A command that still runs after [limitMs] is given to [report] too, and is left running in [scope]: the caller
 * goes on to the next command.
 */
internal suspend fun watched(scope: CoroutineScope, name: String, limitMs: Long, report: (String, Throwable?) -> Unit, block: suspend () -> Unit) {
  val job = scope.launch {
    try {
      block()
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      report("j3 dev $name: failed: ${e.message}", e)
    }
  }
  if (withTimeoutOrNull(limitMs) { job.join() } == null) {
    report("j3 dev $name: still running after ${limitMs / 1000} s; the next command is read", null)
  }
}

/**
 * How long the dev [command] may run before the next command is read, in milliseconds. A command has a minute.
 * `net-watch` has its seconds and a minute more. The pictures of the background work take longer than a minute, and
 * the real run of a background command waits for the command to end.
 */
internal fun devLimitMs(command: String): Long = netWatchSeconds(command)?.let { (it + 60) * 1000L } ?: when (command) {
  "background-shots" -> 180_000L
  "background-real" -> 240_000L
  else -> 60_000L
}
