package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class SubmitGateTest {
  /** Waits, without a sleep, until [thread] stands at a lock. */
  private fun awaitBlocked(thread: Thread) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
    while (thread.state != Thread.State.BLOCKED) {
      check(System.nanoTime() < end) { "The thread did not reach the gate: ${thread.state}" }
      Thread.onSpinWait()
    }
  }

  @Test
  fun `a writing leaves once`() {
    val gate = SubmitGate { 4 }
    val handed = AtomicInteger()
    assertEquals(Passed.SENT, gate.submit(4) { handed.incrementAndGet(); true })
    assertEquals(Passed.ALREADY_SENT, gate.submit(4) { handed.incrementAndGet(); true })
    assertEquals(1, handed.get())
  }

  @Test
  fun `a writing that is not the one in the box does not leave`() {
    val gate = SubmitGate { 5 }
    val handed = AtomicInteger()
    assertEquals(Passed.NOT_CURRENT, gate.submit(4) { handed.incrementAndGet(); true })
    assertEquals(0, handed.get())
    assertEquals(Passed.SENT, gate.submit(5) { true })
  }

  @Test
  fun `nothing leaves a closed tab`() {
    val gate = SubmitGate { 0 }
    val handed = AtomicInteger()
    gate.close()
    assertEquals(Passed.CLOSED, gate.submit(0) { handed.incrementAndGet(); true })
    assertEquals(0, handed.get())
  }

  @Test
  fun `a writing that nothing took can be sent again`() {
    val gate = SubmitGate { 2 }
    assertEquals(Passed.NOTHING, gate.submit(2) { false })
    assertEquals(Passed.SENT, gate.submit(2) { true })
    assertEquals(Passed.ALREADY_SENT, gate.submit(2) { true })
  }

  @Test
  fun `a writing whose handing over failed can be sent again`() {
    val gate = SubmitGate { 2 }
    runCatching { gate.submit(2) { error("no disk") } }
    assertEquals(Passed.SENT, gate.submit(2) { true })
  }

  @Test
  fun `the next writing leaves after the one before`() {
    val now = AtomicLong(1)
    val gate = SubmitGate { now.get() }
    assertEquals(Passed.SENT, gate.submit(1) { now.set(2); true })
    assertEquals(Passed.SENT, gate.submit(2) { now.set(3); true })
    assertEquals(Passed.NOT_CURRENT, gate.submit(1) { true })
  }

  @Test
  fun `a close that comes while a message leaves waits for it, and nothing leaves after`() {
    val gate = SubmitGate { 0 }
    val inside = CountDownLatch(1)
    val go = CountDownLatch(1)
    val order = CopyOnWriteArrayList<String>()
    val sender = thread(isDaemon = true) {
      gate.submit(0) {
        inside.countDown()
        go.await()
        order += "handed"
        true
      }
    }
    assertTrue(inside.await(20, TimeUnit.SECONDS))
    val closer = thread(isDaemon = true) {
      gate.close()
      order += "closed"
    }
    // The close stands at the gate: it does not fall between the check and the handing over.
    awaitBlocked(closer)
    go.countDown()
    sender.join()
    closer.join()
    assertEquals(listOf("handed", "closed"), order)
    assertEquals(Passed.CLOSED, gate.submit(0) { order += "late"; true })
    assertEquals(listOf("handed", "closed"), order)
  }

  @Test
  fun `two that send the same writing at the same moment send one message`() {
    val now = AtomicLong(7)
    val gate = SubmitGate { now.get() }
    val inside = CountDownLatch(1)
    val go = CountDownLatch(1)
    val handed = AtomicInteger()
    // What each of the two was told, kept apart: which of them writes its answer down first after the gate says nothing.
    val toldFirst = java.util.concurrent.atomic.AtomicReference<Passed>()
    val toldSecond = java.util.concurrent.atomic.AtomicReference<Passed>()
    val first = thread(isDaemon = true) {
      toldFirst.set(gate.submit(7) {
        inside.countDown()
        go.await()
        handed.incrementAndGet()
        // The box is emptied with the message: a new writing.
        now.set(8)
        true
      })
    }
    assertTrue(inside.await(20, TimeUnit.SECONDS))
    val second = thread(isDaemon = true) { toldSecond.set(gate.submit(7) { handed.incrementAndGet(); true }) }
    awaitBlocked(second)
    go.countDown()
    first.join()
    second.join()
    assertEquals(1, handed.get())
    // The one that was in the gate first sent it; the one that waited is told so. Never the other way round.
    assertEquals(Passed.SENT to Passed.ALREADY_SENT, toldFirst.get() to toldSecond.get())
  }
}
