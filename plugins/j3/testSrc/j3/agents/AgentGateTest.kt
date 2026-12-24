package j3.agents

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** The gate of each agent (#90, Task 8). Nothing here hopes for a time: each step is told that the one before it was reached. */
class AgentGateTest {
  private val updating = Changing(ProgramChange.UPDATE, UpdatePhase.RUNNING)

  private suspend fun AgentGate.closes(agentId: String = "claude", change: ProgramChange = ProgramChange.UPDATE): AgentGate.UpdateHold =
    (begin(change, agentId) as Begun.Yes).hold

  @Test
  fun `a change that waits for a check is about to happen, though it did not begin`() = agentTest { scope ->
    val gate = AgentGate()
    val ends = CompletableDeferred<Unit>()
    val runs = CompletableDeferred<Unit>()
    scope.launch { gate.check("claude") { runs.complete(Unit); try { ends.await() } finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { ends.await() } } } }
    runs.await()
    assertEquals(emptySet<String>(), gate.aboutToChange())
    val begins = scope.async { gate.begin(ProgramChange.UPDATE, "claude") }
    kotlinx.coroutines.withTimeout(5_000) { while (gate.aboutToChange() != setOf("claude")) delay(5) }
    assertTrue(gate.changing.value.isEmpty())
    ends.complete(Unit)
    (begins.await() as Begun.Yes).hold.end()
    assertEquals(emptySet<String>(), gate.aboutToChange())
  }

  @Test
  fun `a change does not begin while a turn or a one-off request holds the gate, and begins after it`() = agentTest {
    for (use in GateUse.entries) {
      val gate = AgentGate()
      val pass = gate.enter("claude", use)!!
      assertEquals(if (use == GateUse.TURN) GateHeld(turns = 1) else GateHeld(oneOffs = 1), gate.held("claude"))
      assertEquals(Begun.Held, gate.begin(ProgramChange.UPDATE, "claude"))
      pass.leave(null)
      pass.leave(null)
      assertEquals(GateHeld(), gate.held("claude"))
      gate.closes().end()
    }
  }

  @Test
  fun `threads that work hold a change back, and it is asked with the gate closed`() = agentTest {
    val gate = AgentGate()
    assertEquals(Begun.Held, gate.begin(ProgramChange.UPDATE, "claude") { 1 })
    // Not under the lock of the gate: what is asked can ask the gate itself.
    assertEquals(Begun.Held, gate.begin(ProgramChange.UPDATE, "claude") { gate.held("claude"); 2 })
    assertTrue(gate.changing.value.isEmpty())
    // A change that did not begin holds nobody.
    assertNotNull(gate.enter("claude", GateUse.TURN))
  }

  @Test
  fun `a turn waits for a change and is told once what it waits for`() = agentTest {
    val gate = AgentGate()
    val hold = gate.closes()
    val told = CopyOnWriteArrayList<Changing>()
    val waits = CompletableDeferred<Unit>()
    val pass = async { gate.enter("claude", GateUse.TURN, { told += it; waits.complete(Unit) }) }
    waits.await()
    assertFalse(pass.isCompleted)
    hold.unseen()
    withTimeout(5_000) { while (told.size < 2) delay(5) }
    hold.seen()
    hold.end()
    assertNotNull(pass.await())
    assertEquals(listOf(updating, updating.copy(phase = UpdatePhase.UNSEEN)), told.toList())
    assertTrue(gate.changing.value.isEmpty())
  }

  @Test
  fun `the wait ends with a stop and holds nothing`() = agentTest {
    val gate = AgentGate()
    val hold = gate.closes()
    val waits = CompletableDeferred<Unit>()
    var stop = false
    val pass = async { gate.enter("claude", GateUse.TURN, { waits.complete(Unit) }) { stop } }
    waits.await()
    stop = true
    assertNull(pass.await())
    hold.end()
    gate.closes().end()
  }

  @Test
  fun `two agents do not wait for each other, and one gate takes one change`() = agentTest {
    val gate = AgentGate()
    val hold = gate.closes()
    assertEquals(Begun.Held, gate.begin(ProgramChange.INSTALL, "claude"))
    assertNotNull(gate.enter("codex", GateUse.TURN))
    val other = gate.closes("gemini", ProgramChange.INSTALL)
    assertEquals(setOf("claude", "gemini"), gate.changing.value.keys)
    assertEquals(ProgramChange.INSTALL, gate.changing.value["gemini"]?.change)
    hold.end()
    // A word of a change that is over does nothing to the next one.
    val next = gate.closes()
    hold.unseen()
    hold.end()
    assertEquals(updating, gate.changing.value["claude"])
    next.end()
    other.end()
  }

  @Test
  fun `a change cancels a check, waits for the end of its process, and the check runs again`() = agentTest { scope ->
    val gate = AgentGate()
    val runs = AtomicInteger()
    val ended = CompletableFuture<AgentEnd>()
    val started = CompletableDeferred<Unit>()
    val check = scope.async {
      gate.check("claude") { track ->
        if (runs.incrementAndGet() > 1) return@check "again"
        track(ended)
        started.complete(Unit)
        awaitCancellation()
      }
    }
    started.await()
    val begun = scope.async { gate.begin(ProgramChange.UPDATE, "claude") }
    // The check is over by now, and its process is not.
    delay(200)
    assertFalse(begun.isCompleted)
    assertEquals(1, runs.get())
    ended.complete(AgentEnd())
    val hold = (begun.await() as Begun.Yes).hold
    delay(100)
    assertEquals(1, runs.get(), "it waits for the change")
    hold.end()
    assertEquals("again", check.await())
  }

  @Test
  fun `no change begins while the process of a check has not ended`() = agentTest { scope ->
    val gate = AgentGate(checkEndMs = 200)
    val ended = CompletableFuture<AgentEnd>()
    // It took its answer and went on, as a check of the models does after five seconds.
    assertEquals("answer", gate.check("claude") { track -> track(ended); "answer" })
    assertEquals(Begun.Busy, gate.begin(ProgramChange.UPDATE, "claude"))
    assertTrue(gate.changing.value.isEmpty())
    assertFalse(ended.isCancelled, "the wait leaves the process of others alone")
    ended.complete(AgentEnd())
    gate.closes().end()
    // One that does not end when it is cancelled.
    val started = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val runs = AtomicInteger()
    val slow = scope.async { gate.check("claude") { if (runs.incrementAndGet() == 1) withContext(NonCancellable) { started.complete(Unit); release.await() }; runs.get() } }
    started.await()
    assertEquals(Begun.Busy, gate.begin(ProgramChange.UPDATE, "claude"))
    release.complete(Unit)
    // It was cut off for a change that did not begin: it runs again.
    assertEquals(2, slow.await())
  }

  @Test
  fun `an end that is not certain holds back one change and not each after it`() = agentTest {
    val gate = AgentGate(checkEndMs = 200)
    gate.check("claude") { track -> track(CompletableFuture.completedFuture(AgentEnd(unsure = true))) }
    assertEquals(Begun.Busy, gate.begin(ProgramChange.UPDATE, "claude"))
    gate.closes().end()
    // The end of a process that failed to tell.
    gate.check("claude") { track -> track(CompletableFuture<AgentEnd>().also { it.completeExceptionally(IllegalStateException()) }) }
    assertEquals(Begun.Busy, gate.begin(ProgramChange.UPDATE, "claude"))
    gate.closes().end()
  }

  @Test
  fun `a one-off request holds the gate until its process has ended`() = agentTest {
    val gate = AgentGate()
    val process = CompletableFuture<AgentEnd>()
    val pass = gate.enter("claude", GateUse.ONE_OFF)!!
    pass.leave(process)
    pass.leave(null)
    assertEquals(GateHeld(oneOffs = 1), gate.held("claude"))
    assertEquals(Begun.Held, gate.begin(ProgramChange.UPDATE, "claude"))
    process.complete(AgentEnd())
    assertEquals(GateHeld(), gate.held("claude"))
    gate.closes().end()
  }

  @Test
  fun `the owner of a change reads under its own hold, while another check waits`() = agentTest { scope ->
    val gate = AgentGate()
    val hold = gate.closes()
    val order = CopyOnWriteArrayList<String>()
    val other = scope.launch(start = CoroutineStart.UNDISPATCHED) { gate.check("claude") { order += "other" } }
    assertEquals("2.1.357", withTimeout(5_000) { hold.read { gate.check("claude") { order += "owner"; "2.1.357" } } })
    assertEquals(listOf("owner"), order.toList())
    hold.end()
    other.join()
    assertEquals(listOf("owner", "other"), order.toList())
    // Its hold is over: it is a check as each other.
    val second = gate.closes()
    val late = scope.launch(start = CoroutineStart.UNDISPATCHED) { hold.read { gate.check("claude") { order += "late" } } }
    yield()
    assertEquals(2, order.size)
    second.end()
    late.join()
  }

  @Test
  fun `a process that the owner of a change left running is told, and holds the next change back`() = agentTest {
    val gate = AgentGate(checkEndMs = 200)
    val hold = gate.closes()
    val left = CompletableFuture<AgentEnd>()
    hold.read { gate.check("claude") { trackEnd(CompletableFuture.completedFuture(AgentEnd())) } }
    assertTrue(hold.isQuiet())
    hold.read { gate.check("claude") { track -> track(left) } }
    assertFalse(hold.isQuiet())
    hold.end()
    assertEquals(Begun.Busy, gate.begin(ProgramChange.UPDATE, "claude"))
    left.complete(AgentEnd())
    gate.closes().end()
  }

  @Test
  fun `a check that is made once waits for no change, is cut off by one, and does not run again`() = agentTest { scope ->
    val gate = AgentGate()
    val hold = gate.closes()
    assertNull(gate.checkOnce("claude") { error("ran") })
    hold.end()
    assertEquals("done", gate.checkOnce("claude") { "done" })
    val runs = AtomicInteger()
    val began = CompletableDeferred<Unit>()
    val ended = CompletableFuture<AgentEnd>()
    val check = scope.async {
      gate.checkOnce<String>("claude") { track ->
        runs.incrementAndGet()
        track(ended)
        began.complete(Unit)
        awaitCancellation()
      }
    }
    began.await()
    // It holds nobody back, and Update is not dim for it.
    assertEquals(GateHeld(), gate.held("claude"))
    val change = scope.async { gate.closes() }
    assertNull(check.await())
    delay(50)
    assertFalse(change.isCompleted, "its process has not ended")
    ended.complete(AgentEnd())
    change.await().end()
    assertEquals(1, runs.get())
    // One that fails says so, and one whose caller is gone ends.
    assertEquals("no", runCatching { gate.checkOnce<String>("claude") { error("no") } }.exceptionOrNull()?.message)
  }

  @Test
  fun `a check whose caller is gone does not run again, and one that fails says so`() = agentTest { scope ->
    val gate = AgentGate()
    val hold = gate.closes()
    val waits = scope.launch(start = CoroutineStart.UNDISPATCHED) { gate.check("claude") { error("never") } }
    waits.cancelAndJoin()
    hold.end()
    val failure = runCatching { gate.check("claude") { throw java.io.IOException("the reason") } }.exceptionOrNull()
    assertEquals("the reason", failure?.message)
    gate.closes().end()
  }

  @Test
  fun `a process that a check started deep inside is waited for too`() = agentTest {
    val gate = AgentGate(checkEndMs = 200)
    val ended = CompletableFuture<AgentEnd>()
    gate.check("claude") { withContext(kotlinx.coroutines.Dispatchers.IO) { trackEnd(ended) } }
    assertEquals(Begun.Busy, gate.begin(ProgramChange.UPDATE, "claude"))
    ended.complete(AgentEnd())
    gate.closes().end()
    // Outside a check nobody asks.
    trackEnd(CompletableFuture())
    gate.closes().end()
  }

  @Test
  fun `an agent that the user added and that is one of the catalogue passes at that one's gate`() {
    try {
      AgentDefinitions.useCustom(listOf(j3.settings.CustomAgent("mine", "My agent", listOf("agy", "acp"))))
      assertEquals("antigravity", gateId("custom:mine"))
      assertEquals("claude", gateId("claude"))
      assertEquals("custom:unknown", gateId("custom:unknown"))
    }
    finally {
      AgentDefinitions.useCustom(emptyList())
    }
  }
}
