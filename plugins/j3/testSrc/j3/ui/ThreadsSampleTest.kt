package j3.ui

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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

  /** In the virtual time of [runTest], so the period of the sample and the pace of the burst do not depend on how fast the machine is. */
  @Test
  fun `twenty chunks in a tenth of a second make a few reads, not twenty, and the last value comes`() = runTest {
    val revision = MutableStateFlow(0L)
    val raw = AtomicInteger()
    val sampled = AtomicInteger()
    val lastSeen = AtomicInteger(-1)
    val rawJob = launch { revision.collect { raw.incrementAndGet() } }
    val sampledJob = launch { revision.threadListLooks(records = { records }).collect { sampled.incrementAndGet(); lastSeen.set(it.toInt()) } }
    delay(100)
    burst(revision)
    delay(THREAD_LIST_LOOK_MS * 2)
    assertEquals(20, lastSeen.get(), "the last value comes")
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
    val job: Job = launch { revision.threadListLooks(records = { records }).collect { seen.set(it.toInt()) } }
    delay(300)
    revision.value = 1
    val began = System.currentTimeMillis()
    withTimeout(2_000) { while (seen.get() != 1) delay(5) }
    val took = System.currentTimeMillis() - began
    job.cancel()
    println("a lone change came after $took ms")
    assertEquals(1, seen.get())
  }

  /** The period is a minute: only the path for a changed record can deliver within the test, whatever the load. */
  @Test
  fun `a change of a thread record is delivered at once, not at the tick`() = j3.withTempHome { runBlocking {
    val store = j3.threads.ThreadStore()
    val revision = MutableStateFlow(0L)
    val seen = AtomicInteger(-1)
    val id = store.create("/tmp", "replay", null, "T").id
    val job: Job = launch { revision.threadListLooks(60_000) { store.list() }.collect { seen.set(it.toInt()) } }
    withTimeout(5_000) { while (seen.get() != 0) delay(1) }
    for (trial in 1..5) {
      store.update(id) { it.copy(title = "t$trial") }
      revision.value = 100L * trial
      withTimeout(5_000) { while (seen.get() != 100 * trial) delay(1) }
    }
    job.cancel()
  } }

  @Test
  fun `a chunk that changes no record waits for the tick`() = runBlocking {
    val revision = MutableStateFlow(0L)
    val seen = AtomicInteger(-1)
    val job: Job = launch { revision.threadListLooks(60_000) { emptyList() }.collect { seen.set(it.toInt()) } }
    withTimeout(5_000) { while (seen.get() != 0) delay(1) }
    revision.value = 7
    delay(300)
    job.cancel()
    assertEquals(0, seen.get())
  }
}
