package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.settings.CustomAgent
import j3.threads.ThreadStore
import j3.withTempHome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

class ChangedCommandTest {
  private fun customAgent(cmd: List<String>, prompts: CopyOnWriteArrayList<String>): AgentDefinition =
    AgentDefinition("custom:mine", "My agent", learnsModes = true, custom = CustomAgent("custom:mine", "My agent", cmd)) {
      object : AgentConnection {
        override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
          SessionInfo("s-${cmd.joinToString("-")}", emptyList(), null, modeIds = listOf("default"), currentModeId = "default")

        override fun prompt(text: String): Flow<AgentEvent> = flow {
          prompts += text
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
  fun `a custom-agent thread records openingAs on first start and refuses to send when its command changes`() = withTempHome {
    agentTest { bg ->
      val store = ThreadStore()
      val prompts1 = CopyOnWriteArrayList<String>()
      val prompts2 = CopyOnWriteArrayList<String>()
      val v1 = customAgent(listOf("/opt/my-agent", "--v1"), prompts1)
      val v2 = customAgent(listOf("/opt/my-agent", "--v2"), prompts2)
      var current = v1

      val t = store.create("/tmp", v1.id, null, "New thread")
      assertNull(t.openingAs)

      val session = ThreadSession(t.id, store, v1, bg, currentAgent = { current })
      session.send("first")
      assertEquals(listOf("first"), prompts1.toList())
      val afterFirst = store.get(t.id)!!
      assertEquals(identityOf(v1), afterFirst.openingAs)

      // Change any part of the command: next message must NOT start v2.
      current = v2
      session.send("second")
      assertEquals(emptyList<String>(), prompts2.toList())
      assertEquals(SwitchProblem.Kind.CHANGED, session.switchProblem.value?.kind)
      assertNotNull(store.get(t.id)!!.openingAs)

      // Confirming via switchSeen + switchAgent writes the new openingAs disk-first, clears the strip, and allows the next message.
      val seen = session.switchSeen(v2)!!
      val switched = session.switchAgent(v2, seen)
      assertEquals(SwitchResult.Done, switched)
      assertEquals(identityOf(v2), store.get(t.id)!!.openingAs)
      assertNull(session.switchProblem.value)
      session.send("third")
      // Both the queued "second" (with handover) and "third" are delivered to v2 after confirmation.
      assertEquals(2, prompts2.size)
      assertEquals(true, prompts2.any { it.contains("second") })
      assertEquals(true, prompts2.any { it.endsWith("third") })
    }
  }
}
