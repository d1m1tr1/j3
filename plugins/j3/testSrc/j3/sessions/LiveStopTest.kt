package j3.sessions

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class LiveStopTest {
  private val owner = Owner(1, "s-1")

  /** j3 10 under launchd 1; the agent 20; claude 21; the command's shell 30, its sleep 31 and the sleep's child 32; another command 60 of the agent. */
  private fun table() = FakeTable().apply {
    add(1, null, 0); add(10, 1, 100); add(20, 10, 200); add(21, 20, 210); add(30, 21, 300); add(31, 30, 301); add(32, 31, 302); add(60, 21, 600)
    dieOn = false
  }

  private class Harness(val scope: TestScope, val table: FakeTable, var state: LiveWorkState) {
    var agent = true
    var taken = true
    /** The owner whose agent is asked, as the session's reservation says. */
    var askedOwner: Owner = Owner(1, "s-1")
    val messages = ArrayList<String>()
    var extra: Set<ProcIdentity> = emptySet()
    var dropped: () -> Unit = {}
    /** The agent has a message at once, unless a test holds it back and calls [given]. */
    var holdsMessage = false
    var given: () -> Unit = {}
    val stop = LiveStop(
      scope, table, entries = { state.entries },
      reserve = { keys, id ->
        state.entries.filter { it.key in keys && it.state == LiveState.RUNNING && (agent || it.identity != null) }.onEach {
          state = apply(state, LiveSignal.StopAsked(it.key, it.owner, StopAttempt(id, StopStep.ASKED, asked = agent && it.owner == askedOwner), scope.testScheduler.currentTime))
        }
      },
      ask = { entries, given, dropped -> messages += stopMessageOf(entries); this.given = given; this.dropped = dropped; if (taken && !holdsMessage) given(); taken },
      agentAlive = { agent }, agentOf = { if (agent) table.id(20) else null },
      retained = { extra }, apply = { state = apply(state, it) },
      gone = { e -> state = apply(state, LiveSignal.ProcessGone(e.key, e.owner, e.identity, scope.testScheduler.currentTime, 0, 1)) },
      now = { scope.testScheduler.currentTime },
      reserveDirect = { keys, id ->
        state.entries.filter { it.key in keys && it.canStopDirectly }.onEach {
          state = apply(state, LiveSignal.StopAsked(it.key, it.owner, StopAttempt(id, StopStep.ASKED, asked = false, closes = true), scope.testScheduler.currentTime))
        }
      },
    )
    fun of(key: String = "bg-a") = state.entries.single { it.key == key }
  }

  private fun entry(key: String = "bg-a", identity: ProcIdentity?, kind: LiveKind = LiveKind.COMMAND) =
    LiveEntry(key, "task-$key", kind, LiveProvider.CLAUDE, owner, "sleep 60", "sleep 60", 100, identity = identity)

  private fun TestScope.harness(vararg entries: LiveEntry, t: FakeTable = table()): Harness {
    var s = apply(LiveWorkState(), LiveSignal.TurnStarted(1, 10))
    for (e in entries) s = apply(s, LiveSignal.Started(e))
    s = apply(s, LiveSignal.TurnEnded(1, 50))
    return Harness(this, t, s)
  }

  private fun TestScope.at(ms: Long) { advanceTimeBy(ms - testScheduler.currentTime); runCurrent() }

  @Test
  fun `Stop asks the agent once and the entry reads Stopping`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    runCurrent()
    assertEquals(LiveState.STOPPING, h.of().state)
    assertEquals(listOf("Stop the background command task-bg-a: sleep 60"), h.messages)
    assertNull(h.stop.press(listOf("bg-a")))
    assertEquals(1, h.messages.size)
  }

  @Test
  fun `an agent that exits between the press and the ask is not asked - the stop is made again, direct`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    h.agent = false
    runCurrent()
    assertEquals(emptyList<String>(), h.messages)
    assertEquals(LiveState.STOPPING, h.of().state)
    assertEquals(false, h.of().stop?.asked)
  }

  @Test
  fun `an entry of another owner is stopped directly, also when the ask of the others is dropped`() = runTest {
    val t = table()
    val other = Owner(9, "s-0")
    val h = harness(entry(identity = t.id(30)).copy(owner = other), entry("bg-b", identity = null), t = t)
    h.taken = false
    h.stop.press(listOf("bg-a", "bg-b"))
    runCurrent()
    assertEquals(LiveState.RUNNING, h.of("bg-b").state)
    assertEquals(listOf("TERM 30", "TERM 31"), t.signals.take(2))
  }

  @Test
  fun `an end within 5 s sends no signal`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    at(2_000)
    h.state = apply(h.state, LiveSignal.RecordEnded("bg-a", owner, LiveState.STOPPED, null, 2_000))
    at(20_000)
    assertEquals(emptyList<String>(), t.signals)
    assertEquals(LiveState.STOPPED, h.of().state)
    assertEquals(EndedBy.STOP_AGENT, h.of().endedBy)
  }

  @Test
  fun `at 5 s a live process gets SIGTERM on each member, and at 8 s a member that still lives gets SIGKILL`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    at(4_999)
    assertEquals(emptyList<String>(), t.signals)
    at(5_000)
    assertEquals(listOf("TERM 30", "TERM 31", "TERM 32"), t.signals)
    assertEquals(StopStep.TERM, h.of().stop?.step)
    at(7_999)
    assertEquals(3, t.signals.size)
    at(8_000)
    assertEquals(listOf("KILL 30", "KILL 31", "KILL 32"), t.signals.drop(3))
  }

  @Test
  fun `a root that outlives SIGKILL reads Running again with the failure`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    at(9_000)
    assertEquals(LiveState.RUNNING, h.of().state)
    assertEquals(StopFailure.OUTLIVED, h.of().stop?.failure)
  }

  @Test
  fun `with no agent Stop sends SIGTERM at once and SIGKILL 3 s later`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.agent = false
    h.stop.press(listOf("bg-a"))
    runCurrent()
    assertEquals(listOf("TERM 30", "TERM 31", "TERM 32"), t.signals)
    assertEquals(emptyList<String>(), h.messages)
    at(3_000)
    assertEquals(listOf("KILL 30", "KILL 31", "KILL 32"), t.signals.drop(3))
  }

  @Test
  fun `a direct stop asks no living agent, signals what has a kept identity, and leaves an attempt that runs alone`() = runTest {
    val t = table().apply { add(70, 21, 700); add(80, 21, 800) }
    val h = harness(entry(identity = t.id(30)), entry("bg-b", identity = null), entry("bg-c", identity = null, kind = LiveKind.SUBAGENT), entry("bg-d", identity = t.id(70)), entry("bg-e", identity = t.id(80)), t = t)
    // One attempt has signalled already, and one only asked the agent.
    h.stop.press(listOf("bg-d"))
    at(STOP_TERM_MS + 1)
    h.stop.press(listOf("bg-e"))
    runCurrent()
    t.signals.clear()
    val asked = h.of("bg-d").stop
    val jobs = h.stop.pressDirect(listOf("bg-a", "bg-b", "bg-c", "bg-d", "bg-e", "gone"))
    runCurrent()
    // The two messages are the ordinary Stops'. The agent that was asked is closed, so the ask is taken over.
    assertEquals(2, h.messages.size)
    assertEquals(listOf("TERM 30", "TERM 31", "TERM 32", "TERM 80"), t.signals.sorted())
    assertEquals(listOf(LiveState.RUNNING, LiveState.STOPPING), listOf("bg-b", "bg-c").map { h.of(it).state })
    assertEquals(listOf(false, false), listOf("bg-c", "bg-e").map { h.of(it).stop?.asked })
    assertEquals(asked, h.of("bg-d").stop)
    // The old ask is dropped late: it takes nothing back.
    h.dropped()
    assertEquals(LiveState.STOPPING, h.of("bg-e").state)
    // What is waited for is over when every step of the attempts is: also the SIGKILL that comes later.
    assertEquals(2, jobs.size)
    at(testScheduler.currentTime + STOP_KILL_MS - 10)
    assertTrue(jobs.any { it.isActive })
    at(testScheduler.currentTime + STOP_KILL_MS + STOP_LOOK_MS)
    assertTrue(jobs.none { it.isActive })
  }

  @Test
  fun `a command that ends with its session is stopped only when the agent was closed for the stop`() {
    val restored = LiveWorkState().let { apply(it, LiveSignal.TurnStarted(1, 10)) }.let { apply(it, LiveSignal.Started(entry(identity = null))) }
    fun after(attempt: StopAttempt) = apply(apply(restored, LiveSignal.StopAsked("bg-a", owner, attempt, 20)), LiveSignal.AgentExited(owner, 30)).entries.single().state
    assertEquals(LiveState.GONE, after(StopAttempt(1, StopStep.ASKED, asked = false)))
    assertEquals(LiveState.STOPPED, after(StopAttempt(1, StopStep.ASKED, asked = false, closes = true)))
  }

  @Test
  fun `a member whose number now has another start is not signalled`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    at(1_000)
    // The sleep ended and its pid went to a new process under the shell.
    t.procs[31] = t.Proc(31, Instant.ofEpochMilli(4_000), 30)
    h.extra = setOf(ProcIdentity(31, Instant.ofEpochMilli(301)))
    at(5_000)
    assertTrue("TERM 30" in t.signals)
    // The new 31 is found as what the root started now; the old identity is not signalled.
    assertTrue(t.signals.count { it == "TERM 31" } <= 1)
  }

  @Test
  fun `the agent, j3 and processes outside the members are never signalled`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    // A bug puts the agent, j3, claude, pid 1 and another command of the agent among the retained: none is a target.
    h.extra = setOf(t.id(20), t.id(10), t.id(21), t.id(1), t.id(60))
    h.stop.press(listOf("bg-a"))
    at(10_000)
    assertEquals(setOf(30L, 31L, 32L), t.signals.map { it.substringAfter(' ').toLong() }.toSet())
  }

  @Test
  fun `no process found - no signal, and after the steps it reads Running with the failure`() = runTest {
    val t = table()
    val h = harness(entry(identity = null), t = t)
    h.stop.press(listOf("bg-a"))
    at(8_000)
    assertEquals(LiveState.STOPPING, h.of().state)
    at(9_000)
    assertEquals(emptyList<String>(), t.signals)
    assertEquals(LiveState.RUNNING, h.of().state)
    assertEquals(StopFailure.NO_AUTHORITY, h.of().stop?.failure)
  }

  @Test
  fun `a subagent that the agent did not stop reads Running with its failure`() = runTest {
    val t = table()
    val h = harness(entry(identity = null, kind = LiveKind.SUBAGENT), t = t)
    h.stop.press(listOf("bg-a"))
    at(9_000)
    assertEquals(StopFailure.AGENT_DID_NOT_END, h.of().stop?.failure)
  }

  @Test
  fun `an entry with no authority and no agent cannot be stopped`() = runTest {
    val t = table()
    val h = harness(entry(identity = null), t = t)
    h.agent = false
    assertNull(h.stop.press(listOf("bg-a")))
    assertEquals(LiveState.RUNNING, h.of().state)
  }

  @Test
  fun `one press sends one message for all its entries`() = runTest {
    val t = table()
    val h = harness(entry("bg-a", t.id(30)), entry("bg-b", null), t = t)
    h.stop.press(listOf("bg-a", "bg-b"))
    runCurrent()
    assertEquals(1, h.messages.size)
    assertEquals(2, h.messages.single().lines().size)
  }

  @Test
  fun `a stop message that is not taken rolls the entries back to Running`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.taken = false
    h.stop.press(listOf("bg-a"))
    at(10_000)
    assertEquals(LiveState.RUNNING, h.of().state)
    assertNull(h.of().stop)
    assertEquals(emptyList<String>(), t.signals)
  }

  @Test
  fun `after SIGTERM the root ends and its child lives - SIGKILL at 8 s still goes to the child, and the entry already reads Stopped`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    at(5_000)
    t.procs.getValue(30).living = false
    t.procs.getValue(31).parentPid = 1
    // The check finds the root gone.
    h.state = apply(h.state, LiveSignal.ProcessGone("bg-a", owner, t.id(30), 6_000, 0, 1))
    assertEquals(LiveState.STOPPED, h.of().state)
    assertEquals(EndedBy.STOP_TERM, h.of().endedBy)
    at(8_000)
    assertEquals(listOf("KILL 31", "KILL 32"), t.signals.drop(3))
  }

  @Test
  fun `the agent's exit during a stop does not cancel it`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    at(1_000)
    h.agent = false
    at(5_000)
    assertTrue("TERM 30" in t.signals)
  }

  @Test
  fun `a step of an old attempt neither signals nor changes the entry`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    val first = h.stop.press(listOf("bg-a"))!!
    at(1_000)
    h.state = apply(h.state, LiveSignal.StopFailed("bg-a", owner, first, StopFailure.OUTLIVED, 1_000))
    at(2_000)
    val second = h.stop.press(listOf("bg-a"))!!
    at(5_500)
    // The first attempt's step at 5 s found no entry of its own.
    assertEquals(emptyList<String>(), t.signals)
    at(7_000)
    assertEquals(second, h.of().stop?.id)
    assertTrue(t.signals.isNotEmpty())
  }

  @Test
  fun `the stopped entry reads Stopped by you, with the signal that ended it`() = runTest {
    val t = table().apply { dieOn = true }
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    at(9_000)
    assertEquals(LiveState.STOPPED, h.of().state)
    assertEquals(EndedBy.STOP_TERM, h.of().endedBy)
  }

  @Test
  fun `a process refused at SIGTERM gets no SIGKILL when the root ends`() = runTest {
    // Codex on ed35cac1d517: another command of the agent among the retained, by a bug; the root then ends.
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.extra = setOf(t.id(60))
    h.stop.press(listOf("bg-a"))
    at(5_000)
    t.procs.getValue(30).living = false
    at(9_000)
    assertTrue(t.signals.none { it.endsWith(" 60") }, "${t.signals}")
  }

  @Test
  fun `a new reply after SIGTERM does not cancel the SIGKILL of the children that live`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    at(5_000)
    t.procs.getValue(30).living = false
    h.state = apply(h.state, LiveSignal.ProcessGone("bg-a", owner, t.id(30), 6_000, 0, 1))
    h.state = apply(h.state, LiveSignal.TurnStarted(2, 6_500))
    assertTrue(h.state.entries.isEmpty())
    at(8_000)
    assertEquals(listOf("KILL 31", "KILL 32"), t.signals.drop(3))
  }

  @Test
  fun `a stop message dropped before the agent had it rolls back and sends no signal`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.holdsMessage = true
    h.stop.press(listOf("bg-a"))
    at(1_000)
    h.dropped()
    at(10_000)
    assertEquals(LiveState.RUNNING, h.of().state)
    assertEquals(emptyList<String>(), t.signals)
  }

  @Test
  fun `a process whose start the system does not give after SIGKILL is not taken for gone`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    at(8_100)
    for (pid in listOf(31L, 32L)) t.procs.getValue(pid).living = false
    t.procs[30] = t.Proc(30, null, 21)
    at(9_000)
    assertEquals(LiveState.RUNNING, h.of().state)
    assertEquals(StopFailure.OUTLIVED, h.of().stop?.failure)
  }

  @Test
  fun `a child that a member started after SIGTERM gets SIGKILL`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    at(5_000)
    t.add(33, 31, 5_500)
    at(8_000)
    assertTrue("KILL 33" in t.signals, "${t.signals}")
  }

  @Test
  fun `a root gone with no signal of j3 ends the attempt as stopped, whether the record can be read or not`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.stop.press(listOf("bg-a"))
    at(4_000)
    for (pid in listOf(30L, 31L, 32L)) t.procs.getValue(pid).living = false
    at(9_000)
    assertEquals(emptyList<String>(), t.signals)
    // The check read no record: the process that is gone is the proof, and a record that is read later still corrects it.
    assertEquals(LiveState.STOPPED, h.of().state)
    assertEquals(EndedBy.STOP_AGENT, h.of().endedBy)
    val stopped = h.of()
    assertEquals(stopped.copy(exit = 137, correctable = false), apply(h.state, LiveSignal.RecordEnded("bg-a", owner, LiveState.STOPPED, 137, 9_500)).entries.single())
    val failed = apply(h.state, LiveSignal.RecordEnded("bg-a", owner, LiveState.FAILED, 2, 9_500)).entries.single()
    assertEquals(LiveState.FAILED to EndedBy.RECORD, failed.state to failed.endedBy)
  }

  @Test
  fun `the 5 s of Stop start when the agent has its message`() = runTest {
    val t = table()
    val h = harness(entry(identity = t.id(30)), t = t)
    h.holdsMessage = true
    h.stop.press(listOf("bg-a"))
    at(7_000)
    assertEquals(emptyList<String>(), t.signals)
    assertEquals(LiveState.STOPPING, h.of().state)
    h.given()
    at(11_999)
    assertEquals(emptyList<String>(), t.signals)
    at(12_000)
    assertEquals(listOf("TERM 30", "TERM 31", "TERM 32"), t.signals)
    assertEquals(true, h.of().stop?.asked)
  }

  @Test
  fun `an agent that exits before it has the message does not call the stop off - j3 ends the command itself`() = runTest {
    // Also when the session drops the message for it.
    for (drops in listOf(false, true)) {
      val t = table()
      val h = harness(entry(identity = t.id(30)), entry("bg-b", identity = null), t = t)
      h.holdsMessage = true
      val from = testScheduler.currentTime
      h.stop.press(listOf("bg-a", "bg-b"))
      at(from + 1_000)
      assertEquals(emptyList<String>(), t.signals)
      h.agent = false
      if (drops) h.dropped()
      at(from + 1_400)
      assertEquals(listOf("TERM 30", "TERM 31", "TERM 32"), t.signals)
      assertEquals(false, h.of().stop?.asked)
      assertEquals(1, h.messages.size)
      // One that j3 has no process of gets nothing: it is let go.
      assertEquals(LiveState.RUNNING, h.of("bg-b").state)
      at(from + 10_000)
      assertEquals(6, t.signals.size)
    }
  }
}
