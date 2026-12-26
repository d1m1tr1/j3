package j3.ui.chat

import j3.agents.AgentState
import j3.agents.FileMark
import j3.agents.InstalledProgram
import j3.agents.ProgramFound
import j3.agents.Readiness
import j3.agents.agentTest
import j3.sessions.SwitchAgents
import j3.sessions.ThreadSession
import j3.settings.pickerHint
import j3.threads.ThreadStore
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A new thread while no agent can run (#90, Task 11d; board V12). */
class NoAgentTest {
  private fun there(id: String, version: String? = null, signedIn: Boolean? = null) =
    Readiness(id, ProgramFound.There(InstalledProgram(id, "/x/$id", "/x/$id", FileMark("/x/$id", 1, 1), located = false, script = false)), version, null, AgentState(true, null, signedIn, ""))
  private fun missing(id: String) = Readiness(id, ProgramFound.Missing, null, null, AgentState(false, null, null, ""))

  private class Fixture(val store: ThreadStore, val id: String, val model: ChatViewModel, val agents: SwitchAgents, val ready: MutableStateFlow<Map<String, Readiness>>, val hidden: MutableStateFlow<Set<String>>) {
    val state get() = model.state.value
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(5) }.also { check(condition()) { what } }
  }

  private suspend fun fixture(scope: CoroutineScope, standIn: Boolean = true, hidden: Set<String> = emptySet()): Fixture {
    val store = ThreadStore()
    val agents = SwitchAgents()
    val id = store.create("/tmp", agents.claude.id, null, "New thread", agentStandIn = standIn).id
    val session = ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
    val ready = MutableStateFlow(listOf(missing(agents.claude.id), missing(agents.codex.id)).associateBy { it.agentId })
    val off = MutableStateFlow(hidden)
    val model = ChatViewModel(id, store, session, "Claude Code", agents.claude.modes, scope, allAgents = { listOf(agents.claude, agents.codex) }, agentsThere = AgentsThere(ready, off)).loaded()
    return Fixture(store, id, model, agents, ready, off)
  }

  @Test
  fun `the list, the tab and Details name no agent either`() = withTempHome {
    val store = ThreadStore()
    val none = store.create("/tmp", "claude", "opus", "New thread", agentStandIn = true)
    val row = j3.ui.threadsPanelState(listOf(none), 0).groups.flatMap { it.rows }.single()
    assertEquals(listOf("", "No agent", null), listOf(row.agentId, row.agentName, row.model))
    assertNull(tabMarkOf(none))
    // An agent that was picked, or that answered already, is named.
    for (named in listOf(none.copy(agentStandIn = false), none.copy(sessionId = "s"))) {
      assertFalse(j3.ui.hasNoAgent(named))
      assertEquals("claude", j3.ui.threadsPanelState(listOf(named), 0).groups.flatMap { it.rows }.single().agentId)
      assertEquals("C", tabMarkOf(named)?.letter)
    }
  }

  @Test
  fun `Send asks for an agent, and what was typed stays`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      assertTrue(f.state.noAgent)
      assertNull(f.state.switchLine)
      // Whoever sends: nothing goes to the agent that only stands in.
      assertFalse(f.model.send("hello"))
      f.model.askForAgent()
      f.await("the line") { f.state.switchLine != null }
      assertEquals(noAgentLine(), f.state.switchLine)
      assertEquals("j3 needs an agent for this thread." to listOf(SwitchLink.INSTALL_AGENT), noAgentLine().let { it.text to it.links })
      assertTrue(f.agents.made.isEmpty())
      assertTrue(f.store.transcript(f.id).isEmpty())
    }
  }

  @Test
  fun `the first agent that is there and on answers by itself, and the line goes`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope, hidden = setOf("claude-test"))
      f.model.askForAgent()
      f.await("the line") { f.state.switchLine != null }
      // One that the user turned off is not taken.
      f.ready.value += "claude-test" to there("claude-test")
      delay(100)
      assertTrue(f.state.noAgent)
      f.ready.value += "codex-test" to there("codex-test", signedIn = false)
      f.await("Codex answers") { f.store.get(f.id)!!.agentId == "codex-test" && !f.state.noAgent }
      assertFalse(f.store.get(f.id)!!.agentStandIn)
      assertNull(f.state.switchLine)
      f.model.send("hello")
      f.await("it was asked") { f.agents.claimed.isNotEmpty() }
      assertEquals(listOf("codex-test" to "hello"), f.agents.claimed.toList())
    }
  }

  @Test
  fun `the stand-in itself can be the one that is installed`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.ready.value += "claude-test" to there("claude-test")
      f.await("Claude Code answers") { !f.store.get(f.id)!!.agentStandIn && !f.state.noAgent }
      assertEquals("claude-test", f.store.get(f.id)!!.agentId)
    }
  }

  @Test
  fun `an agent that the user chose, or that a thread had, stays though it is gone`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope, standIn = false)
      f.ready.value += "codex-test" to there("codex-test")
      delay(100)
      assertFalse(f.state.noAgent)
      assertEquals("claude-test", f.store.get(f.id)!!.agentId)
    }
  }

  @Test
  fun `a pick is a choice`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.model.setAgent("codex-test")
      f.await("Codex was picked") { f.store.get(f.id)!!.agentId == "codex-test" }
      assertFalse(f.store.get(f.id)!!.agentStandIn)
    }
  }

  @Test
  fun `a thread that has only a stand-in passes none on to the next new thread`() {
    val last = j3.threads.J3Thread("a", "New thread", "/code/app", "claude", null, sessionId = null, createdAt = 1, updatedAt = 1, agentStandIn = true)
    fun start(ready: List<Readiness>) = newThreadDefaults(listOf(last), null, setOf("claude", "codex"), isScratch = { false }, ready = ready.associateBy { it.agentId })
    assertEquals("claude" to false, start(emptyList()).let { it.agentId to it.agentChosen })
    assertEquals("codex" to true, start(listOf(missing("claude"), there("codex", "0.179.0"))).let { it.agentId to it.agentChosen })
    assertEquals("claude" to true, newThreadDefaults(listOf(last.copy(agentStandIn = false)), null, setOf("claude", "codex"), isScratch = { false }).let { it.agentId to it.agentChosen })
  }

  @Test
  fun `the hint names a missing sign-in first, then how many can be installed`() {
    val ids = listOf("claude", "opencode", "gemini", "copilot", "custom:a")
    fun hint(vararg ready: Readiness, none: Boolean = false, installs: (String) -> Boolean = { it != "custom:a" }) = pickerHint(ids, ready.associateBy { it.agentId }, none, installs)
    assertEquals("3 can be installed", hint(there("claude"), missing("opencode"), missing("gemini"), missing("copilot"), missing("custom:a")))
    assertEquals("1 needs sign-in", hint(there("claude"), there("opencode", signedIn = false), missing("gemini")))
    assertEquals("Install one", hint(missing("claude"), missing("gemini"), none = true))
    // Nothing that j3 can help with, and nothing known yet.
    assertNull(hint(missing("gemini")) { false })
    assertNull(hint(there("claude")))
  }

  @Test
  fun `an agent that the user turns on again answers`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope, hidden = setOf("codex-test"))
      f.ready.value += "codex-test" to there("codex-test")
      delay(100)
      assertTrue(f.state.noAgent)
      f.hidden.value = emptySet()
      f.await("Codex answers") { f.store.get(f.id)!!.agentId == "codex-test" && !f.state.noAgent }
    }
  }

  @Test
  fun `the agent that j3 takes never replaces the one that the user picked`() = withTempHome {
    agentTest { scope ->
      repeat(20) {
        val f = fixture(scope)
        // Both in the same moment: the pick is on its way when the other one is found.
        f.model.setAgent("codex-test")
        f.ready.value += "claude-test" to there("claude-test")
        f.await("the pick counts") { !f.store.get(f.id)!!.agentStandIn }
        delay(10)
        assertEquals("codex-test", f.store.get(f.id)!!.agentId)
      }
    }
  }
}
