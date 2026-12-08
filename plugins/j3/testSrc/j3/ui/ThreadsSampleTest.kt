package j3.ui

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class ThreadsSampleTest {
  /** Twenty changes, one every 5 ms: what a stream of chunks does to the revision of the store. */
  private var records: List<j3.threads.J3Thread> = emptyList()

  private suspend fun burst(revision: MutableStateFlow<Long>) {
    repeat(20) { revision.value += 1; delay(5) }
  }

  @Test
  fun `twenty chunks in a tenth of a second make a few reads, not twenty, and the last value comes`() = runBlocking {
    val revision = MutableStateFlow(0L)
    val raw = AtomicInteger()
    val sampled = AtomicInteger()
    val lastSeen = AtomicInteger(-1)
    val rawJob = launch { revision.collect { raw.incrementAndGet() } }
    val sampledJob = launch { revision.threadListLooks { records }.collect { sampled.incrementAndGet(); lastSeen.set(it.toInt()) } }
    delay(100)
    burst(revision)
    withTimeout(5_000) { while (lastSeen.get() != 20) delay(10) }
    rawJob.cancel()
    sampledJob.cancel()
    println("reads for 20 chunks: before=${raw.get()} after=${sampled.get()}")
    assertTrue(raw.get() >= 10, "unsampled reads: ${raw.get()}")
    assertTrue(sampled.get() <= 4, "sampled reads: ${sampled.get()}")
  }

  @Test
  fun `a change that comes alone is seen within one period`() = runBlocking {
    val revision = MutableStateFlow(0L)
    val seen = AtomicInteger(-1)
    val job: Job = launch { revision.threadListLooks { records }.collect { seen.set(it.toInt()) } }
    delay(300)
    revision.value = 1
    val began = System.currentTimeMillis()
    withTimeout(2_000) { while (seen.get() != 1) delay(5) }
    val took = System.currentTimeMillis() - began
    job.cancel()
    assertTrue(took <= 2 * THREAD_LIST_LOOK_MS, "took $took ms")
    assertEquals(1, seen.get())
  }

  @Test
  fun `a change of a thread record is delivered at once, between two ticks`() = j3.withTempHome { runBlocking {
    val store = j3.threads.ThreadStore()
    val revision = MutableStateFlow(0L)
    val seen = AtomicInteger(-1)
    val job: Job = launch { revision.threadListLooks { store.list() }.collect { seen.set(it.toInt()) } }
    val id = store.create("/tmp", "replay", null, "T").id
    delay(450)
    var slowest = 0L
    for (trial in 1..5) {
      delay(37L * trial)
      store.update(id) { it.copy(title = "t$trial") }
      val began = System.currentTimeMillis()
      revision.value = 100L * trial
      withTimeout(2_000) { while (seen.get() != 100 * trial) delay(1) }
      slowest = maxOf(slowest, System.currentTimeMillis() - began)
    }
    job.cancel()
    println("slowest delivery of a record change: $slowest ms")
    assertTrue(slowest < THREAD_LIST_LOOK_MS / 2, "slowest $slowest ms")
  } }
}
