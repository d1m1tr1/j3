package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class ThreadSessionQueueTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun state() = store.get(id)!!.state
    fun userMessages() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text }
    fun answers() = store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().map { it.text }
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    suspend fun awaitRunning() = withTimeout(10_000) { while (store.transcript(id).none { it is TranscriptItem.AgentMessage }) delay(10) }
    suspend fun awaitIdle() = withTimeout(20_000) { while (state() != ThreadState.IDLE || session.queued.value.isNotEmpty()) delay(20) }
  }

  private fun fixture(background: CoroutineScope, agent: AgentDefinition = AgentDefinitions.replay, slow: Boolean = true): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", agent.id, if (slow) ReplayAgent.SLOW else null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, agent, background))
  }

  @Test
  fun `a queued message is sent when the turn ends`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      val queued = f.session.queue("count")
      assertEquals(listOf(queued), f.session.queued.value)
      turn.join()
      assertEquals(listOf("long", "count"), f.userMessages())
      assertEquals("2", f.answers().last())
      assertTrue(f.session.queued.value.isEmpty())
      assertEquals(ThreadState.IDLE, f.state())
    }
  }

  @Test
  fun `queued messages go one per turn in order`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      f.session.queue("count")
      f.session.queue("mode")
      f.session.queue("count")
      turn.join()
      assertEquals(listOf("long", "count", "mode", "count"), f.userMessages())
      assertEquals(listOf("2", "ask", "4"), f.answers().takeLast(3))
    }
  }

  @Test
  fun `a removed message is not sent`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      val a = f.session.queue("count")
      f.session.queue("mode")
      f.session.removeQueued(a.id)
      turn.join()
      assertEquals(listOf("long", "mode"), f.userMessages())
    }
  }

  @Test
  fun `nothing is sent from the queue after a stop`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      val queued = f.session.queue("count")
      f.session.stop()
      turn.join()
      assertEquals(listOf("long"), f.userMessages())
      assertEquals(listOf(queued), f.session.queued.value)
      assertEquals(ThreadState.IDLE, f.state())
    }
  }

  private class Failing : AgentConnection {
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      emit(AgentEvent.MessageChunk("partial"))
      delay(300)
      emit(AgentEvent.Failed("Agent process exited (code 1)"))
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() {}
    override fun close() {}
  }

  @Test
  fun `nothing is sent from the queue after a failure`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, AgentDefinition("failing", "Failing") { Failing() }, slow = false)
      val turn = launch { f.session.send("go") }
      f.awaitRunning()
      val queued = f.session.queue("again")
      turn.join()
      assertEquals(listOf("go"), f.userMessages())
      assertEquals(listOf(queued), f.session.queued.value)
    }
  }

  @Test
  fun `send now stops the running turn and sends that message next, then the rest`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      launch { f.session.send("long") }
      f.awaitRunning()
      f.session.queue("mode")
      val now = f.session.queue("count")
      f.session.sendNow(now.id).join()
      f.awaitIdle()
      assertEquals(listOf("long", "count", "mode"), f.userMessages())
      assertTrue("Stopped." in f.notices())
      assertEquals(listOf("2", "ask"), f.answers().takeLast(2))
      assertTrue((f.answers().first()).length < 200 * 5, "the long turn must have been cut short")
    }
  }

  @Test
  fun `send now with an open permission dismisses it and answers nothing`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, slow = false)
      launch { f.session.send("showcase") }
      withTimeout(10_000) { while (f.store.transcript(f.id).none { it is TranscriptItem.Permission && !it.resolved }) delay(10) }
      val now = f.session.queue("count")
      f.session.sendNow(now.id).join()
      f.awaitIdle()
      val permission = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().single()
      assertTrue(permission.resolved)
      assertEquals(null, permission.chosenId)
      assertEquals(false, permission.automatic)
      assertEquals(listOf("showcase", "count"), f.userMessages())
      assertEquals("2", f.answers().last())
    }
  }

  @Test
  fun `queueing when nothing runs sends at once`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, slow = false)
      f.session.queue("count")
      withTimeout(10_000) { while (f.answers().isEmpty()) delay(10) }
      f.awaitIdle()
      assertEquals(listOf("count"), f.userMessages())
      assertTrue(f.session.queued.value.isEmpty())
    }
  }

  @Test
  fun `a blank message is not queued`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      f.session.queue("   ")
      assertTrue(f.session.queued.value.isEmpty())
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `send now for a message that is no longer queued does nothing`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      val a = f.session.queue("count")
      f.session.removeQueued(a.id)
      f.session.sendNow(a.id).join()
      assertEquals(ThreadState.WORKING, f.state())
      f.session.stop()
      turn.join()
      assertEquals(listOf("long"), f.userMessages())
    }
  }
}
