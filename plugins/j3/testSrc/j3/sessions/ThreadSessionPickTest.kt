package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.ModelChoice
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.threads.ThreadStore
import j3.withTempHome
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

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
}
