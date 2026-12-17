package j3.sessions

import j3.agents.AGENT_UPDATES
import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

class ThreadSessionProcessLifecycleTest {
  private class FakeProcess(val holdFirst: Boolean = false, val silentClose: Boolean = false) : AgentConnection {
    override val exited = CompletableDeferred<Int>()
    var canResume = true
    val cancelled = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val second = CompletableDeferred<Unit>()
    val finish = CompletableDeferred<Unit>()
    val prompted = CompletableDeferred<Unit>()
    val closed = CompletableDeferred<Unit>()
    val prompts = CopyOnWriteArrayList<String>()
    var resumeId: String? = null

    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
      resumeId = resumeSessionId
      return SessionInfo("session-1", emptyList(), null, resumed = canResume && resumeSessionId == "session-1")
    }

    override fun prompt(text: String): Flow<AgentEvent> = flow {
      prompts.add(text.lineSequence().last())
      prompted.complete(Unit)
      if (holdFirst && prompts.last() == "first") release.await()
      if (prompts.last() == "held") {
        second.complete(Unit)
        finish.await()
      }
      if (exited.isCompleted) {
        if (!silentClose) emit(AgentEvent.Failed("Agent process exited (code 1)"))
        return@flow
      }
      if (cancelled.isCompleted && prompts.last() == "first") {
        emit(AgentEvent.TurnEnded("cancelled"))
        return@flow
      }
      emit(AgentEvent.MessageChunk("reply to ${prompts.last()}"))
      emit(AgentEvent.TurnEnded("end_turn"))
    }

    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true

    override suspend fun cancel() { cancelled.complete(Unit) }

