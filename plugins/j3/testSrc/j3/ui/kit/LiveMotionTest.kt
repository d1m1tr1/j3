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
    var second = 0
    lateinit var secondHold: Subscription
    rig.motion.onTick { secondHold.close() }
    secondHold = rig.motion.onTick { second++ }
    rig.scope.runCurrent()
    rig.scope.advanceTimeBy(200)
    assertEquals(0, second)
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
    rig.motion.subscribe()
    rig.motion.subscribe()
    rig.scope.runCurrent()
    rig.scope.advanceTimeBy(500)
    val phase = rig.motion.phaseMs
    assertEquals(phase.value, rig.motion.phaseMs.value)
    assertTrue(phase.value in 462L..500L, "${phase.value}")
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
  fun `subscribing off the owner's thread is refused`() {
    val scope = TestScope()
    val motion = LiveMotion(scope.backgroundScope, { 0 }, checkThread = { error("not the UI thread") })
    val refused = runCatching { motion.subscribe() }
    assertTrue(refused.isFailure)
    assertEquals(0, motion.subscribers)
  }
}
