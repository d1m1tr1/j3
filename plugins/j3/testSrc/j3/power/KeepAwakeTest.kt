package j3.power

import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.talk.ThreadWait
import j3.talk.WaitKind
import j3.talk.WaitOutcome
import j3.threads.J3Thread
import j3.threads.LiveCounts
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** When the computer is kept awake (#132). The system is a stand-in: nothing here holds a lock of this computer. */
class KeepAwakeTest {
  private val idle = J3Thread("t", "Work", "/p", "claude", null, sessionId = null, createdAt = 0, updatedAt = 0, permissionMode = PermissionMode.SUPERVISED)
  private val wait = ThreadWait("w", WaitKind.RUN, "1", "a/b", "1", 0, 100)

  @Test
  fun `a turn, work in the background and a wait for GitHub are work`() {
    for (thread in listOf(idle.copy(state = ThreadState.WORKING), idle.copy(live = LiveCounts(commands = 1)), idle.copy(live = LiveCounts(subagents = 2)), idle.copy(waits = listOf(wait)))) assertTrue(worksNow(thread), "$thread")
    // It waits for the user, and what it started goes on.
    assertTrue(worksNow(idle.copy(state = ThreadState.WAITING, live = LiveCounts(commands = 1))))
  }

  @Test
  fun `a thread that waits for the user, for a limit or for a later time is no work`() {
    for (thread in listOf(
      idle, idle.copy(state = ThreadState.WAITING), idle.copy(state = ThreadState.WAITING, question = true), idle.copy(state = ThreadState.SETTLED),
      idle.copy(outcome = TurnOutcome.FAILED), idle.copy(outcome = TurnOutcome.STOPPED), idle.copy(outcome = TurnOutcome.LIMITED, limitedUntil = 9, continueAt = 9), idle.copy(continueWaiting = true),
      idle.copy(waits = listOf(wait.copy(outcome = WaitOutcome.PASSED, endedAt = 5))),
    )) assertFalse(worksNow(thread), "$thread")
  }

  private class Lock(@Volatile var can: Boolean = true) : AwakeLock {
    @Volatile var held = false
    val calls = CopyOnWriteArrayList<String>()
    override fun take(): Boolean { calls += "take"; held = can; return can }
    override fun release() { calls += "release"; held = false }
  }

  private class Place(scope: CoroutineScope, val lock: Lock = Lock(), afterMs: Long = 150, againMs: Long = 60_000) {
    val on = MutableStateFlow(true)
    val works = MutableStateFlow(false)
    val awake = KeepAwake(scope, on, works, lock, afterMs, againMs)
    suspend fun until(what: String, condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(2) }.also { check(condition()) { what } }
    /** The look at the start is over: the system was asked once, and nothing is held. */
    suspend fun looked() = until("looked") { lock.calls.toList() == listOf("release", "take", "release") }
  }

  @Test
  fun `it is held while something works and a while after it`() = agentTest { scope ->
    val place = Place(scope)
    place.looked()
    place.works.value = true
    place.until("held") { place.lock.held }
    val ended = System.nanoTime()
    place.works.value = false
    place.until("let go") { !place.lock.held }
    assertTrue((System.nanoTime() - ended) / 1_000_000 >= 140)
    assertEquals(60_000, AWAKE_AFTER_MS)
  }

  @Test
  fun `work that begins again in that while keeps it, with no moment without`() = agentTest { scope ->
    val place = Place(scope)
    place.looked()
    place.works.value = true
    place.until("held") { place.lock.held }
    place.works.value = false
    delay(50)
    place.works.value = true
    delay(300)
    assertTrue(place.lock.held)
    assertEquals(1, place.lock.calls.drop(1).count { it == "release" }, "${place.lock.calls}")
  }

  @Test
  fun `the switch lets go at once, and takes it again for work that still runs`() = agentTest { scope ->
    val place = Place(scope, afterMs = 60_000)
    place.looked()
    place.works.value = true
    place.until("held") { place.lock.held }
    place.on.value = false
    place.until("let go") { !place.lock.held }
    place.on.value = true
    place.until("held again") { place.lock.held }
    assertFalse(place.awake.cannot.value)
  }

  @Test
  fun `a system that cannot is asked once at the start, and once when the switch is turned on`() = agentTest { scope ->
    val place = Place(scope, Lock(can = false))
    place.until("said") { place.awake.cannot.value }
    repeat(3) { place.works.value = it % 2 == 0; delay(30) }
    assertEquals(1, place.lock.calls.count { it == "take" })
    place.on.value = false
    place.until("not said while it is off") { !place.awake.cannot.value }
    place.on.value = true
    place.until("said again") { place.awake.cannot.value }
    assertEquals(2, place.lock.calls.count { it == "take" })
  }

  @Test
  fun `during long work it is looked at again, as a sleep that the user chose can end it`() = agentTest { scope ->
    val place = Place(scope, againMs = 30)
    place.looked()
    place.works.value = true
    place.until("again") { place.lock.calls.count { it == "take" } >= 4 }
    // The system says no now: that is said, and it is left alone.
    place.lock.can = false
    place.until("said") { place.awake.cannot.value }
    val asked = place.lock.calls.count { it == "take" }
    delay(120)
    assertEquals(asked, place.lock.calls.count { it == "take" })
  }

  @Test
  fun `it is let go when j3 ends`() = agentTest { scope ->
    val own = CoroutineScope(scope.coroutineContext + kotlinx.coroutines.Job())
    val place = Place(own)
    place.looked()
    place.works.value = true
    place.until("held") { place.lock.held }
    own.cancel()
    place.until("let go") { !place.lock.held }
  }

  @Test
  fun `the commands of projects are counted until each has ended`() {
    val runs = ProjectRuns()
    val first = runs.began()
    val second = runs.began()
    assertEquals(2, runs.count.value)
    first()
    first()
    assertEquals(1, runs.count.value)
    second()
    assertEquals(0, runs.count.value)
  }

  @Test
  fun `a command that was typed into a shell has ended when the shell is quiet twice`() = kotlinx.coroutines.runBlocking {
    suspend fun asked(vararg busy: Boolean): Int {
      var at = 0
      awaitQuietShell(beginMs = 3, stepMs = 1) { busy.getOrElse(at++) { false } }
      return at
    }
    assertEquals(5, asked(false, true, true, false, false))
    // Between two steps of one line the shell has nothing for a moment.
    assertEquals(5, asked(true, false, true, false, false, false))
    // One that ended before anybody looked.
    assertEquals(4, asked())
  }
}
