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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

class ThreadSessionProcessLifecycleTest {
  private class FakeProcess(var canResume: Boolean = true) : AgentConnection {
    override val exited = CompletableDeferred<Int>()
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
      if (exited.isCompleted) {
        emit(AgentEvent.Failed("Agent process exited (code 1)"))
        return@flow
      }
      emit(AgentEvent.MessageChunk("reply to ${prompts.last()}"))
      emit(AgentEvent.TurnEnded("end_turn"))
    }

    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true

    override suspend fun cancel() {}

    override fun close() {
      exited.complete(1)
      closed.complete(Unit)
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
}
