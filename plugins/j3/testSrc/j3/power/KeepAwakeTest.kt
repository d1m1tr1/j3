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

  private fun worksNow(thread: J3Thread): Boolean = awakeUntil(listOf(thread), emptyList()) { listOf(1) } != null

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

  private val hour = 3_600_000L
  private val server = idle.copy(id = "s", live = LiveCounts(commands = 1, since = 1 * hour))
  private fun until(vararg threads: J3Thread, runs: List<Long> = emptyList(), starts: List<Long> = listOf(1 * hour)) = awakeUntil(threads.toList(), runs) { starts }

  @Test
  fun `commands alone hold for two hours after the newest start of one or the end of a turn`() {
    assertEquals(2 * hour, AWAKE_COMMANDS_MS)
    assertEquals(3 * hour, until(server))
    assertEquals(6 * hour, until(server, starts = listOf(1 * hour, 4 * hour)))
    // The end of a turn counts, of this thread or of another, also when a command still held the Done of the reply.
    assertEquals(7 * hour, until(server.copy(finishedAt = 5 * hour)))
    assertEquals(7 * hour, until(server.copy(turnFinishedAt = 5 * hour)))
    assertEquals(7 * hour, until(server, idle.copy(finishedAt = 5 * hour)))
    // One of a project is a command as well.
    assertEquals(5 * hour, until(runs = listOf(3 * hour, 2 * hour)))
    assertEquals(5 * hour, until(server, runs = listOf(3 * hour)))
    assertEquals(3 * hour, until(server.copy(state = ThreadState.WAITING)))
  }

  @Test
  fun `a turn, a subagent and a wait beside a command have no such end, and no work holds nothing`() {
    for (other in listOf(idle.copy(state = ThreadState.WORKING), idle.copy(live = LiveCounts(subagents = 1)), idle.copy(waits = listOf(wait)))) {
      assertEquals(AWAKE_OPEN, until(server, other), "$other")
      assertEquals(AWAKE_OPEN, until(other, runs = listOf(1 * hour)), "$other")
    }
    assertEquals(null, until(idle.copy(finishedAt = 5 * hour)))
  }

  @Test
  fun `the lock is let go at that time with the command still there, and new work takes it again`() = agentTest { scope ->
    val place = Place(scope, afterMs = 60_000, againMs = 10)
    place.looked()
    place.works.value = place.clock + AWAKE_COMMANDS_MS
    place.until("held") { place.lock.held }
    place.clock += AWAKE_COMMANDS_MS - 1
    delay(100)
    assertTrue(place.lock.held)
    place.clock += 1
    place.until("let go, with no while after it") { !place.lock.held }
    delay(60)
    assertFalse(place.lock.held)
    // A turn begins, and its end gives the command two hours more.
    place.works.value = AWAKE_OPEN
    place.until("held again") { place.lock.held }
    place.works.value = place.clock + AWAKE_COMMANDS_MS
    delay(60)
    assertTrue(place.lock.held)
  }

  @Test
  fun `work that ends beside an old command is followed by the while, and an old command alone takes nothing`() = agentTest { scope ->
    val place = Place(scope, againMs = 10)
    place.looked()
    place.works.value = place.clock - 1
    delay(60)
    assertFalse(place.lock.held)
    place.works.value = AWAKE_OPEN
    place.until("held") { place.lock.held }
    val ended = System.nanoTime()
    place.works.value = place.clock - 1
    place.until("let go") { !place.lock.held }
    assertTrue((System.nanoTime() - ended) / 1_000_000 >= 140)
  }

  private class Lock(@Volatile var can: Boolean = true) : AwakeLock {
    @Volatile var held = false
    val calls = CopyOnWriteArrayList<String>()
    override fun take(): Boolean { calls += "take"; held = can; return can }
    override fun release() { calls += "release"; held = false }
  }

  private class Place(scope: CoroutineScope, val lock: Lock = Lock(), afterMs: Long = 150, againMs: Long = 60_000) {
    @Volatile var clock = 1_000_000L
    val on = MutableStateFlow(true)
    val works = MutableStateFlow<Long?>(null)
    val awake = KeepAwake(scope, on, works, lock, afterMs, againMs) { clock }
    suspend fun until(what: String, condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(2) }.also { check(condition()) { what } }
    /** The look at the start is over: the system was asked once, and nothing is held. */
    suspend fun looked() = until("looked") { lock.calls.toList() == listOf("release", "take", "release") }
  }

  @Test
  fun `it is held while something works and a while after it`() = agentTest { scope ->
    val place = Place(scope)
    place.looked()
    place.works.value = AWAKE_OPEN
    place.until("held") { place.lock.held }
    val ended = System.nanoTime()
    place.works.value = null
    place.until("let go") { !place.lock.held }
    assertTrue((System.nanoTime() - ended) / 1_000_000 >= 140)
    assertEquals(60_000, AWAKE_AFTER_MS)
  }

  @Test
  fun `work that begins again in that while keeps it, with no moment without`() = agentTest { scope ->
    val place = Place(scope)
    place.looked()
    place.works.value = AWAKE_OPEN
    place.until("held") { place.lock.held }
    place.works.value = null
    delay(50)
    place.works.value = AWAKE_OPEN
    delay(300)
    assertTrue(place.lock.held)
    assertEquals(1, place.lock.calls.drop(1).count { it == "release" }, "${place.lock.calls}")
  }

  @Test
  fun `the switch lets go at once, and takes it again for work that still runs`() = agentTest { scope ->
    val place = Place(scope, afterMs = 60_000)
    place.looked()
    place.works.value = AWAKE_OPEN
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
    repeat(3) { place.works.value = if (it % 2 == 0) AWAKE_OPEN else null; delay(30) }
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
    place.works.value = AWAKE_OPEN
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
    place.works.value = AWAKE_OPEN
    place.until("held") { place.lock.held }
    own.cancel()
    place.until("let go") { !place.lock.held }
  }

  @Test
  fun `the commands of projects are counted until each has ended`() {
    var clock = 5L
    val runs = ProjectRuns { clock }
    val first = runs.began()
    val same = runs.began()
    clock = 9
    val second = runs.began()
    assertEquals(listOf(5L, 5L, 9L), runs.starts.value)
    first()
    first()
    assertEquals(listOf(5L, 9L), runs.starts.value)
    same()
    second()
    assertEquals(emptyList<Long>(), runs.starts.value)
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

  /** What the terminal starts a shell as: a process of its own kind, which knows its number and gives no handle. */
  private open class TerminalProcess : Process() {
    override fun getOutputStream() = java.io.OutputStream.nullOutputStream()
    override fun getInputStream() = java.io.InputStream.nullInputStream()
    override fun getErrorStream() = java.io.InputStream.nullInputStream()
    override fun waitFor() = 0
    override fun exitValue() = 0
    override fun destroy() {}
  }

  @Test
  fun `the shell of a terminal is found by its number`() {
    val here = ProcessHandle.current().pid()
    val shell = object : TerminalProcess() {
      override fun pid() = here
    }
    org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException::class.java) { shell.toHandle() }
    assertEquals(here, shellHandle(shell)?.pid())
    // One that does not know its number either: nothing is asked, and nothing is thrown.
    assertEquals(null, shellHandle(TerminalProcess()))
    assertEquals(null, shellHandle(null))
  }
}
