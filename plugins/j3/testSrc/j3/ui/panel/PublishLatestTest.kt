package j3.ui.panel

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class PublishLatestTest {
  @Test
  fun `a state that was still made when another thread was selected is not published`() = runBlocking {
    val asked = Channel<String>(Channel.UNLIMITED)
    val started = Channel<String>(Channel.UNLIMITED)
    val published = Channel<String>(Channel.UNLIMITED)
    val gate = CompletableDeferred<Unit>()
    val selected = java.util.concurrent.atomic.AtomicReference("a")
    val job = launch(Dispatchers.Default) {
      publishLatest(asked.receiveAsFlow(), make = { id ->
        started.send(id)
        // The state of "a" is made to its end, whatever happens meanwhile.
        if (id == "a") withContext(NonCancellable) { gate.await() }
        "state of $id"
      }, still = { id, _ -> id == selected.get() }, publish = { _, state -> published.trySend(state) })
    }
    withTimeout(10_000) {
      asked.send("a")
      assertEquals("a", started.receive())
      selected.set("b")
      asked.send("b")
      gate.complete(Unit)
      assertEquals("state of b", published.receive())
    }
    job.cancel()
    assertEquals(null, published.tryReceive().getOrNull())
  }

  @Test
  fun `a new selection ends the making of the state before it`() = runBlocking {
    val asked = Channel<String>(Channel.UNLIMITED)
    val started = Channel<String>(Channel.UNLIMITED)
    val published = Channel<String>(Channel.UNLIMITED)
    val job = launch(Dispatchers.Default) {
      publishLatest(asked.receiveAsFlow(), make = { id ->
        started.send(id)
        if (id == "a") awaitCancellation()
        "state of $id"
      }, still = { _, _ -> true }, publish = { _, state -> published.trySend(state) })
    }
    withTimeout(10_000) {
      asked.send("a")
      assertEquals("a", started.receive())
      asked.send("b")
      assertEquals("state of b", published.receive())
    }
    job.cancel()
  }

  @Test
  fun `a state that is out of date when it is made is made again`() = runBlocking {
    val asked = Channel<String>(Channel.UNLIMITED)
    val published = Channel<String>(Channel.UNLIMITED)
    val made = AtomicInteger()
    val job = launch(Dispatchers.Default) {
      // The folder of the thread changed while the first state was made.
      publishLatest(asked.receiveAsFlow(), make = { id -> "state ${made.incrementAndGet()} of $id" }, still = { _, state -> !state.startsWith("state 1 ") }, publish = { _, state -> published.trySend(state) })
    }
    withTimeout(10_000) {
      asked.send("a")
      assertEquals("state 2 of a", published.receive())
    }
    job.cancel()
    assertEquals(null, published.tryReceive().getOrNull())
  }
}
