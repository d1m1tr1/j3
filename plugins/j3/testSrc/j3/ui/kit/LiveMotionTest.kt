package j3.ui.kit

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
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
    assertEquals(listOf(900L, 1000, 1100, 1200, 1700, 1800, 1900, 2000).let { one -> one + one.map { it + 2000 } }, at)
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
    rig.scope.advanceTimeBy(63)
    val alone = rig.motion.ticks
    rig.scope.advanceTimeBy(300)
    assertEquals(alone, rig.motion.ticks, "the pulse holds until 900")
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
  fun `Codex on 6392f87e40d8 - a ticker whose job ended is started again by the next hold, as one job`() {
    val rig = Rig()
    // A listener's cancellation ends the ticker's job, not its scope.
    val ending = rig.motion.onTick { throw kotlinx.coroutines.CancellationException("ended") }
    rig.scope.runCurrent()
    assertFalse(rig.motion.running)
    ending.close()
    rig.motion.subscribe()
    rig.scope.runCurrent()
    assertTrue(rig.motion.running)
    assertEquals(1, rig.jobs.size)
    val before = rig.motion.phaseMs.value
    rig.scope.advanceTimeBy(100)
    assertTrue(rig.motion.phaseMs.value > before)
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
}
