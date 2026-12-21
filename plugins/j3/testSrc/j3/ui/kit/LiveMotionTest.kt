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
    val motion = LiveMotion(scope.backgroundScope, { scope.testScheduler.currentTime })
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
  fun `the scope cancelled ends the ticker`() {
    val rig = Rig()
    rig.motion.subscribe()
    rig.scope.runCurrent()
    rig.scope.backgroundScope.cancel()
    rig.scope.runCurrent()
    assertFalse(rig.motion.running)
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
    assertTrue(first >= 6, "the first listener ran each tick: $first")
    assertEquals(0, second)
    assertEquals(1, rig.motion.subscribers, "the second hold was closed")
  }

  @Test
  fun `it starts with the first subscriber and runs one coroutine for twenty`() {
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
  fun `a tick comes every 33 ms, not every frame`() {
    val rig = Rig()
    rig.motion.subscribe()
    rig.scope.runCurrent()
    val start = rig.motion.ticks
    rig.scope.advanceTimeBy(1000)
    val ticks = rig.motion.ticks - start
    assertTrue(ticks in 29..31, "$ticks")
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
    assertTrue(seen.last() in 462L..500L, "$seen")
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
    assertTrue(rig.motion.phaseMs.value in stopped + 66..stopped + 100, "${rig.motion.phaseMs.value}")
  }

  @Test
  fun `a Swing listener is called each tick and stops being called when closed`() {
    val rig = Rig()
    var calls = 0
    val held = rig.motion.onTick { calls++ }
    assertEquals(1, rig.motion.subscribers)
    rig.scope.runCurrent()
    rig.scope.advanceTimeBy(330)
    assertTrue(calls in 10..11, "$calls")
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
    val motion = LiveMotion(scope.backgroundScope, { 0 }, checkThread = { check(owner) { "not the UI thread" } })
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
    val motion = LiveMotion(scope.backgroundScope, { scope.testScheduler.currentTime }, report = { failures += it })
    var calls = 0
    motion.onTick { error("broken") }
    motion.onTick { calls++ }
    scope.runCurrent()
    scope.advanceTimeBy(330)
    assertTrue(motion.running)
    assertTrue(calls in 10..11, "$calls")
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
}
