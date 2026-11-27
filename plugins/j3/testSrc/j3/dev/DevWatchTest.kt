package j3.dev

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class DevWatchTest {
  @Test
  fun `a command that ends in time reports nothing`() = runBlocking {
    val said = CopyOnWriteArrayList<String>()
    withTimeout(10_000) { coroutineScope { watched(this, "quick", 5_000, { m, _ -> said.add(m) }) {} } }
    assertEquals(emptyList<String>(), said.toTypedArray().asList())
  }

  @Test
  fun `a command that throws is reported, an error too`() = runBlocking {
    val said = CopyOnWriteArrayList<String>()
    withTimeout(10_000) {
      coroutineScope {
        watched(this, "broken", 5_000, { m, e -> said.add("$m / ${e?.javaClass?.simpleName}") }) { throw NoClassDefFoundError("j3/Missing") }
      }
    }
    assertEquals(listOf("j3 dev broken: failed: j3/Missing / NoClassDefFoundError"), said.toTypedArray().asList())
  }

  @Test
  fun `a command that hangs is reported and the reader goes on`() = runBlocking {
    val said = CopyOnWriteArrayList<String>()
    val never = CompletableDeferred<Unit>()
    withTimeout(10_000) {
      val scope = launch {
        coroutineScope { watched(this, "stuck", 50, { m, _ -> said.add(m) }) { never.await() } }
      }
      while (said.isEmpty()) kotlinx.coroutines.delay(10)
      assertTrue(said.single().startsWith("j3 dev stuck: still running after"), said.toString())
      scope.cancelAndJoin()
    }
  }
}
