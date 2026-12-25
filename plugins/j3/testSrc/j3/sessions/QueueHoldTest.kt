package j3.sessions

import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.talk.ThreadFacts
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/** What the session says of the messages that wait: what holds them, never a promise that is not kept (#103, step 2). */
class QueueHoldTest {
  private companion object { val tests = AtomicInteger() }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents) {
    val hold get() = session.queue.value.hold
    fun waiting() = session.queue.value.messages.map { it.text }
    fun id(text: String) = session.queue.value.messages.first { it.text == text }.id
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Queue ${session.queue.value}", e) }
    }
    suspend fun holds(what: QueueHold?) = await("it is held by $what") { hold == what }
    suspend fun idle() = await("the session is idle") { !session.busy }
  }

  /** The turn `first` runs and is held open; every other ends at once. The gate is one for the app: each has agents of its own. */
  private suspend fun running(scope: CoroutineScope): Fixture {
    val number = tests.incrementAndGet()
    val agents = SwitchAgents("claude-hold-$number", "codex-hold-$number")
    val done = AgentEvent.MessageChunk("done")
    agents.next.holds = { it == "first" }
    agents.next.answer = { if (it == "first") listOf(done) else listOf(done, AgentEvent.TurnEnded("end_turn")) }
    val store = ThreadStore()
    val id = store.create("/tmp", agents.claude.id, null, "Totals").id
    val f = Fixture(store, id, ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") }), agents)
    f.session.submit("first")
    f.await("the turn runs") { agents.made.isNotEmpty() && agents.made[0].holding.isCompleted }
    return f
  }

  private fun facts() = ThreadFacts("other", "Tidy routes", "Claude Code", "/tmp", ThreadState.IDLE, null, false)

  @Test
  fun `a message behind a turn goes after it, and after a Stop it waits for the user, also behind the next words`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      assertEquals(QueueView(), f.session.queue.value)
      f.session.submit("second")
      assertEquals(QueueHold.AFTER_TURN, f.hold)
      f.session.stop()
      assertEquals(QueueHold.STOPPED, f.hold)
      f.idle()
      f.holds(QueueHold.STOPPED)
      assertEquals(listOf("second"), f.waiting())
      f.session.submit("go on")
      f.idle()
      assertEquals(QueueView(), f.session.queue.value)
    }
  }

  @Test
  fun `after a turn that failed it says that, and not that it goes by itself`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.session.submit("second")
      f.agents.made[0].finish(AgentEvent.Failed("the program ended"))
      f.idle()
      f.holds(QueueHold.FAILED)
      assertEquals(listOf("second"), f.waiting())
    }
  }

  @Test
  fun `a new agent waits for the user's message, one that is given up leaves them to the user, and a change under way promises nothing`() = withTempHome {
    agentTest { scope ->
      for (changed in listOf(true, false)) {
        val f = running(scope)
        f.session.submit("second")
        val reservation = f.session.beginSwitch()!!
        assertEquals(null, f.hold)
        f.session.stop()
        f.idle()
        assertEquals(null, f.hold)
        if (changed) {
          f.store.update(f.id) { switched(it, f.agents.claude, f.agents.codex, PermissionMode.SUPERVISED, emptyList()) { 1L } }
          f.session.takeAgent(f.agents.codex)
        }
        f.session.endSwitch(reservation, changed)
        assertEquals(if (changed) QueueHold.NEW_AGENT else QueueHold.WAITS, f.hold)
        assertEquals(listOf("second"), f.waiting())
      }
    }
  }

  @Test
  fun `a message that waits for an update of the agent is said to wait for that, with the words of the gate, and not twice`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.agents.made[0].finish()
      f.idle()
      val hold = closeGate(f.store.get(f.id)!!.agentId)
      try {
        f.session.submit("second")
        f.session.submit("third")
        f.holds(QueueHold.UPDATE)
        assertEquals("Updating Claude Code…", f.session.queue.value.reason)
        // The one that waits at the gate is in the conversation: the queue has the other alone.
        assertEquals(listOf("third"), f.waiting())
        f.session.stop()
        f.idle()
        f.await("both wait for the user") { f.hold == QueueHold.STOPPED || f.hold == QueueHold.WAITS }
        assertEquals(null, f.session.queue.value.reason)
      }
      finally { hold.end() }
    }
  }

  @Test
  fun `a turn of the agent's own during an update - the message goes after it, and then waits for the update again`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", agentId = "own-hold")
      try {
        f.session.send("go")
        val hold = closeGate("own-hold")
        try {
          f.session.submit("second")
          f.session.submit("third")
          f.await("it waits for the update") { f.session.queue.value.hold == QueueHold.UPDATE }
          val own = f.agent().wake()
          own.send(AgentEvent.MessageChunk("by itself"))
          f.await("both wait behind the own turn") { f.session.queue.value.let { it.messages.map { m -> m.text } == listOf("second", "third") && it.hold == QueueHold.AFTER_TURN } }
          own.finish()
          // Both go in one turn, which waits at the gate: no message is left behind it.
          f.await("they wait for the update again") { f.session.waitsForProgram.value && f.session.queue.value == QueueView() }
        }
        finally { hold.end() }
        f.awaitIdle()
        assertEquals(QueueView(), f.session.queue.value)
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `a message of another thread for an agent before is no reason of the session, and holds up none behind it`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.session.deliverFromThread(facts(), "Which file?", onDropped = {})
      val reservation = f.session.beginSwitch()!!
      f.session.stop()
      f.idle()
      f.store.update(f.id) { switched(it, f.agents.claude, f.agents.codex, PermissionMode.SUPERVISED, emptyList()) { 1L } }
      f.session.takeAgent(f.agents.codex)
      f.session.endSwitch(reservation, changed = true)
      assertEquals(listOf("Which file?"), f.waiting())
      assertEquals(null, f.hold)
      f.session.submit("for the new one")
      f.idle()
      assertEquals(listOf("Which file?"), f.waiting())
      assertEquals(null, f.hold)
    }
  }

  @Test
  fun `Send now and a message on its way into the turn promise no time`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.session.submit("second")
      f.session.submit("third")
      f.agents.made[0].plan.cancels = false
      val now = f.session.sendNow(f.id("third"))
      f.await("it is the first") { f.waiting() == listOf("third", "second") }
      assertEquals(null, f.hold)
      f.agents.made[0].finish()
      now.join()
      f.idle()
      assertTrue(f.waiting().isEmpty())
    }
  }

  @Test
  fun `Codex on 2124353e84ff - what a Stop held stays paused behind the one that the user sends out of a turn of the agent's own`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", agentId = "own-stop")
      try {
        f.session.send("go")
        val one = f.agent().wake().also { it.send(AgentEvent.MessageChunk("one")) }
        f.await("the own turn runs") { f.session.busy }
        f.session.submit("second")
        f.session.submit("third")
        f.session.stop()
        one.finish()
        f.awaitIdle()
        assertEquals(QueueHold.STOPPED, f.session.queue.value.hold)
        val two = f.agent().wake().also { it.send(AgentEvent.MessageChunk("two")) }
        f.await("the next own turn runs") { f.items().any { it is j3.threads.TranscriptItem.AgentMessage && it.text == "two" } }
        val seen = java.util.concurrent.CopyOnWriteArrayList<QueueView>()
        val follow = background.launch(kotlinx.coroutines.Dispatchers.Unconfined) { f.session.queue.collect { seen += it } }
        f.session.sendNow(f.session.queue.value.messages.first { it.text == "second" }.id).join()
        two.finish()
        f.awaitIdle()
        follow.cancel()
        assertEquals(listOf("third"), f.session.queue.value.messages.map { it.text })
        assertEquals(QueueHold.STOPPED, f.session.queue.value.hold)
        assertEquals(emptyList<QueueView>(), seen.filter { it.messages.size == 1 && it.hold == QueueHold.AFTER_TURN })
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `Codex on 2124353e84ff - the queue is read as it is now, also after a change that the session did not make`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.session.submit("second")
      f.session.stop()
      f.idle()
      f.holds(QueueHold.STOPPED)
      f.store.update(f.id) { it.copy(state = ThreadState.SETTLED) }
      assertEquals(QueueHold.WAITS, f.session.queueNow().hold)
      assertEquals(QueueHold.WAITS, f.hold)
      f.session.refuseWork()
      assertEquals(null, f.hold)
      f.session.revive()
      assertEquals(QueueHold.WAITS, f.hold)
    }
  }
}