    override fun close() {
      exited.complete(1)
      closed.complete(Unit)
      release.complete(Unit)
      finish.complete(Unit)
    }
  }

  private fun withSession(first: FakeProcess, check: suspend (ThreadSession, FakeProcess, () -> List<TranscriptItem>) -> Unit) =
    withTempHome { root ->
      agentTest { background ->
        val next = FakeProcess()
        val connections = ArrayDeque(listOf(first, next))
        val agent = AgentDefinition("fake-process", "Fake process") { connections.removeFirst() }
        val store = ThreadStore()
        val id = store.create(root.toString(), agent.id, null, "New thread").id
        val session = ThreadSession(id, store, agent, background)
        try {
          check(session, next) { store.transcript(id) }
          assertEquals(ThreadState.IDLE, store.get(id)?.state)
        }
        finally {
          session.close()
          first.close()
          next.close()
        }
      }
    }

  @Test
  fun `an exit between turns resumes before the next message is delivered`() {
    val first = FakeProcess()
    withSession(first) { session, next, items ->
      fun answers() = items().filterIsInstance<TranscriptItem.AgentMessage>().map { it.text }
      withTimeout(10_000) { session.send("first") }
      assertEquals(listOf("reply to first"), answers())
      first.exited.complete(1)
      withTimeout(10_000) { session.send("second") }
      assertEquals(listOf("first"), first.prompts, "The second prompt went to an exited process")
      assertTrue(first.closed.isCompleted)
      assertEquals("session-1", next.resumeId)
      assertEquals(listOf("second"), next.prompts)
      assertEquals(listOf("reply to first", "reply to second"), answers())
      assertTrue(items().none { it is TranscriptItem.Notice && it.text == j3.agents.restartNotice("fake-process", "Fake process") })
    }
  }

  @Test
  fun `a CLI update that loses the previous session shows the restart notice once`() {
    val first = FakeProcess()
    withSession(first) { session, next, items ->
      withTimeout(10_000) { session.send("first") }
      next.canResume = false
      AGENT_UPDATES.begin("fake-process")
      AGENT_UPDATES.end("fake-process")
      withTimeout(10_000) { session.send("second") }
      assertTrue(first.closed.isCompleted)
      assertEquals("session-1", next.resumeId)
      withTimeout(10_000) { session.send("third") }
      assertEquals(listOf("second", "third"), next.prompts)
      val notice = j3.agents.restartNotice("fake-process", "Fake process")
      assertEquals(1, items().count { it is TranscriptItem.Notice && it.text == notice })
    }
  }

  @Test
  fun `Stop releases the worker when cancel returns but the prompt never ends`() {
    val first = FakeProcess(holdFirst = true)
    withSession(first) { session, next, items ->
      session.cancelTimeoutMs = 200
      val turn = session.start("first")
      withTimeout(10_000) { first.prompted.await() }
      val queued = session.queue("second")
      withTimeout(5_000) { session.stop() }
      assertTrue(first.cancelled.isCompleted)
      val stopped = withTimeoutOrNull(3_000) { turn.join() }
      assertTrue(stopped != null, "Stop delivered cancel, but the worker still waits for the prompt")
      assertTrue(first.closed.isCompleted)
      assertEquals(listOf(queued), session.queued.value)
      assertEquals(listOf("Stopped."), items().filterIsInstance<TranscriptItem.Notice>().map { it.text })
      withTimeout(10_000) { session.sendNow(queued.id).join() }
      assertEquals(listOf("second"), next.prompts)
      assertEquals(listOf("reply to second"), items().filterIsInstance<TranscriptItem.AgentMessage>().map { it.text })
    }
  }

  @Test
  fun `a forced Stop says Stopped when the closed process sends no event`() {
    val first = FakeProcess(holdFirst = true, silentClose = true)
    withSession(first) { session, _, items ->
      session.cancelTimeoutMs = 200
      val turn = session.start("first")
      withTimeout(10_000) { first.prompted.await() }
      session.stop()
      withTimeout(3_000) { turn.join() }
      assertTrue(first.closed.isCompleted)
      assertEquals(listOf("Stopped."), items().filterIsInstance<TranscriptItem.Notice>().map { it.text })
    }
  }

  @Test
  fun `a process failure before the Stop timeout keeps the error`() {
    val first = FakeProcess(holdFirst = true)
    withSession(first) { session, _, items ->
      val turn = session.start("first")
      withTimeout(10_000) { first.prompted.await() }
      session.stop()
      first.exited.complete(1)
      first.release.complete(Unit)
      withTimeout(3_000) { turn.join() }
      assertTrue(items().any { it is TranscriptItem.Notice && it.isError && it.text == "Agent process exited (code 1)" })
    }
  }

  @Test
  fun `an own turn still winding down after the prompt timeout keeps its connection`() = withTempHome { root ->
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = root.toString())
      try {
        f.session.cancelTimeoutMs = 200
        f.session.send("go")
        val agent = f.agent()
        val own = agent.wake()
        own.send(AgentEvent.MessageChunk("working"))
        f.await("the own turn") { "t1-o1-m1" in f.keys() }
        f.session.stop()
        assertTrue(agent.cancels.get() > 0)
        own.send(AgentEvent.MessageChunk(" winding down"))
        delay(500)
        assertFalse(agent.closed)
        own.finish(by = "stop")
        f.awaitIdle()
        f.session.send("next")
        assertTrue(f.agent() === agent)
      }
      finally {
        f.session.close()
      }
    }
  }

  @Test
  fun `a slow normal cancellation leaves the next turn alone on the same connection`() = nextTurnAfterStop(replace = false)

  @Test
  fun `a delayed Stop cannot close the next turn on a replacement connection`() = nextTurnAfterStop(replace = true)

  private fun nextTurnAfterStop(replace: Boolean) {
    val first = FakeProcess(holdFirst = true)
    withSession(first) { session, next, _ ->
      session.cancelTimeoutMs = 600
      val turn = session.start("first")
      withTimeout(10_000) { first.prompted.await() }
      withTimeout(5_000) { session.stop() }
      assertTrue(first.cancelled.isCompleted)
      delay(80)
      assertFalse(first.closed.isCompleted)
      first.release.complete(Unit)
      withTimeout(5_000) { turn.join() }
      assertFalse(first.closed.isCompleted)
      if (replace) session.close()
      val live = if (replace) next else first
      val held = session.start("held")
      withTimeout(5_000) { live.second.await() }
      delay(800)
      assertFalse(live.closed.isCompleted)
      assertFalse(held.isCompleted)
      live.finish.complete(Unit)
      withTimeout(5_000) { held.join() }
      assertEquals("held", live.prompts.last())
    }
  }
}
