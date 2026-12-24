package j3.sessions

import j3.threads.NameToSend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coalescing, single-flight sender for `session/set_title` (#99). Rapid renames collapse so only the in-flight entry
 * and the newest queued entry are sent. An `A -> B -> A` sequence while `A` is in flight still sends the final `A`
 * because [NameToSend.number] strictly increases. Never blocks turns, Stop, or close.
 */
internal class TitleQueue(
  private val scope: CoroutineScope,
  private val send: suspend (NameToSend) -> Boolean,
  private val onSent: (NameToSend) -> Unit,
) {
  private val lock = Any()
  private var sending = false
  private var pending: NameToSend? = null

  fun offer(entry: NameToSend) {
    val start = synchronized(lock) {
      val current = pending
      if (current == null || entry.number >= current.number) pending = entry
      if (sending) false else {
        sending = true
        true
      }
    }
    if (start) drain()
  }

  private fun drain() {
    scope.launch {
      while (true) {
        val next = synchronized(lock) {
          val take = pending
          pending = null
          if (take == null) sending = false
          take
        } ?: return@launch
        val ok = try {
          send(next)
        }
        catch (e: CancellationException) {
          val restart = synchronized(lock) {
            if (pending != null && scope.isActive) true else {
              sending = false
              false
            }
          }
          if (restart) drain()
          throw e
        }
        catch (_: Exception) {
          false
        }
        if (ok) {
          try {
            onSent(next)
          }
          catch (e: CancellationException) {
            val restart = synchronized(lock) {
              if (pending != null && scope.isActive) true else {
                sending = false
                false
              }
            }
            if (restart) drain()
            throw e
          }
          catch (_: Exception) {
          }
        }
      }
    }
  }
}
