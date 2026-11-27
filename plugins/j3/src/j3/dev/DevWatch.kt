package j3.dev

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
