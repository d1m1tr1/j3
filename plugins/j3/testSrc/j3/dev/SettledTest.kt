package j3.dev

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SettledTest {
  @Test
  fun `the value is read once the work it waits for is done, even when that takes longer than a fixed wait`() = runBlocking {
    var rows = 5
    val job = launch {
      // Longer than the 400 ms the dev command waited before.
      delay(700)
      rows = 2
    }
    assertEquals(2, settled(job, timeoutMs = 5_000) { rows })
  }

  @Test
  fun `work that does not end in time gives no value`() {
    runBlocking {
      val never = CompletableDeferred<Unit>()
      assertNull(settled(never, timeoutMs = 200) { 1 })
      never.complete(Unit)
    }
  }

  @Test
  fun `work that was cancelled before it was done gives no value`() {
    runBlocking {
      val cancelled = launch { delay(10_000) }
      cancelled.cancel()
      assertNull(settled(cancelled, timeoutMs = 1_000) { 1 })
    }
  }
}
