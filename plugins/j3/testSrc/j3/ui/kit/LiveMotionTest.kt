package j3.ui.kit

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveMotionTest {
  /** A ticker on a test scheduler, whose clock is the scheduler's own time. */
  private class Rig {
    val scope = TestScope(StandardTestDispatcher())
    val motion = LiveMotion(CoroutineTickTimer(scope.backgroundScope), { scope.testScheduler.currentTime })
    val jobs: List<Job> get() = scope.backgroundScope.coroutineContext[Job]!!.children.filter { it.isActive }.toList()
  }

  @Test
  fun `the ticker stops at zero subscribers`() {
    val rig = Rig()
    val held = rig.motion.subscribe()
    rig.scope.runCurrent()
    rig.scope.advanceTimeBy(100)
    assertTrue(rig.motion.running)
    val ticks = rig.motion.ticks
    held.close()
    // At once, before time moves.
    assertEquals(0, rig.motion.subscribers)
    assertFalse(rig.motion.running)
    assertTrue(rig.jobs.isEmpty(), "no ticker job: ${rig.jobs}")
    rig.scope.advanceTimeBy(1000)
    rig.scope.advanceUntilIdle()
    assertEquals(ticks, rig.motion.ticks, "no phase write follows")
    assertTrue(rig.jobs.isEmpty())
  }

  @Test
  fun `a close and a new subscription in one turn leave one job`() {
    val rig = Rig()
    val a = rig.motion.subscribe()
    rig.scope.runCurrent()
    a.close()
    val b = rig.motion.subscribe()
    rig.scope.runCurrent()
    assertEquals(1, rig.jobs.size)
    assertTrue(rig.motion.running)
    b.close()
    assertTrue(rig.jobs.isEmpty())
  }

  @Test
  fun `a listener closed during a tick is not called again`() {
    val rig = Rig()
    var first = 0
    var second = 0
    lateinit var secondHold: Subscription
    rig.motion.onTick { first++; secondHold.close() }
    secondHold = rig.motion.onTick { second++ }
    rig.scope.runCurrent()
    rig.scope.advanceTimeBy(200)
    assertTrue(first >= 4, "the first listener ran each tick: $first")
    assertEquals(0, second)
    assertEquals(1, rig.motion.subscribers, "the second hold was closed")
  }

  @Test
  fun `it starts with the first subscriber and waits for one tick for twenty`() {
    val rig = Rig()
    assertFalse(rig.motion.running)
    rig.scope.runCurrent()
    assertEquals(0L, rig.motion.ticks)
    val holds = List(20) { rig.motion.subscribe() }
    rig.scope.runCurrent()
    assertEquals(20, rig.motion.subscribers)
    assertEquals(1, rig.jobs.size)
    holds.forEach { it.close() }
    assertFalse(rig.motion.running)
  }

  @Test
  fun `a subscription closed twice counts once`() {
    val rig = Rig()
    val a = rig.motion.subscribe()
    rig.motion.subscribe()
    a.close()
    a.close()
    assertEquals(1, rig.motion.subscribers)
    assertTrue(rig.motion.running)
  }

  @Test
  fun `a ring gets a tick for each of its 16 steps, and none between`() {
    val rig = Rig()
    val angles = ArrayList<Float>()
    rig.motion.onTick { angles += spinAngle(rig.motion.phaseMs.value) }
    rig.scope.advanceTimeBy(2001)
    assertEquals(33, angles.size)
    assertTrue(angles.zipWithNext().all { (a, b) -> a != b }, "each tick is a new angle: $angles")
  }

  @Test
  fun `dots alone get a tick for each step of their ease, and none while the pulse holds`() {
    val rig = Rig()
    rig.motion.subscribe(MarkMotion.Pulse)
    rig.motion.subscribe(MarkMotion.Pulse)
    rig.scope.runCurrent()
    val at = ArrayList<Long>()
    var seen = rig.motion.ticks
    repeat(4000) {
      rig.scope.advanceTimeBy(1)
      rig.scope.runCurrent()
      if (rig.motion.ticks != seen) { seen = rig.motion.ticks; at += rig.scope.testScheduler.currentTime }
    }
    assertEquals(listOf(964L, 1037, 1200, 1764, 1837, 2000).let { one -> one + one.map { it + 2000 } }, at)
  }

  @Test
  fun `a ring among dots does not wait for their next step, and when it goes the dots tick alone again`() {
    val rig = Rig()
    val dot = rig.motion.subscribe(MarkMotion.Pulse)
    rig.scope.runCurrent()
    rig.scope.advanceTimeBy(10)
    val before = rig.motion.ticks
    val ring = rig.motion.subscribe(MarkMotion.Spin)
    rig.scope.advanceTimeBy(500)
    assertTrue(rig.motion.ticks - before in 8..9, "${rig.motion.ticks - before}")
    assertEquals(1, rig.jobs.size, "one tick is waited for")
    ring.close()
    val alone = rig.motion.ticks
    assertEquals(1, rig.jobs.size)
    rig.scope.advanceTimeBy(963 - rig.scope.testScheduler.currentTime)
    assertEquals(alone, rig.motion.ticks, "no tick of the ring is left, and the pulse holds until 964")
    rig.scope.advanceTimeBy(2)
    assertEquals(alone + 1, rig.motion.ticks)
    dot.close()
    assertFalse(rig.motion.running)
    assertTrue(rig.jobs.isEmpty())
  }

  @Test
  fun `two readers see one phase`() {
    val rig = Rig()
    val one = rig.motion.phaseMs
    rig.motion.subscribe()
    rig.motion.subscribe()
    val two = rig.motion.phaseMs
    rig.scope.runCurrent()
    val seen = ArrayList<Long>()
    repeat(5) {
      rig.scope.advanceTimeBy(100)
      assertEquals(one.value, two.value)
      seen += one.value
    }
    assertEquals(seen.sorted(), seen, "the phase moves on: $seen")
    assertTrue(seen.last() in 437L..500L, "$seen")
  }

  @Test
  fun `the phase goes on after a stop, so no mark jumps`() {
    val rig = Rig()
    val a = rig.motion.subscribe()
    rig.scope.runCurrent()
    rig.scope.advanceTimeBy(400)
    val stopped = rig.motion.phaseMs.value
    a.close()
    rig.scope.advanceTimeBy(5000)
    rig.motion.subscribe()
    rig.scope.runCurrent()
    Snapshot.sendApplyNotifications()
    assertEquals(stopped, rig.motion.phaseMs.value, "it starts where it stopped")
    rig.scope.advanceTimeBy(100)
    assertTrue(rig.motion.phaseMs.value in stopped + 62..stopped + 100, "${rig.motion.phaseMs.value}")
  }

  @Test
  fun `a Swing listener is called each tick and stops being called when closed`() {
    val rig = Rig()
    var calls = 0
    val held = rig.motion.onTick { calls++ }
    assertEquals(1, rig.motion.subscribers)
    rig.scope.runCurrent()
    rig.scope.advanceTimeBy(330)
    assertTrue(calls in 5..6, "$calls")
    held.close()
    val after = calls
    rig.scope.advanceTimeBy(330)
    assertEquals(after, calls)
    assertFalse(rig.motion.running)
  }

  @Test
  fun `subscribing, listening, closing and reading off the owner's thread are refused, and the count holds`() {
    val scope = TestScope()
    var owner = true
    val motion = LiveMotion(CoroutineTickTimer(scope.backgroundScope), { 0 }, checkThread = { check(owner) { "not the UI thread" } })
    val held = motion.subscribe()
    owner = false
    assertTrue(runCatching { motion.subscribe() }.isFailure)
    assertTrue(runCatching { motion.onTick {} }.isFailure)
    assertTrue(runCatching { held.close() }.isFailure)
    assertTrue(runCatching { motion.subscribers }.isFailure)
    assertTrue(runCatching { motion.running }.isFailure)
    owner = true
    assertEquals(1, motion.subscribers)
    held.close()
    assertEquals(0, motion.subscribers)
  }

  @Test
  fun `Codex on dbfd1736771d - a listener that fails is told and the ticker and the other listeners go on`() {
    val scope = TestScope(StandardTestDispatcher())
    val failures = ArrayList<Throwable>()
    val motion = LiveMotion(CoroutineTickTimer(scope.backgroundScope), { scope.testScheduler.currentTime }, report = { failures += it })
    var calls = 0
    motion.onTick { error("broken") }
    motion.onTick { calls++ }
    scope.runCurrent()
    scope.advanceTimeBy(330)
    assertTrue(motion.running)
    assertTrue(calls in 5..6, "$calls")
    assertEquals(1, failures.size, "told once, not each tick")
  }

  @Test
  fun `a timer that comes early draws nothing and waits for the rest`() {
    var now = 0L
    val asked = ArrayList<Pair<Long, () -> Unit>>()
    val motion = LiveMotion({ ms, tick -> asked += ms to tick; AutoCloseable {} }, { now })
    motion.subscribe()
    asked.last().second()
    assertEquals(1L, motion.ticks)
    assertEquals(63L, asked.last().first)
    now = 60
    asked.last().second()
    assertEquals(1L, motion.ticks, "the ring looks as before")
    assertEquals(3L, asked.last().first)
    now = 63
    asked.last().second()
    assertEquals(2L, motion.ticks)
  }

  @Test
  fun `Codex on fd9f39cbf0b9 - a cancelled listener does not stop the other marks`() {
    var next: () -> Unit = {}
    var now = 0L
    val motion = LiveMotion({ _, tick -> next = tick; AutoCloseable {} }, { now })
    motion.subscribe()
    motion.onTick { throw kotlinx.coroutines.CancellationException("ended") }
    var others = 0
    motion.onTick { others++ }
    assertTrue(runCatching { next() }.isFailure, "the cancellation goes on up")
    assertEquals(1, others, "after the listeners behind it")
    assertTrue(motion.running)
    now = 63
    runCatching { next() }
    assertEquals(2L, motion.ticks)
  }

  @Test
  fun `Codex on fd9f39cbf0b9 - when its owner ends the ticker waits for nothing more, though marks still hold it`() {
    val rig = Rig()
    val held = rig.motion.subscribe()
    rig.motion.subscribe(MarkMotion.Pulse)
    rig.scope.advanceTimeBy(100)
    val ticks = rig.motion.ticks
    rig.motion.close()
    assertFalse(rig.motion.running)
    assertTrue(rig.jobs.isEmpty(), "at once")
    rig.scope.advanceTimeBy(1_000)
    assertEquals(ticks, rig.motion.ticks)
    assertFalse(rig.motion.running)
    held.close()
    rig.motion.subscribe()
    rig.scope.advanceTimeBy(1_000)
    assertEquals(ticks, rig.motion.ticks, "nor does a new mark start it")
    assertTrue(rig.jobs.isEmpty())
  }

  @Test
  fun `Codex on 0959525af379 - a step of the dots that came after the ring's last tick is drawn when the ring goes`() {
    val rig = Rig()
    rig.motion.subscribe(MarkMotion.Pulse)
    val ring = rig.motion.subscribe(MarkMotion.Spin)
    // The ring's last tick is at 1188, and the dots are at their low from 1200.
    rig.scope.advanceTimeBy(1_210)
    assertTrue(pulseShown(rig.motion.phaseMs.value) > KitMotion.PULSE_LOW)
    ring.close()
    rig.scope.runCurrent()
    assertEquals(KitMotion.PULSE_LOW, pulseShown(rig.motion.phaseMs.value), 0.0001f)
    val ticks = rig.motion.ticks
    rig.scope.advanceTimeBy(500)
    assertEquals(ticks, rig.motion.ticks, "and then it holds")
  }

  @Test
  fun `Codex on the whole of 74 - a close on another thread while a tick is set up leaves no timer behind`() {
    var open = 0
    var close: () -> Unit = {}
    val timer = TickTimer { _, _ ->
      open++
      // The owner ends here: the timer runs, and the ticker does not hold it yet.
      close()
      AutoCloseable { open-- }
    }
    val motion = LiveMotion(timer, { 0 })
    close = { motion.close() }
    motion.subscribe()
    assertEquals(0, open)
    assertFalse(motion.running)
  }

  @Test
  fun `Codex on the whole of 74 - whenever another thread closes it, no timer is left`() {
    repeat(3_000) {
      val open = java.util.concurrent.atomic.AtomicInteger()
      val motion = LiveMotion({ _, _ ->
        open.incrementAndGet()
        AutoCloseable { open.decrementAndGet() }
      }, { 0 })
      val go = java.util.concurrent.CyclicBarrier(2)
      val other = kotlin.concurrent.thread { go.await(); motion.close() }
      go.await()
      motion.subscribe()
      other.join()
      assertEquals(0, open.get(), "round $it")
    }
  }
}
