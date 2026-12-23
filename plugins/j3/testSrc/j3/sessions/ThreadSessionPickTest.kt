package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.ModelChoice
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.threads.ThreadStore
import j3.withTempHome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Path

class ThreadSessionPickTest {
  @Test
  fun `a model and an effort picked while the agent starts are the ones the agent gets`() = withTempHome {
    agentTest { background ->
      val starting = java.util.concurrent.CountDownLatch(1)
      val letGo = java.util.concurrent.CountDownLatch(1)
      val told = java.util.concurrent.CopyOnWriteArrayList<String>()
      val models = listOf(ModelChoice("m1", "One"), ModelChoice("m2", "Two"))
      val efforts = listOf(ModelChoice("low", "Low"), ModelChoice("high", "High"))
      val fake = AgentDefinition("fake", "Fake") {
        object : AgentConnection {
          override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
            starting.countDown()
            kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) { letGo.await() }
            return SessionInfo("s", models, "m1", efforts, "low")
          }
          override fun prompt(text: String) = flow { told += "prompt"; emit(AgentEvent.TurnEnded("end_turn")) }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) { told += "model $modelId" }
          override suspend fun selectEffort(effortId: String) { told += "effort $effortId" }
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val store = ThreadStore()
      val id = store.create("/tmp", "fake", null, "New thread").id
      val session = ThreadSession(id, store, fake, background)
      val turn = launch { session.send("hello") }
      kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) { starting.await() }
      // Picked from the kept list while the agent starts: there is no connection to tell yet.
      session.selectModel("m2")
      session.selectEffort("high")
      letGo.countDown()
      turn.join()
      assertEquals("m2" to "high", store.get(id)!!.let { it.modelId to it.effortId })
      assertEquals(listOf("model m2", "effort high", "prompt"), told.toList())
    }
  }

  private fun refusing(told: MutableList<String>) = AgentDefinition("fake", "Fake") {
    object : AgentConnection {
      override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
        SessionInfo("s", listOf(ModelChoice("m1", "One"), ModelChoice("m2", "Two")), "m1", listOf(ModelChoice("low", "Low"), ModelChoice("high", "High")), "low")
      override fun prompt(text: String) = flow { told += "prompt"; emit(AgentEvent.TurnEnded("end_turn")) }
      override suspend fun answerPermission(requestId: String, choiceId: String?) {}
      override suspend fun selectModel(modelId: String) = throw IllegalStateException("no model")
      override suspend fun selectEffort(effortId: String) = throw IllegalStateException("no effort")
      override suspend fun selectMode(modeId: String) = true
      override suspend fun cancel() {}
      override fun close() {}
    }
  }

  @Test
  fun `a model the agent refuses does not fail the start`() = withTempHome {
    agentTest { background ->
      val told = java.util.concurrent.CopyOnWriteArrayList<String>()
      val store = ThreadStore()
      val id = store.create("/tmp", "fake", null, "New thread").id
      store.update(id) { it.copy(modelId = "m2", effortId = "high") }
      val session = ThreadSession(id, store, refusing(told), background)
      session.send("hello")
      assertEquals(listOf("prompt"), told.toList())
      assertEquals("m1" to "low", store.get(id)!!.let { it.modelId to it.effortId })
      assertEquals(
        listOf("Fake did not take the model Two. It runs One. It said: no model", "Fake did not take the effort High. It runs Low. It said: no effort"),
        store.transcript(id).filterIsInstance<j3.threads.TranscriptItem.Notice>().map { it.text },
      )
      // A pick made later is kept only when the agent takes it.
      session.selectModel("m2")
      assertEquals("m1", store.get(id)!!.modelId)
    }
  }

  @Test
  fun `a full ID that the picker showed by its name goes to the agent, also when its new list has a newer model there`() = withTempHome { home ->
    agentTest { background ->
      val known = j3.agents.KnownModels(home.resolve("agent-models.json"))
      known.put("claude", null, listOf(j3.agents.ModelChoice("opus", "Opus 5.6")), emptyList(), current = "opus")
      val told = java.util.concurrent.CopyOnWriteArrayList<String>()
      val agent = object : AgentConnection {
        override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
          val newer = listOf(ModelChoice("sonnet", "Sonnet 5.6"), ModelChoice("opus", "Opus 5.7"))
          // Another thread of the agent started meanwhile, and its list is the kept one now.
          known.put("claude", null, newer, emptyList(), current = "sonnet")
          return SessionInfo("s", newer, "sonnet")
        }
        override fun prompt(text: String): Flow<AgentEvent> = kotlinx.coroutines.flow.flowOf(AgentEvent.TurnEnded("end_turn"))
        override suspend fun answerPermission(requestId: String, choiceId: String?) {}
        override suspend fun selectModel(modelId: String) { told += modelId }
        override suspend fun selectEffort(effortId: String) {}
        override suspend fun selectMode(modeId: String) = true
        override suspend fun cancel() {}
        override fun close() {}
      }
      val store = ThreadStore()
      val id = store.create("/tmp", "claude", "claude-opus-5-6", "New thread").id
      ThreadSession(id, store, AgentDefinition("claude", "Claude Code") { agent }, background, knownModels = known).send("go")
      assertEquals(listOf("claude-opus-5-6"), told.toList())
      assertEquals("claude-opus-5-6", store.get(id)!!.modelId)
    }
  }
}
