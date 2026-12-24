package j3.ui.chat

import j3.agents.AGENT_GATE
import j3.agents.AgentState
import j3.agents.FileMark
import j3.agents.InstalledProgram
import j3.agents.ProgramChange
import j3.agents.ProgramFound
import j3.agents.ProgramProblem
import j3.agents.Readiness
import j3.agents.agentTest
import j3.sessions.SwitchAgents
import j3.sessions.ThreadSession
import j3.sessions.closeGate
import j3.settings.InstallAction
import j3.settings.InstallOf
import j3.settings.InstallRun
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** The install of an agent as the thread that needs it says it (#90, Task 11e; board V15). */
class InstallLineTest {
  private fun line(run: InstallRun, signedIn: Boolean? = null, signIn: Boolean = true, canUpdate: Boolean = true) =
    installLine(run, "claude", "Claude Code", "2.1.327", signedIn, signIn, canUpdate).let { listOf(it.mark, it.text, it.links, it.close) }
  private fun installed(version: String? = "2.1.357", tooOld: Boolean = false) = InstallRun.Installed(version, tooOld, on = true, exit = 0)

  @Test
  fun `each line is the one of Words md`() {
    assertEquals(listOf(InstallMark.RING, "Installing Claude Code…", listOf(InstallAction.OPEN_TERMINAL), false), line(InstallRun.Running(terminalShown = false)))
    assertEquals(listOf(InstallMark.RING, "Installing Claude Code…", emptyList<InstallAction>(), false), line(InstallRun.Running(terminalShown = true)))
    assertEquals(listOf(InstallMark.WARN, "j3 cannot see whether the installation has ended.", listOf(InstallAction.OPEN_TERMINAL, InstallAction.HAS_ENDED), false), line(InstallRun.Unseen(false)))
    assertEquals(listOf(InstallMark.BADGE, "Claude Code 2.1.357 is installed. Sign in, or send your message if you did that before.", listOf(InstallAction.SIGN_IN), true), line(installed()))
    assertEquals(listOf(InstallMark.BADGE, "Claude Code 2.1.357 is installed. Send your message.", emptyList<InstallAction>(), true), line(installed(), signedIn = true))
    assertEquals(listOf(InstallMark.BADGE, "Claude Code is installed. Send your message.", emptyList<InstallAction>(), true), line(installed(version = null), signIn = false))
    assertEquals(listOf(InstallMark.WARN, "The command ended, but j3 did not find Claude Code.", listOf(InstallAction.OPEN_TERMINAL, InstallAction.SETTINGS), true), line(InstallRun.NotThere(0)))
    assertEquals(listOf(InstallMark.WARN, "The installation did not finish (exit 1). The terminal says why.", listOf(InstallAction.OPEN_TERMINAL, InstallAction.TRY_AGAIN), true), line(InstallRun.NotThere(1)))
    assertEquals("The installation did not finish. The terminal says why.", line(InstallRun.NotThere(null))[1])
    assertEquals(listOf(InstallMark.WARN, "Claude Code 2.1.290 is installed, but too old for j3, which needs 2.1.327.", listOf(InstallAction.UPDATE), false), line(installed("2.1.290", tooOld = true)))
    assertEquals(listOf(InstallAction.HOW_TO_UPDATE), line(installed("2.1.290", tooOld = true), canUpdate = false)[2])
  }

  @Test
  fun `Install takes the place of How to install where j3 knows a command`() {
    val thread = j3.threads.J3Thread("a", "A", "/a", "claude", null, sessionId = null, createdAt = 1, updatedAt = 1)
    fun line(id: String) = switchLine(thread.copy(agentId = id), "X", j3.sessions.SwitchProblem(j3.sessions.SwitchProblem.Kind.NOT_INSTALLED, id), 0, false, idle = true, cut = false)!!
    assertEquals(listOf(SwitchLink.INSTALL, SwitchLink.SETTINGS), line("claude").links)
    assertEquals("Install…", linkWords(SwitchLink.INSTALL, line("claude")))
    assertEquals("How to install", linkWords(SwitchLink.INSTALL, line("grok")))
    // j3 knows no page either: the line of V5.
    assertEquals(listOf(SwitchLink.SETTINGS), line("custom:mine").links)
  }

  private companion object { val tests = java.util.concurrent.atomic.AtomicInteger() }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val model: ChatViewModel, val agents: SwitchAgents,
                        val runs: MutableStateFlow<Map<String, InstallOf>>, val ready: MutableStateFlow<Map<String, Readiness>>, val did: List<String>) {
    val state get() = model.state.value
    val agentId get() = store.get(id)!!.agentId
    fun says(run: InstallRun, number: Long = 1, of: String = agentId) { runs.value += of to InstallOf(number, run) }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(5) }.also { check(condition()) { what } }
    suspend fun line(part: String) = await(part) { state.installLine?.text?.contains(part) == true }
  }

  private suspend fun fixture(scope: CoroutineScope): Fixture {
    val number = tests.incrementAndGet()
    val store = ThreadStore()
    val agents = SwitchAgents("claude-install-$number", "codex-install-$number")
    val id = store.create("/tmp", agents.claude.id, null, "Totals").id
    val session = ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
    val runs = MutableStateFlow<Map<String, InstallOf>>(emptyMap())
    val ready = MutableStateFlow<Map<String, Readiness>>(emptyMap())
    val did = CopyOnWriteArrayList<String>()
    val installs = ThreadInstalls(runs, act = { action, agent, name, _ -> did += "$action $agent $name" }, open = { did += "open $it" }, signInOffered = { true })
    val model = ChatViewModel(id, store, session, "Claude Code", agents.claude.modes, scope, allAgents = { listOf(agents.claude, agents.codex) }, agentsThere = AgentsThere(ready, kotlinx.coroutines.flow.flowOf(emptySet())), installs = installs).loaded()
    return Fixture(store, id, session, model, agents, runs, ready, did)
  }

  /** The message met no program: it is back in the box, and the line says so. */
  private suspend fun Fixture.notInstalled() {
    agents.next = SwitchAgents.Plan().also { it.onStart = { throw ProgramProblem.notInstalled(agentId, "Claude Code") } }
    model.send("hello")
    await("the line of a failed start") { state.switchLine?.links?.contains(SwitchLink.SETTINGS) == true && !session.busy }
    agents.next = SwitchAgents.Plan()
  }

  @Test
  fun `the thread that needs the agent follows its install, sends nothing by itself, and the line goes with the next message`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.notInstalled()
      // Begun here, or in Settings: the thread follows.
      f.says(InstallRun.Running(terminalShown = false))
      f.line("Installing Claude Code…")
      f.model.installAction(InstallAction.OPEN_TERMINAL)
      f.says(InstallRun.Installed("2.1.357", false, true, 0))
      f.line("is installed. Sign in")
      f.model.installAction(InstallAction.SIGN_IN)
      assertEquals(listOf("OPEN_TERMINAL ${f.agentId} Claude Code", "SIGN_IN ${f.agentId} Claude Code"), f.did)
      delay(50)
      assertTrue(f.agents.claimed.isEmpty(), "nothing is sent by itself")
      f.ready.value += f.agentId to Readiness(f.agentId, ProgramFound.There(InstalledProgram(f.agentId, "/x", "/x", FileMark("/x", 1, 1), false, false)), "2.1.357", null, AgentState(true, null, true, ""))
      f.line("is installed. Send your message.")
      f.model.send("hello again")
      f.await("it went") { f.agents.claimed.size == 1 && !f.session.busy }
      f.await("the line is gone") { f.state.installLine == null }
      assertNull(f.state.switchLine)
    }
  }

  @Test
  fun `Try again opens the window and sends nothing, and the line that was closed gives way to the one of the failed start`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.notInstalled()
      f.says(InstallRun.Running(true))
      f.says(InstallRun.NotThere(1))
      f.line("did not finish (exit 1)")
      f.model.installAction(InstallAction.TRY_AGAIN)
      assertEquals(listOf("TRY_AGAIN ${f.agentId} Claude Code"), f.did)
      delay(50)
      assertTrue(f.agents.claimed.isEmpty())
      f.model.hideInstall()
      f.await("it is closed") { f.state.installLine == null }
      assertTrue(f.state.switchLine!!.links.contains(SwitchLink.INSTALL) || f.state.switchLine!!.links.contains(SwitchLink.SETTINGS))
      // A new try is a new line.
      f.says(InstallRun.Running(false), number = 2)
      f.line("Installing Claude Code…")
    }
  }

  @Test
  fun `a message that waits for the install keeps the line, and Stop ends the wait`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val hold = closeGate(f.agentId, ProgramChange.INSTALL)
      try {
        f.says(InstallRun.Running(terminalShown = false))
        delay(50)
        // Nothing of this thread needs it yet.
        assertNull(f.state.installLine)
        f.model.send("hello")
        f.line("Installing Claude Code…")
        assertEquals(listOf(InstallAction.OPEN_TERMINAL), f.state.installLine!!.links)
        f.says(InstallRun.Unseen(terminalShown = false))
        f.line("j3 cannot see whether")
        f.model.installAction(InstallAction.HAS_ENDED)
        assertEquals(listOf("HAS_ENDED ${f.agentId} Claude Code"), f.did)
        f.session.stop()
        f.await("the wait is over") { !f.session.busy }
        assertEquals("Stopped.", f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().last().text)
        assertTrue(f.agents.claimed.isEmpty())
      }
      finally { hold.end() }
      assertEquals(0, AGENT_GATE.held(f.agentId).turns)
    }
  }

  @Test
  fun `the message that waited goes when the install has ended, and takes the line with it`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val hold = closeGate(f.agentId, ProgramChange.INSTALL)
      f.says(InstallRun.Running(terminalShown = true))
      f.model.send("hello")
      f.line("Installing Claude Code…")
      f.says(InstallRun.Installed("2.1.357", false, true, 0))
      hold.end()
      f.await("it went") { f.agents.claimed.size == 1 && !f.session.busy }
      f.await("the line is gone") { f.state.installLine == null }
    }
  }

  @Test
  fun `a thread of another agent, and one that needs nothing, says nothing, and a change of agent takes the line`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.says(InstallRun.Running(false), of = f.agents.codex.id)
      f.says(InstallRun.Running(false))
      f.says(InstallRun.Installed("2.1.357", false, true, 0))
      delay(80)
      assertNull(f.state.installLine)
      f.notInstalled()
      f.says(InstallRun.Running(false), number = 2)
      f.line("Installing Claude Code…")
      f.model.setAgent(f.agents.codex.id)
      f.await("Codex answers, and it is not installed yet") { f.agentId == f.agents.codex.id && f.state.installLine == null }
    }
  }

  @Test
  fun `an install that is over is not said again when the thread comes back to its agent`() {
    val over = InstallOf(1, InstallRun.Installed("2.1.357", false, true, 0))
    val followed = FollowedInstall(null)
    assertEquals(InstallRun.Running(false), followed.shown(InstallOf(1, InstallRun.Running(false)), needs = true, running = false, agentId = "claude")?.run)
    assertEquals(over, followed.shown(over, needs = false, running = false, agentId = "claude"))
    // Codex was never installed by j3.
    assertNull(followed.shown(null, needs = false, running = false, agentId = "codex"))
    assertNull(followed.shown(over, needs = false, running = false, agentId = "claude"))
  }
}
