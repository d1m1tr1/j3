package j3.sessions

import j3.threads.NameToSend
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class ThreadSessionTitleTest {
  @Test
  fun `TitleQueue coalesces rapid renames and sends final A after A to B to A while first A is in flight`() = runBlocking {
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val sent = CopyOnWriteArrayList<Pair<String, Long>>()
    val cleared = CopyOnWriteArrayList<Long>()
    val firstStarted = CompletableDeferred<Unit>()
    val firstRelease = CompletableDeferred<Unit>()
    val done = CompletableDeferred<Unit>()
    val queue = TitleQueue(
      scope,
      send = { entry ->
        sent += entry.text to entry.number
        if (entry.number == 1L) {
          firstStarted.complete(Unit)
          firstRelease.await()
        }
        else {
          done.complete(Unit)
        }
        true
      },
      onSent = { cleared += it.number },
    )
    try {
      queue.offer(NameToSend("A", 1, "A"))
      firstStarted.await()
      queue.offer(NameToSend("B", 2, "B"))
      queue.offer(NameToSend("C", 3, "C"))
      queue.offer(NameToSend("A", 4, "A"))
      delay(20)
      firstRelease.complete(Unit)
      done.await()
      delay(20)
      assertEquals(listOf("A" to 1L, "A" to 4L), sent.toList())
      assertEquals(listOf(1L, 4L), cleared.toList())
    }
    finally {
      scope.cancel()
    }
  }
}
