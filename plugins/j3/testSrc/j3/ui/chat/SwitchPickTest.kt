package j3.ui.chat

import j3.agents.AgentDefinition
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.sessions.SwitchAgents
import j3.sessions.ThreadSession
import j3.settings.CustomAgent
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** A pick of another agent in the picker: what it asks, what it does, and which agents it is not offered for (#82, S1). */
class SwitchPickTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val model: ChatViewModel, val agents: SwitchAgents, val asked: List<String>, val requests: List<ComposerRequest>) {
    val agent get() = store.get(id)!!.agentId
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. $agent, asked $asked, ${notices()}", e) }
    }
  }

  private suspend fun fixture(scope: CoroutineScope, talked: Boolean = true, extra: List<AgentDefinition> = emptyList(), answer: suspend (SwitchAsking) -> Unit = { it.press(it.question.value!!); it.over.await() }): Fixture {
    val store = ThreadStore()
    val agents = SwitchAgents()
    val all = listOf(agents.claude, agents.codex) + extra
    val id = store.create("/tmp", agents.claude.id, null, "Totals").id
    val session = ThreadSession(id, store, agents.claude, scope, currentAgent = { all.firstOrNull { a -> a.id == it } }, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
    if (talked) session.send("first")
    val asked = CopyOnWriteArrayList<String>()
    val requests = CopyOnWriteArrayList<ComposerRequest>()
    val listening = CompletableDeferred<Unit>()
    scope.launch { ComposerRequests.requests.onSubscription { listening.complete(Unit) }.collect { if (it.threadId == id) requests += ComposerRequests.takeLeft(id) ?: it } }
    listening.await()
    val model = ChatViewModel(id, store, session, "Claude Code", agents.claude.modes, scope, agents = all, askSwitch = SwitchAsker { asking, _ -> asked += asking.question.value!!.title; answer(asking) }).loaded()
    // The picker shows its rows once the thread was read.
    withTimeout(10_000) { while (model.state.value.newThread?.locked != talked) delay(5) }
    return Fixture(store, id, session, model, agents, asked, requests)
  }

  @Test
  fun `a pick in a thread with messages asks, and Switch changes the agent and puts the caret into the box`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      assertTrue(f.model.pickAgent("codex-test"))
      f.await("the agent is changed") { f.agent == "codex-test" && f.requests.any { it.focus } }
      assertEquals(listOf("Switch to Codex?"), f.asked)
      f.await("the view has it") { f.model.state.value.agentName == "Codex" }
    }
  }

  @Test
  fun `Cancel changes nothing and gives the focus back to the picker's button`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope, answer = { it.cancel() })
      assertTrue(f.model.pickAgent("codex-test"))
      f.await("the button has the focus") { f.requests.any { it.focusPicker } }
      assertEquals("claude-test" to emptyList<String>(), f.agent to f.notices())
      // It can be asked again.
      assertTrue(f.model.pickAgent("codex-test"))
      f.await("it asked again") { f.asked.size == 2 }
    }
  }

  @Test
  fun `the pick of the agent to go back to asks nothing, and an empty thread keeps its own way`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.model.pickAgent("codex-test")
      f.await("the agent is changed") { f.agent == "codex-test" && f.requests.any { it.focus } }
      assertTrue(f.model.pickAgent("claude-test"))
      f.await("it is back") { f.agent == "claude-test" && f.requests.count { it.focus } == 2 }
      assertEquals(1, f.asked.size)
      val g = fixture(scope, talked = false)
      assertFalse(g.model.pickAgent("codex-test"))
      g.await("the empty thread has it") { g.agent == "codex-test" }
      assertEquals(emptyList<String>() to 0, g.asked to g.store.get(g.id)!!.segment)
    }
  }

  @Test
  fun `a pick of a refused agent, of the thread's own, and a second pick while it asks do nothing`() = withTempHome {
    agentTest { scope ->
      val answered = CompletableDeferred<Unit>()
      val f = fixture(scope, answer = { answered.await(); it.cancel() })
      assertFalse(f.model.pickAgent("claude-test"))
      f.model.pickAgent("codex-test")
      f.await("it asks") { f.asked.size == 1 }
      f.model.pickAgent("codex-test")
      delay(50)
      assertEquals(1, f.asked.size)
      answered.complete(Unit)
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.PLAN) }
      f.await("the row is off") { f.model.state.value.refusedAgents.isNotEmpty() }
      assertFalse(f.model.pickAgent("codex-test"))
      assertEquals("claude-test", f.agent)
    }
  }

  @Test
  fun `an agent that cannot keep the thread's mode is refused with the reason, in Plan and in a review`() = withTempHome {
    agentTest { scope ->
      val mine = AgentDefinition("custom:mine", "My agent", learnsModes = true, custom = CustomAgent("custom:mine", "My agent", listOf("/opt/x"))) { error("not started") }
      val f = fixture(scope, extra = listOf(mine))
      assertEquals(emptyMap<String, String>(), f.model.state.value.refusedAgents)
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.PLAN) }
      f.await("both are off") { f.model.state.value.refusedAgents.size == 2 }
      assertEquals("Codex has no Plan mode. Leave Plan to switch.", f.model.state.value.refusedAgents["codex-test"])
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.SUPERVISED, reviewOf = j3.review.ReviewOf("x", "Totals", "")) }
      f.await("only the added one is off") { f.model.state.value.refusedAgents == mapOf("custom:mine" to "This review is read-only. j3 cannot make My agent keep that.") }
      f.store.update(f.id) { it.copy(reviewOf = null, state = ThreadState.SETTLED) }
      f.await("a settled thread changes to none") { f.model.state.value.refusedAgents["codex-test"] == "This thread is settled. Open it again to change its agent." }
    }
  }

  @Test
  fun `a change that is refused in the question is said in the thread`() = withTempHome {
    agentTest { scope ->
      lateinit var f: Fixture
      f = fixture(scope, answer = { f.store.update(f.id) { t -> t.copy(state = ThreadState.SETTLED) }; it.look() })
      f.model.pickAgent("codex-test")
      f.await("it is said") { "This thread is settled. Open it again to change its agent." in f.notices() }
      assertEquals("claude-test", f.agent)
    }
  }

  @Test
  fun `before the first message to the new agent a picked model is a wish that asks nothing`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.model.pickAgent("codex-test")
      f.await("the agent is changed") { f.agent == "codex-test" }
      f.model.selectModel("gpt-x", forAgent = "codex-test")
      f.await("the wish is kept") { f.store.get(f.id)!!.modelId == "gpt-x" }
      assertEquals(1 to 1, f.asked.size to f.agents.made.size)
      assertNull(f.store.get(f.id)!!.sessionId)
    }
  }
}
