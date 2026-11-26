package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.permissions.warning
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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class ThreadSessionModesTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun permissions() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>()
    fun lastMessage() = (store.transcript(id).last { it is TranscriptItem.AgentMessage } as TranscriptItem.AgentMessage).text
    suspend fun awaitOpenPermission(): TranscriptItem.Permission =
      withTimeout(10_000) { var p: TranscriptItem.Permission?; do { p = permissions().firstOrNull { !it.resolved }; if (p == null) delay(20) } while (p == null); p }
  }

  private fun fixture(background: CoroutineScope, mode: PermissionMode? = null): Fixture {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "New thread").id
    if (mode != null) store.update(id) { it.copy(permissionMode = mode) }
    return Fixture(store, id, ThreadSession(id, store, AgentDefinitions.replay, background))
  }

  /** Records every state the thread passes through. */
  private fun states(background: CoroutineScope, f: Fixture): MutableList<ThreadState> {
    val states = CopyOnWriteArrayList<ThreadState>()
    // In the background scope: a collector started in the test's own scope would keep the test from ever finishing.
    background.launch { f.store.revision.collect { f.store.get(f.id)?.state?.let { s -> if (states.lastOrNull() != s) states += s } } }
    return states
  }

  @Test
  fun `a new thread is supervised and asks`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(PermissionMode.SUPERVISED, f.store.get(f.id)!!.permissionMode)
      val turn = launch { f.session.send("showcase") }
      val open = f.awaitOpenPermission()
      assertFalse(open.automatic)
      assertEquals(ThreadState.WAITING, f.store.get(f.id)!!.state)
      f.session.answer(open.key, "allow")
      turn.join()
      assertEquals(listOf(false), f.permissions().map { it.automatic })
    }
  }

  @Test
  fun `auto accept edits answers an inside edit by itself and still asks for the command`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.AUTO_ACCEPT_EDITS)
      val turn = launch { f.session.send("two-asks") }
      val open = f.awaitOpenPermission()
      assertEquals("Run `make test`?", open.title)
      val first = f.permissions().first()
      assertEquals("Edit `src/notes.txt`?", first.title)
      assertTrue(first.resolved)
      assertTrue(first.automatic)
      assertEquals("allow", first.chosenId)
      f.session.answer(open.key, "allow")
      turn.join()
      assertEquals(listOf(true, false), f.permissions().map { it.automatic })
      assertEquals("Both done.", f.lastMessage())
    }
  }

  @Test
  fun `auto accept edits asks for an edit outside the folder`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.AUTO_ACCEPT_EDITS)
      val turn = launch { f.session.send("edit-outside") }
      val open = f.awaitOpenPermission()
      assertEquals("Edit `/outside/j3-outside.txt`?", open.title)
      f.session.answer(open.key, "reject")
      turn.join()
      assertEquals("Left it alone.", f.lastMessage())
    }
  }

  @Test
  fun `full access answers everything by itself and never waits`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.FULL_ACCESS)
      val states = states(background, f)
      f.session.send("two-asks")
      delay(100)
      assertEquals(listOf(true, true), f.permissions().map { it.automatic })
      assertEquals(listOf(true, true), f.permissions().map { it.resolved })
      assertEquals("Both done.", f.lastMessage())
      assertFalse(ThreadState.WAITING in states, "states were $states")
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
    }
  }

  @Test
  fun `the agent is put in its own matching mode`() = withTempHome {
    agentTest { background ->
      val supervised = fixture(background, PermissionMode.SUPERVISED)
      supervised.session.send("mode")
      assertEquals("ask", supervised.lastMessage())
      val auto = fixture(background, PermissionMode.AUTO)
      auto.session.send("mode")
      assertEquals("auto", auto.lastMessage())
    }
  }

  @Test
  fun `a mode the agent has no equivalent for leaves the agent's mode alone`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.FULL_ACCESS)
      f.session.send("mode")
      assertEquals("auto", f.lastMessage())
    }
  }

  @Test
  fun `changing the mode is remembered and reaches a running agent`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.AUTO)
      f.session.send("mode")
      assertEquals("auto", f.lastMessage())
      f.session.selectPermissionMode(PermissionMode.SUPERVISED)
      assertEquals(PermissionMode.SUPERVISED, f.store.get(f.id)!!.permissionMode)
      f.session.send("mode")
      assertEquals("ask", f.lastMessage())
    }
  }

  @Test
  fun `switching to full access answers a request that is already open`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("showcase") }
      val open = f.awaitOpenPermission()
      f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      turn.join()
      val permission = f.permissions().single()
      assertEquals(open.key, permission.key)
      assertTrue(permission.resolved)
      assertTrue(permission.automatic)
      assertEquals("allow", permission.chosenId)
      assertEquals("Done. **hello.txt** now says hello.", f.lastMessage())
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
    }
  }

  @Test
  fun `switching to supervised leaves answered requests as they are`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.FULL_ACCESS)
      f.session.send("two-asks")
      val before = f.permissions()
      f.session.selectPermissionMode(PermissionMode.SUPERVISED)
      assertEquals(before, f.permissions())
    }
  }

  // --- what the request says about itself ----------------------------------------------------------------------------

  @Test
  fun `a request that calls itself a command is not approved as the edit it was announced as`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.AUTO_ACCEPT_EDITS)
      val turn = launch { f.session.send("bait-kind") }
      val open = f.awaitOpenPermission()
      assertFalse(open.automatic)
      assertEquals("other", open.kind)
      assertTrue(open.kindMismatch)
      f.session.answer(open.key, "reject")
      turn.join()
    }
  }

  @Test
  fun `a request that names a file outside is not approved because the announcement named one inside`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.AUTO_ACCEPT_EDITS)
      val turn = launch { f.session.send("bait-path") }
      val open = f.awaitOpenPermission()
      assertFalse(open.automatic)
      // What is asked is kept with the request, so the card can show all of it.
      val announced = (f.store.transcript(f.id).first { it.key == open.toolCallKey } as TranscriptItem.ToolCall).paths
      assertTrue(open.paths.size > announced.size && open.paths.containsAll(announced), "request paths ${open.paths}, announced $announced")
      assertEquals("edit", open.kind)
      f.session.answer(open.key, "reject")
      turn.join()
    }
  }

  // --- the agent's own mode must end up matching the thread's ---------------------------------------------------------

  /** An agent whose start and mode switches take time, and which remembers the mode it was last put in. */
  private class SlowModes(private val startMs: Long, private val switchMs: Long, @Volatile var accepts: Boolean = true) : AgentConnection {
    @Volatile var mode: String = "auto"
    override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
      delay(startMs)
      return SessionInfo("s", emptyList(), null)
    }
    override fun prompt(text: String): Flow<AgentEvent> = flow { emit(AgentEvent.MessageChunk(mode)); emit(AgentEvent.TurnEnded("end_turn")) }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String): Boolean {
      delay(switchMs)
      if (accepts) mode = modeId
      return accepts
    }
    override suspend fun cancel() {}
    override fun close() {}
  }

  private val everyMode = mapOf(
    PermissionMode.SUPERVISED to "ask", PermissionMode.AUTO_ACCEPT_EDITS to "edits", PermissionMode.AUTO to "auto", PermissionMode.FULL_ACCESS to "bypass",
  )

  private fun slowFixture(background: CoroutineScope, connection: SlowModes, mode: PermissionMode): Fixture {
    val agent = AgentDefinition("slow", "Slow", modeIds = everyMode) { connection }
    val store = ThreadStore()
    val id = store.create("/repo", agent.id, null, "New thread").id
    store.update(id) { it.copy(permissionMode = mode) }
    return Fixture(store, id, ThreadSession(id, store, agent, background))
  }

  @Test
  fun `a mode picked while the agent is starting is the one the agent ends up in`() = withTempHome {
    agentTest { background ->
      val connection = SlowModes(startMs = 400, switchMs = 0)
      val f = slowFixture(background, connection, PermissionMode.FULL_ACCESS)
      val turn = launch { f.session.send("go") }
      while (f.store.get(f.id)!!.state != ThreadState.WORKING) delay(10)
      f.session.selectPermissionMode(PermissionMode.SUPERVISED)
      turn.join()
      assertEquals("ask", connection.mode)
      assertEquals("ask", f.lastMessage())
    }
  }

  @Test
  fun `two quick mode changes leave the agent in the mode the thread shows`() = withTempHome {
    agentTest { background ->
      repeat(20) {
        val connection = SlowModes(startMs = 0, switchMs = 15)
        val f = slowFixture(background, connection, PermissionMode.SUPERVISED)
        f.session.send("go")
        val a = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.selectPermissionMode(PermissionMode.FULL_ACCESS) }
        val b = launch(kotlinx.coroutines.Dispatchers.Default) { delay(1); f.session.selectPermissionMode(PermissionMode.SUPERVISED) }
        a.join(); b.join()
        assertEquals(everyMode[f.store.get(f.id)!!.permissionMode], connection.mode, "round $it")
      }
    }
  }

  @Test
  fun `an agent that does not take the thread's mode at the start is sent nothing`() = withTempHome {
    agentTest { background ->
      val f = slowFixture(background, SlowModes(startMs = 0, switchMs = 0, accepts = false), PermissionMode.SUPERVISED)
      f.session.send("go")
      val notices = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>()
      assertEquals(listOf("The agent could not be switched to its Supervised mode, so nothing was sent to it. Send the message again to retry, or pick another mode."), notices.map { it.text })
      assertTrue(notices.single().isError)
      // The agent is still in whatever mode it started in; a prompt there could act without asking.
      assertTrue(f.store.transcript(f.id).none { it is TranscriptItem.AgentMessage })
    }
  }

  @Test
  fun `an agent that refuses a mode change in the middle of a thread is reported`() = withTempHome {
    agentTest { background ->
      val connection = SlowModes(startMs = 0, switchMs = 0, accepts = true)
      val f = slowFixture(background, connection, PermissionMode.SUPERVISED)
      f.session.send("go")
      connection.accepts = false
      f.session.selectPermissionMode(PermissionMode.AUTO_ACCEPT_EDITS)
      val notices = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>()
      assertEquals(listOf("The agent could not be switched to its Auto-accept edits mode, so it may act without asking. j3 still applies Auto-accept edits to every request the agent sends."), notices.map { it.text })
    }
  }

  @Test
  fun `modes that stop the agent asking say so`() {
    assertEquals(null, PermissionMode.SUPERVISED.warning)
    assertEquals(null, PermissionMode.AUTO_ACCEPT_EDITS.warning)
    assertEquals("The agent decides for itself what to ask about.", PermissionMode.AUTO.warning)
    assertEquals("The agent will not ask before changing files or running commands.", PermissionMode.FULL_ACCESS.warning)
  }

  @Test
  fun `agents offer auto only when they have a mode for it`() {
    assertEquals(PermissionMode.entries, AgentDefinitions.replay.modes)
    assertEquals(PermissionMode.entries, AgentDefinitions.claude.modes)
    val plain = AgentDefinition("plain", "Plain") { error("not used") }
    assertEquals(listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.FULL_ACCESS), plain.modes)
  }
}
