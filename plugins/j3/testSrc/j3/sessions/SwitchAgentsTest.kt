package j3.sessions

import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.CodexFormsDev
import j3.threads.ThreadStore
import j3.threads.codexForms
import j3.withTempHome
import kotlinx.coroutines.flow.toList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/** The test agents of a change of agent do what their tests rely on. */
class SwitchAgentsTest {
  @Test
  fun `an agent records only what was claimed`() = agentTest { scope ->
    val agents = SwitchAgents()
    val agent = agents.codex.connect(scope) as SwitchAgents.Connection
    assertEquals(emptyList<AgentEvent>(), agent.prompt(Message("refused")) { false }.toList())
    assertEquals(2, agent.prompt(Message("sent")) { true }.toList().size)
    agent.steer(Message("also refused")) { false }
    assertEquals(listOf("sent"), agent.prompts.toList())
    assertEquals(listOf("refused", "sent"), agent.offered.toList())
    assertEquals(listOf("codex-test" to "sent"), agents.claimed.toList())
    assertEquals(j3.agents.SteerOutcome.INJECTED, agent.steer(Message("steered")))
    assertEquals(listOf("steered"), agent.steered.toList())
  }

  @Test
  fun `a resume that the test refuses gives a new session`() = agentTest { scope ->
    val agents = SwitchAgents()
    val first = agents.claude.connect(scope).start(Path.of("/tmp"))
    val again = agents.claude.connect(scope).start(Path.of("/tmp"), first.sessionId)
    assertEquals(first.sessionId to true, again.sessionId to again.resumed)
    agents.next = SwitchAgents.Plan().apply { resumes = { false } }
    val anew = agents.claude.connect(scope).start(Path.of("/tmp"), first.sessionId)
    assertNotEquals(first.sessionId, anew.sessionId)
    assertFalse(anew.resumed)
  }

  @Test
  fun `ended completes only when the test says so`() = agentTest { scope ->
    val agents = SwitchAgents().apply { next.endsAtClose = false }
    val agent = agents.claude.connect(scope) as SwitchAgents.Connection
    agent.close()
    assertTrue(agent.closed)
    assertFalse(agent.ended.isDone || agent.exited.isCompleted)
    agent.ended.complete(j3.agents.AgentEnd())
    assertTrue(agent.ended.isDone)
  }

  @Test
  fun `the hooks do nothing in the app`() = withTempHome {
    agentTest { scope ->
      val store = ThreadStore()
      val agents = SwitchAgents()
      val session = ThreadSession(store.create("/tmp", agents.claude.id, null, "New thread").id, store, agents.claude, scope)
      assertNull(session.switchSeams.at)
      for (step in SwitchStep.entries) session.switchSeams.reached(step)
      session.send("go")
      assertEquals(listOf(agents.claude.id to "go"), agents.claimed.toList())
    }
  }

  @Test
  fun `one agent has a Plan mode and the other has none`() {
    val agents = SwitchAgents()
    assertTrue(PermissionMode.PLAN in agents.claude.modes)
    assertFalse(PermissionMode.PLAN in agents.codex.modes)
  }

  @Test
  fun `an agent of a dev run can have the forms of Codex, whichever thread it is in`() {
    assertFalse(codexForms("replay-codex", "any"))
    CodexFormsDev.agents += "replay-codex"
    try {
      assertTrue(codexForms("replay-codex", "any"))
      assertFalse(codexForms("replay-claude", "any"))
    }
    finally {
      CodexFormsDev.agents -= "replay-codex"
    }
  }
}
