package j3.ui.chat

import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.sessions.SwitchAgents
import j3.sessions.SwitchResult
import j3.sessions.ThreadSession
import j3.settings.SignIns
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A notice that asks for a sign-in opens the sign-in of the agent that asked, after any change of agent (finding 16 of #82). */
class SwitchSignInTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val model: ChatViewModel, val agents: SwitchAgents, val opened: List<Pair<String, String>>) {
    fun asks() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().filter { it.signIn }
    suspend fun to(agent: AgentDefinition) = assertEquals(SwitchResult.Done, session.switchAgent(agent, session.switchSeen(agent)!!))
  }

  /** A thread whose Claude Code answered its second message with a request for a sign-in. */
  private suspend fun asked(scope: CoroutineScope, gone: Set<String> = emptySet(), unoffered: Set<String> = emptySet()): Fixture {
    val store = ThreadStore()
    val agents = SwitchAgents()
    val id = store.create("/tmp", agents.claude.id, null, "Totals").id
    val session = ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
    session.send("first")
    agents.next.answer = { listOf(AgentEvent.Failed("Sign in", signIn = true)) }
    session.send("second")
    val opened = ArrayList<Pair<String, String>>()
    val signIns = SignIns(find = { if (it in gone) null else agents.byId(it) }, offered = { it !in unoffered }, open = { agent, name -> opened += agent to name })
    val model = ChatViewModel(id, store, session, "The name of the tab", agents.claude.modes, scope, signIns = signIns).loaded()
    return Fixture(store, id, session, model, agents, opened)
  }

  @Test
  fun `a sign-in notice of Claude Code opens Claude Code's sign-in after a switch, under its name, and one of Codex opens Codex's`() = withTempHome {
    agentTest { scope ->
      val f = asked(scope)
      assertEquals("claude-test", f.asks().single().agentId)
      f.to(f.agents.codex)
      // Also while the change waits for its first message.
      f.model.signIn(f.asks().single())
      assertEquals(listOf("claude-test" to "Claude Code"), f.opened)
      f.agents.next = SwitchAgents.Plan()
      f.session.send("go on")
      f.agents.next.answer = { listOf(AgentEvent.Failed("Sign in", signIn = true)) }
      f.session.send("more")
      val (claudes, codexs) = f.asks()
      assertTrue(f.model.canSignIn(claudes) && f.model.canSignIn(codexs))
      f.model.signIn(codexs)
      f.model.signIn(claudes)
      assertEquals(listOf("codex-test" to "Codex", "claude-test" to "Claude Code"), f.opened.drop(1))
    }
  }

  @Test
  fun `an old notice without an agent goes by its turn's agent, also while a switch waits`() = withTempHome {
    agentTest { scope ->
      val f = asked(scope)
      val old = f.asks().single().copy(agentId = null)
      f.store.append(f.id, old)
      f.model.signIn(old)
      f.to(f.agents.codex)
      f.model.signIn(old)
      f.agents.next = SwitchAgents.Plan()
      f.session.send("go on")
      f.model.signIn(old)
      assertEquals(List(3) { "claude-test" to "Claude Code" }, f.opened)
    }
  }

  @Test
  fun `an agent whose id leads to another agent since offers no sign-in`() = withTempHome {
    agentTest { scope ->
      val f = asked(scope)
      val other = SignIns(find = { f.agents.codex }, offered = { true }, open = { _, _ -> throw AssertionError("opened") })
      val model = ChatViewModel(f.id, f.store, f.session, "Claude Code", f.agents.claude.modes, scope, signIns = other).loaded()
      assertFalse(model.canSignIn(f.asks().single()))
      model.signIn(f.asks().single())
    }
  }

  @Test
  fun `an agent that is gone, or that has no sign-in, offers none`() = withTempHome {
    agentTest { scope ->
      for ((gone, unoffered) in listOf(setOf("claude-test") to emptySet(), emptySet<String>() to setOf("claude-test"))) {
        val f = asked(scope, gone, unoffered)
        assertFalse(f.model.canSignIn(f.asks().single()))
        f.to(f.agents.codex)
        assertFalse(f.model.canSignIn(f.asks().single()))
        f.model.signIn(f.asks().single())
        assertEquals(emptyList<Pair<String, String>>(), f.opened)
      }
    }
  }
}
