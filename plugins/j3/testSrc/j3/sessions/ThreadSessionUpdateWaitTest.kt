package j3.sessions

import j3.agents.AGENT_GATE
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentGate
import j3.agents.Begun
import j3.agents.GateHeld
import j3.agents.ProgramChange
import j3.agents.agentTest
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/** Closes the gate of the agent [id], as an update or an install does. */
internal suspend fun closeGate(id: String, change: ProgramChange = ProgramChange.UPDATE): AgentGate.UpdateHold = when (val begun = AGENT_GATE.begin(change, id)) {
  is Begun.Yes -> begun.hold
  else -> error("The gate of $id is held: ${AGENT_GATE.held(id)}")
}

/** A message and the gate of its agent (#90, Task 8). */
class ThreadSessionUpdateWaitTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents) {
    fun items() = store.transcript(id)
    fun notices() = items().filterIsInstance<TranscriptItem.Notice>().map { it.text }
    fun sent() = agents.claimed.map { it.second }
    val agentId get() = store.get(id)!!.agentId
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      while (!condition()) delay(5)
    }.also { check(condition()) { what } }
    suspend fun idle() = await("idle") { !session.busy }
    suspend fun says(text: String) { session.submit(text); idle() }
  }

  private companion object { val tests = java.util.concurrent.atomic.AtomicInteger() }

  /** The gate is one for the app: each test has agents with ids of their own. */
  private fun fixture(scope: CoroutineScope): Fixture {
    val number = tests.incrementAndGet()
    val agents = SwitchAgents("claude-wait-$number", "codex-wait-$number")
    val store = ThreadStore()
    val id = store.create("/tmp", agents.claude.id, null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") }), agents)
  }

  @Test
  fun `P15D - a thread started while its agent updates waits with Updating, then starts the agent`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", AgentDefinitions.replay.id, null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val hold = closeGate(AgentDefinitions.replay.id)
      try {
        val turn = async { session.send("count") }
        fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
        withTimeout(10_000) { while (notices().isEmpty()) delay(5) }
        assertFalse(turn.isCompleted, "the turn waits for the update")
        assertEquals(listOf("Updating Replay…"), notices())
        assertEquals(emptyList<String>(), store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().map { it.text })
        hold.end()
        turn.await()
        assertEquals(listOf("1"), store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().map { it.text })
        assertEquals(listOf("Updating Replay…"), notices(), "said once")
      }
      finally {
        hold.end()
      }
    }
  }

  @Test
  fun `a message on a connection that stays waits too, and says when j3 cannot see the update`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.says("first")
      val agent = f.agents.made.single()
      val hold = closeGate(f.agentId)
      try {
        f.session.submit("second")
        f.await("it waits") { f.notices().isNotEmpty() }
        hold.unseen()
        f.await("it says so") { f.notices().size == 2 }
        assertEquals(listOf("Updating Claude Code…", "j3 cannot see whether the update of Claude Code has ended. Messages to Claude Code wait until then."), f.notices())
        assertEquals(listOf("first"), agent.offered.toList())
      }
      finally { hold.end() }
      f.idle()
      assertEquals(listOf("first", "second"), f.sent())
      assertEquals(GateHeld(), AGENT_GATE.held(f.agentId))
    }
  }

  @Test
  fun `an install is waited for as an update is`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val hold = closeGate(f.agentId, ProgramChange.INSTALL)
      f.session.submit("first")
      f.await("it waits") { f.notices().isNotEmpty() }
      assertEquals(listOf("Installing Claude Code…"), f.notices())
      hold.end()
      f.idle()
      assertEquals(listOf("first"), f.sent())
    }
  }

  @Test
  fun `a Stop while a message waits ends the wait only - the agent that is there is not cancelled and not let go`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.says("first")
      val agent = f.agents.made.single()
      val hold = closeGate(f.agentId)
      try {
        f.session.submit("second")
        f.await("it waits") { f.notices().isNotEmpty() }
        f.session.stop()
        f.idle()
        assertEquals("Stopped.", f.notices().last())
        assertEquals(0, agent.cancels.get())
        assertFalse(agent.closed)
        assertEquals(listOf("first"), f.sent())
        // A close ends a wait as well.
        f.session.submit("third")
        f.await("it waits again") { f.notices().count { it.startsWith("Updating") } == 2 }
        f.session.close()
        f.idle()
        assertTrue(f.notices().last().startsWith("The session was closed"), f.notices().last())
      }
      finally { hold.end() }
      assertEquals(listOf("first"), f.sent())
      assertEquals(GateHeld(), AGENT_GATE.held(f.agentId))
    }
  }

  @Test
  fun `a message that is steered while the turn waits goes to the queue`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.says("first")
      val agent = f.agents.made.single()
      val hold = closeGate(f.agentId)
      try {
        f.session.submit("second")
        f.await("it waits") { f.notices().isNotEmpty() }
        f.session.steer(j3.agents.Message("third")).join()
        assertEquals(emptyList<String>(), agent.steered.toList())
        assertEquals(listOf("third"), f.session.queued.value.map { it.text })
      }
      finally { hold.end() }
      f.idle()
      assertEquals(listOf("first", "second", "third"), f.sent())
    }
  }

  @Test
  fun `the gate is held until the turn has ended, and let go by each way out`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      fun turns() = AGENT_GATE.held(f.agentId).turns
      suspend fun over(what: String) {
        f.idle()
        f.await("$what lets the gate go") { turns() == 0 }
      }
      f.agents.next = SwitchAgents.Plan().also { it.holds = { true } }
      f.session.submit("held")
      f.await("the turn is held") { f.agents.made.lastOrNull()?.holding?.isCompleted == true }
      assertEquals(1, turns())
      assertEquals(Begun.Held, AGENT_GATE.begin(ProgramChange.UPDATE, f.agentId))
      f.agents.made.last().finish()
      over("the end of a turn")
      // The agent dies, does not start, is stopped, and starts with a failure nobody knows.
      f.agents.made.last().exited.complete(1)
      f.agents.next = SwitchAgents.Plan().also { it.onStart = { error("no start") } }
      f.says("fails")
      over("a start that fails")
      val starts = CompletableDeferred<Unit>()
      val closed = CompletableDeferred<Unit>()
      f.agents.next = SwitchAgents.Plan().also { it.onStart = { starts.complete(Unit); closed.await(); error("closed") } }
      f.session.submit("stopped")
      starts.await()
      assertEquals(1, turns())
      f.session.stop()
      closed.complete(Unit)
      over("a Stop")
      // j3 ends in the middle of a turn.
      val app = CoroutineScope(scope.coroutineContext + kotlinx.coroutines.SupervisorJob())
      val g = fixture(app)
      g.agents.next = SwitchAgents.Plan().also { it.holds = { true } }
      g.session.submit("cut off")
      g.await("the turn is held") { g.agents.made.lastOrNull()?.holding?.isCompleted == true }
      assertEquals(1, AGENT_GATE.held(g.agentId).turns)
      app.cancel()
      g.await("a turn that is cut off lets the gate go") { AGENT_GATE.held(g.agentId).turns == 0 }
    }
  }

  @Test
  fun `an agent that was let go in its turn holds the gate until its processes are gone`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.agents.next = SwitchAgents.Plan().also { it.endsAtClose = false; it.onStart = { error("no start") } }
      f.says("fails")
      assertEquals(1, AGENT_GATE.held(f.agentId).turns)
      f.agents.made.single().ended.complete(j3.agents.AgentEnd(unsure = true))
      assertEquals(0, AGENT_GATE.held(f.agentId).turns)
      // Its end is not certain: that holds one change back, and not one after each later turn.
      assertEquals(Begun.Busy, AGENT_GATE.begin(ProgramChange.UPDATE, f.agentId))
      f.agents.next = SwitchAgents.Plan()
      f.says("works")
      closeGate(f.agentId).end()
    }
  }

  @Test
  fun `an agent that is another one after the wait is asked at its own gate`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val claude = closeGate(f.agents.claude.id)
      val codex = closeGate(f.agents.codex.id)
      try {
        f.session.submit("first")
        f.await("it waits") { f.notices().isNotEmpty() }
        f.store.update(f.id) { it.copy(agentId = f.agents.codex.id) }
        claude.end()
        f.await("it waits at the other gate") { f.notices().size == 2 }
        assertEquals("Updating Codex…", f.notices().last())
        assertEquals(0, AGENT_GATE.held(f.agents.claude.id).turns)
      }
      finally {
        claude.end()
        codex.end()
      }
      f.idle()
      assertEquals(listOf(f.agents.codex.id to "first"), f.agents.claimed.toList())
    }
  }

  @Test
  fun `a turn of the agent's own goes before a message that waits for the update, and the message goes after it once`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", agentId = "own-gate")
      try {
        f.session.send("go")
        val hold = closeGate("own-gate")
        try {
          f.session.submit("second")
          f.await("it waits") { f.notices().any { it.text.startsWith("Updating") } }
          val own = f.agent().wake()
          own.send(j3.agents.AgentEvent.MessageChunk("by itself"))
          f.await("the own turn is read during the update") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "by itself" } }
          assertEquals(listOf("second"), f.session.queued.value.map { it.text })
          own.finish()
          f.await("the message waits again") { f.session.queued.value.isEmpty() && f.notices().count { it.text.startsWith("Updating") } == 1 }
        }
        finally { hold.end() }
        f.awaitIdle()
        assertEquals(listOf("go", "second"), f.items().filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
        assertEquals(GateHeld(), AGENT_GATE.held("own-gate"))
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `an automatic message makes room for a turn of the agent's own, and goes after it with its condition asked once`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", agentId = "own-auto")
      try {
        f.session.send("go")
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val dropped = java.util.concurrent.atomic.AtomicInteger()
        val hold = closeGate("own-auto")
        try {
          assertTrue(f.session.submitIfIdle("continue", onlyIf = { asked.incrementAndGet() == 1 }, onDropped = { dropped.incrementAndGet() }))
          f.await("it waits") { f.notices().any { it.text.startsWith("Updating") } }
          val own = f.agent().wake()
          own.send(j3.agents.AgentEvent.MessageChunk("by itself"))
          f.await("the own turn is read during the update") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "by itself" } }
          assertEquals(listOf("continue"), f.session.queued.value.map { it.text })
          own.finish()
          f.await("the message waits again") { f.session.queued.value.isEmpty() && f.notices().count { it.text.startsWith("Updating") } == 1 }
        }
        finally { hold.end() }
        f.awaitIdle()
        assertEquals(listOf("go", "continue"), f.items().filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
        assertEquals(1 to 0, asked.get() to dropped.get())
        assertEquals(GateHeld(), AGENT_GATE.held("own-auto"))
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `Codex on 2124353e84ff - a message that waits for an update does not go into an own turn that subagents hold during it`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", agentId = "own-update", steers = true)
      f.session.heldQuietMs = 10
      f.session.heldPollMs = 10
      try {
        f.session.send("go")
        val hold = closeGate("own-update")
        val own: Any
        try {
          f.session.submit("second")
          f.await("it waits") { f.notices().any { it.text.startsWith("Updating") } }
          val turn = f.agent().wake()
          own = turn
          turn.send(*OPEN_SUBAGENT.toTypedArray(), j3.agents.AgentEvent.MessageChunk("by itself"))
          f.await("the own turn is read during the update") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "by itself" } }
          delay(300)
          assertEquals(emptyList<String>(), f.agent().steered.toList())
          assertEquals(listOf("second"), f.session.queued.value.map { it.text })
        }
        finally { hold.end() }
        // The update is over: the turn takes it.
        f.await("it goes into the turn") { f.agent().steered.toList() == listOf("second") }
        (own as WakingAgent.Woken).finish()
        f.awaitIdle()
        assertEquals(listOf("go" to false, "second" to true), f.items().filterIsInstance<TranscriptItem.UserMessage>().map { it.text to it.steer })
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `an automatic message that made room does not go into the own turn that subagents hold, and starts its turn after it`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", agentId = "own-held", steers = true)
      f.session.heldQuietMs = 10
      f.session.heldPollMs = 10
      try {
        f.session.send("go")
        val hold = closeGate("own-held")
        try {
          assertTrue(f.session.submitIfIdle("continue"))
          f.await("it waits") { f.notices().any { it.text.startsWith("Updating") } }
          val own = f.agent().wake()
          own.send(*OPEN_SUBAGENT.toTypedArray(), j3.agents.AgentEvent.MessageChunk("by itself"))
          f.await("the own turn is read during the update") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "by itself" } }
          delay(300)
          assertEquals(emptyList<String>(), f.agent().steered.toList())
          assertEquals(listOf("continue"), f.session.queued.value.map { it.text })
          own.finish()
        }
        finally { hold.end() }
        f.awaitIdle()
        assertEquals(listOf("go" to false, "continue" to false), f.items().filterIsInstance<TranscriptItem.UserMessage>().map { it.text to it.steer })
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `a Stop's message makes room too, does not go into the turn that subagents hold, and stays the message of that Stop`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", agentId = "own-stop", steers = true)
      f.session.heldQuietMs = 10
      f.session.heldPollMs = 10
      try {
        f.session.send("go")
        val given = java.util.concurrent.atomic.AtomicInteger()
        val dropped = java.util.concurrent.atomic.AtomicInteger()
        fun stops() = f.session.submitIfIdle("Stop the command", control = true, onAccepted = { given.incrementAndGet() }, onDropped = { dropped.incrementAndGet() })
        val hold = closeGate("own-stop")
        try {
          assertTrue(stops())
          f.await("it waits") { f.notices().any { it.text.startsWith("Updating") } }
          val own = f.agent().wake()
          own.send(*OPEN_SUBAGENT.toTypedArray(), j3.agents.AgentEvent.MessageChunk("by itself"))
          f.await("the own turn is read during the update") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "by itself" } }
          delay(300)
          assertEquals(emptyList<String>(), f.agent().steered.toList())
          assertEquals(listOf("Stop the command"), f.session.queued.value.map { it.text })
          // Nor with a press of Send now.
          f.session.sendNow(f.session.queued.value.single().id).join()
          assertEquals(emptyList<String>(), f.agent().steered.toList())
          assertEquals(0 to 0, given.get() to dropped.get())
          own.finish()
          f.await("the message waits again") { f.notices().count { it.text.startsWith("Updating") } == 1 && f.items().any { it is TranscriptItem.UserMessage && it.stop } }
        }
        finally { hold.end() }
        f.awaitIdle()
        val message = f.items().filterIsInstance<TranscriptItem.UserMessage>().last()
        assertEquals("Stop the command" to true, message.text to message.stop)
        assertEquals(1 to 0, given.get() to dropped.get())
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `a Stop's message that made room is dropped when the own turn is stopped`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", agentId = "own-stopped")
      try {
        f.session.send("go")
        val dropped = java.util.concurrent.atomic.AtomicInteger()
        val hold = closeGate("own-stopped")
        try {
          assertTrue(f.session.submitIfIdle("Stop the command", control = true, onDropped = { dropped.incrementAndGet() }))
          f.await("it waits") { f.notices().any { it.text.startsWith("Updating") } }
          val own = f.agent().wake()
          own.send(j3.agents.AgentEvent.MessageChunk("by itself"))
          f.await("the own turn is read during the update") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "by itself" } }
          f.agent().onCancel = { own.finish(j3.agents.AgentEvent.TurnEnded("cancelled"), by = "stop") }
          f.session.stop()
          f.awaitIdle()
          assertEquals(1, dropped.get())
          assertEquals(listOf("go"), f.items().filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
        }
        finally { hold.end() }
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `a turn that the agent opens by itself during an update goes on`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp")
      try {
        f.session.send("go")
        val hold = closeGate(j3.agents.gateId(f.store.get(f.id)!!.agentId))
        try {
          val own = f.agent().wake()
          own.send(j3.agents.AgentEvent.MessageChunk("by itself"))
          f.await("the own turn") { "t1-o1-m1" in f.keys() }
          own.finish()
          f.awaitIdle()
        }
        finally { hold.end() }
      }
      finally {
        f.session.close()
      }
    }
  }
}
