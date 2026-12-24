package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.threads.OwnName
import j3.threads.ThreadStore
import j3.withTempHome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.nio.file.Path

class ThreadRenameTurnTest {
  private fun simpleAgent(failStart: Boolean = false): AgentDefinition = AgentDefinition("custom:r", "R", learnsModes = true) {
    object : AgentConnection {
      override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
        if (failStart) error("boom")
        return SessionInfo("s1", emptyList(), null)
      }

      override fun prompt(text: String): Flow<AgentEvent> = flow {
        emit(AgentEvent.MessageChunk("ok"))
        emit(AgentEvent.TurnEnded("end_turn"))
      }

      override suspend fun answerPermission(requestId: String, choiceId: String?) {}
      override suspend fun selectModel(modelId: String) {}
      override suspend fun selectEffort(effortId: String) {}
      override suspend fun selectMode(modeId: String) = true
      override suspend fun cancel() {}
      override fun close() {}
    }
  }

  @Test
  fun `beginTurn keeps a user-given name and records the first line as automatic for later restore`() = withTempHome {
    agentTest { bg ->
      val store = ThreadStore()
      val t = store.create("/tmp", "custom:r", null, "New thread")
      store.setTitle(t.id, "My Custom Name")
      ThreadSession(t.id, store, simpleAgent(), bg).send("First prompt line")
      val after = store.get(t.id)!!
      assertEquals("My Custom Name", after.title)
      assertEquals(OwnName("My Custom Name", "First prompt line"), after.ownName)
      val restored = store.setTitle(t.id, "")!!
      assertEquals("First prompt line", restored.title)
    }
  }

  @Test
  fun `first message without user name sets title and queues nameToSend`() = withTempHome {
    agentTest { bg ->
      val store = ThreadStore()
      val t = store.create("/tmp", "custom:r", null, "New thread")
      ThreadSession(t.id, store, simpleAgent(), bg).send("Round totals per order")
      val after = store.get(t.id)!!
      assertEquals("Round totals per order", after.title)
      assertNotNull(after.nameToSend)
      assertEquals("Round totals per order", after.nameToSend?.text)
    }
  }

  @Test
  fun `beforeTurn preserves a user-given name when a start fails`() = withTempHome {
    agentTest { bg ->
      val store = ThreadStore()
      val t = store.create("/tmp", "custom:r", null, "New thread")
      store.setTitle(t.id, "Keep Me")
      ThreadSession(t.id, store, simpleAgent(failStart = true), bg).send("First line")
      val after = store.get(t.id)!!
      assertEquals("Keep Me", after.title)
      assertEquals("Keep Me", after.ownName?.shown)
    }
  }
}
