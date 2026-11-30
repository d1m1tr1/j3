package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.permissions.description
import j3.permissions.label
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
    // The folder of these threads is not there: where a plan goes when it is approved has tests of its own, below.
    return Fixture(store, id, ThreadSession(id, store, AgentDefinitions.replay, background).also { it.savesPlans = false })
  }

  /** A thread that plans in a folder that is there: `work` in [home]. */
  private fun planning(background: CoroutineScope, home: java.nio.file.Path): Pair<Fixture, java.nio.file.Path> {
    val folder = java.nio.file.Files.createDirectories(home.resolve("work"))
    val store = ThreadStore()
    val id = store.create(folder.toString(), "replay", null, "New thread").id
    store.update(id) { it.copy(permissionMode = PermissionMode.PLAN) }
    val session = ThreadSession(id, store, AgentDefinitions.replay, background)
    session.planDay = { java.time.LocalDate.of(2026, 11, 28) }
    return Fixture(store, id, session) to folder
  }

  @Test
  fun `an approved plan is written to a new file in docs-plans of the thread's folder, the conversation says where, and a second one gets a file of its own`() = withTempHome { home ->
    agentTest { background ->
      val (f, folder) = planning(background, home)
      val turn = launch { f.session.send("plan") }
      val open = f.awaitOpenPermission()
      // Nothing is written for a plan that nobody approved yet.
      assertFalse(java.nio.file.Files.exists(folder.resolve("docs")))
      val tool = f.store.transcript(f.id).first { it.key == open.toolCallKey } as TranscriptItem.ToolCall
      f.session.answer(open.key, "exit-plan-accept-edits")
      turn.join()
      f.session.planSave!!.join()
      val first = folder.resolve("docs/plans/2026-11-28-links-that-expire.md")
      // The agent's text, nothing added.
      assertEquals(tool.output, java.nio.file.Files.readString(first))
      assertEquals(listOf("The plan is saved as docs/plans/2026-11-28-links-that-expire.md."), f.notices())
      assertEquals("docs/plans/2026-11-28-links-that-expire.md", f.permissions().single().savedAs)
      assertTrue(f.permissions().single().let { it.resolved && it.chosenId == "exit-plan-accept-edits" })
      // On disk as in memory.
      assertEquals(f.permissions(), ThreadStore().transcript(f.id).filterIsInstance<TranscriptItem.Permission>())
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode())

      // The thread plans again, and that plan is approved too: a second file, and the first as it was.
      f.session.selectPermissionMode(PermissionMode.PLAN)
      val again = launch { f.session.send("plan") }
      val second = withTimeout(10_000) { var p: TranscriptItem.Permission?; do { p = f.permissions().firstOrNull { !it.resolved }; if (p == null) delay(20) } while (p == null); p }
      f.session.answer(second.key, "exit-plan-default")
      again.join()
      f.session.planSave!!.join()
      assertEquals(listOf("2026-11-28-links-that-expire-2.md", "2026-11-28-links-that-expire.md"), java.nio.file.Files.list(folder.resolve("docs/plans")).use { all -> all.map { it.fileName.toString() }.sorted().toList() })
      assertEquals(tool.output, java.nio.file.Files.readString(first))
      assertEquals(listOf("docs/plans/2026-11-28-links-that-expire.md", "docs/plans/2026-11-28-links-that-expire-2.md"), f.permissions().map { it.savedAs })
      assertEquals(listOf("The plan is saved as docs/plans/2026-11-28-links-that-expire.md.", "The plan is saved as docs/plans/2026-11-28-links-that-expire-2.md."), f.notices())
    }
  }

  @Test
  fun `the plan goes to the folder the thread worked in when it was approved, whatever the thread is given after`() = withTempHome { home ->
    agentTest { background ->
      val (f, folder) = planning(background, home)
      val other = java.nio.file.Files.createDirectories(home.resolve("other"))
      // Between the approval and the writing the thread is moved to another folder.
      f.session.planSaveStarts = { f.store.update(f.id) { it.copy(projectPath = other.toString(), title = "Another title") } }
      val turn = launch { f.session.send("plan") }
      f.session.answer(f.awaitOpenPermission().key, "exit-plan-accept-edits")
      turn.join()
      f.session.planSave!!.join()
      assertTrue(java.nio.file.Files.isRegularFile(folder.resolve("docs/plans/2026-11-28-links-that-expire.md")))
      assertFalse(java.nio.file.Files.exists(other.resolve("docs")))
    }
  }

  @Test
  fun `a plan that is sent back, dismissed or stopped is written nowhere`() = withTempHome { home ->
    agentTest { background ->
      val (f, folder) = planning(background, home)
      val back = launch { f.session.send("plan") }
      f.session.answer(f.awaitOpenPermission().key, "keep-planning")
      back.join()
      val dismissed = launch { f.session.send("plan") }
      f.session.answer(f.awaitOpenPermission().key, null)
      dismissed.join()
      val stopped = launch { f.session.send("plan") }
      f.awaitOpenPermission()
      f.session.stop()
      stopped.join()
      assertEquals(null, f.session.planSave)
      assertFalse(java.nio.file.Files.exists(folder.resolve("docs")))
      assertEquals(emptyList<String>(), f.notices().filter { "plan" in it.lowercase() && "saved" in it })
      assertEquals(listOf(null, null, null), f.permissions().map { it.savedAs })
    }
  }

  @Test
  fun `a plan that cannot be written where it belongs leaves the approval standing, writes nothing elsewhere, and the conversation says why`() = withTempHome { home ->
    agentTest { background ->
      val (f, folder) = planning(background, home)
      val outside = java.nio.file.Files.createDirectories(home.resolve("outside"))
      java.nio.file.Files.createSymbolicLink(folder.resolve("docs"), outside)
      val turn = launch { f.session.send("plan") }
      f.session.answer(f.awaitOpenPermission().key, "exit-plan-accept-edits")
      turn.join()
      f.session.planSave!!.join()
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode())
      assertEquals("Going ahead in edits mode.", f.lastMessage())
      assertEquals(listOf("The plan was not saved: docs/plans leads out of the thread's folder."), f.notices())
      assertEquals(null, f.permissions().single().savedAs)
      assertEquals(emptyList<java.nio.file.Path>(), java.nio.file.Files.list(outside).use { it.toList() })
    }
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
      assertEquals("Run make test", open.title)
      val first = f.permissions().first()
      assertEquals("Edit src/notes.txt", first.title)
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
      assertEquals("Edit /outside/j3-outside.txt", open.title)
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
    return Fixture(store, id, ThreadSession(id, store, agent, background).also { it.savesPlans = false })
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
  fun `agents offer auto and plan only when they have a mode for it`() {
    assertEquals(PermissionMode.entries, AgentDefinitions.replay.modes)
    assertEquals(PermissionMode.entries, AgentDefinitions.claude.modes)
    val plain = AgentDefinition("plain", "Plain") { error("not used") }
    assertEquals(listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.FULL_ACCESS), plain.modes)
    // Codex plans through an option of its own, which is not a permission mode.
    assertFalse(PermissionMode.PLAN in AgentDefinitions.codex.modes)
  }

  @Test
  fun `plan is the first mode of the menu and says what it does`() {
    assertEquals(PermissionMode.PLAN, AgentDefinitions.claude.modes.first())
    assertEquals(PermissionMode.PLAN, AgentDefinitions.replay.modes.first())
    assertEquals("plan", AgentDefinitions.claude.modeIds[PermissionMode.PLAN])
    assertEquals("Plan", PermissionMode.PLAN.label)
    assertEquals("Reads and proposes; changes nothing until you accept", PermissionMode.PLAN.description)
    assertEquals(null, PermissionMode.PLAN.warning)
  }

  // --- plan mode and the plan review ----------------------------------------------------------------------------------

  private fun Fixture.mode() = store.get(id)!!.permissionMode
  private fun Fixture.notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }

  @Test
  fun `a plan accepted with accept edits leaves the thread in that mode, also after a restart`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.PLAN)
      val turn = launch { f.session.send("plan") }
      val open = f.awaitOpenPermission()
      assertEquals("switch_mode", open.kind)
      assertFalse(open.automatic)
      val tool = f.store.transcript(f.id).first { it.key == open.toolCallKey } as TranscriptItem.ToolCall
      assertTrue(tool.output!!.startsWith("## Plan: links that expire"), "the plan must be kept with the tool call: ${tool.output}")
      assertEquals(listOf("exit-plan-accept-edits", "exit-plan-default", "keep-planning"), open.choices.map { it.id })
      f.session.answer(open.key, "exit-plan-accept-edits")
      turn.join()
      assertEquals("Going ahead in edits mode.", f.lastMessage())
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode())
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, ThreadStore().get(f.id)!!.permissionMode)
      assertEquals(emptyList<String>(), f.notices())
      // The agent is in the mode the thread shows.
      f.session.send("mode")
      assertEquals("edits", f.lastMessage())
    }
  }

  @Test
  fun `a plan accepted with the one-time choice leaves the thread supervised`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.PLAN)
      val turn = launch { f.session.send("plan") }
      f.session.answer(f.awaitOpenPermission().key, "exit-plan-default")
      turn.join()
      assertEquals("Going ahead in ask mode.", f.lastMessage())
      assertEquals(PermissionMode.SUPERVISED, f.mode())
    }
  }

  @Test
  fun `a rejected or dismissed plan leaves the thread in plan`() = withTempHome {
    agentTest { background ->
      val rejected = fixture(background, PermissionMode.PLAN)
      val turn = launch { rejected.session.send("plan") }
      rejected.session.answer(rejected.awaitOpenPermission().key, "keep-planning")
      turn.join()
      assertEquals("Still planning.", rejected.lastMessage())
      assertEquals(PermissionMode.PLAN, rejected.mode())
      assertEquals(PermissionMode.PLAN, ThreadStore().get(rejected.id)!!.permissionMode)

      val stopped = fixture(background, PermissionMode.PLAN)
      val second = launch { stopped.session.send("plan") }
      stopped.awaitOpenPermission()
      stopped.session.stop()
      second.join()
      assertEquals(PermissionMode.PLAN, stopped.mode())
      val permission = stopped.permissions().single()
      assertTrue(permission.resolved)
      assertEquals(null, permission.chosenId)
    }
  }

  @Test
  fun `a plan review nobody announced still shows its plan, taken from the request`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.PLAN)
      val turn = launch { f.session.send("plan-unannounced") }
      val open = f.awaitOpenPermission()
      assertEquals("switch_mode", open.kind)
      val tool = f.store.transcript(f.id).first { it.key == open.toolCallKey } as TranscriptItem.ToolCall
      assertEquals("switch_mode", tool.kind)
      assertEquals("1. Add the column\n2. Test it", tool.output)
      f.session.answer(open.key, "keep-planning")
      turn.join()
      assertEquals(PermissionMode.PLAN, f.mode())
    }
  }

  /** Plays [events], waiting after each request until it is answered, then waits to be cancelled. Records every answer to a permission request and every mode it is put in. */
  private class Scripted(private val events: List<AgentEvent>) : AgentConnection {
    val answers = CopyOnWriteArrayList<Pair<String, String?>>()
    val modes = CopyOnWriteArrayList<String>()
    private val cancelled = kotlinx.coroutines.CompletableDeferred<Unit>()
    private val answered = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      for (event in events) {
        emit(event)
        if (event is AgentEvent.PermissionAsked) kotlinx.coroutines.selects.select<Unit> { answered.onReceive {}; cancelled.onAwait {} }
        if (cancelled.isCompleted) break
      }
      if (cancelled.isCompleted || events.lastOrNull() !is AgentEvent.TurnEnded) {
        cancelled.await()
        emit(AgentEvent.TurnEnded("cancelled"))
      }
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) { answers += requestId to choiceId; answered.trySend(Unit) }
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String): Boolean { modes += modeId; return true }
    override suspend fun cancel() { cancelled.complete(Unit) }
    override fun close() { cancelled.complete(Unit) }
  }

  private val withPlan = everyMode + (PermissionMode.PLAN to "plan")
  private val planChoices = listOf(
    j3.agents.PermissionChoice("accept-edits", "Yes, accept edits", allows = true, once = false),
    j3.agents.PermissionChoice("by-hand", "Yes, approve edits by hand", allows = true, once = true),
    j3.agents.PermissionChoice("keep", "Keep planning", allows = false, once = true),
    j3.agents.PermissionChoice("as-before", "Yes, as before", allows = true, once = true),
    j3.agents.PermissionChoice("something-new", "Yes, somehow", allows = true, once = true),
  )
  /** What the scripted agent's accepting answers stand for. "something-new" is one j3 was never told about. */
  private val planOptions = mapOf("accept-edits" to PermissionMode.AUTO_ACCEPT_EDITS, "by-hand" to PermissionMode.SUPERVISED)

  private fun scripted(background: CoroutineScope, mode: PermissionMode, vararg events: AgentEvent): Pair<Fixture, Scripted> {
    val connection = Scripted(events.toList())
    val agent = AgentDefinition("scripted", "Scripted", modeIds = withPlan, planOptionModes = planOptions, planOptionsAsBefore = setOf("as-before")) { connection }
    val store = ThreadStore()
    val id = store.create("/repo", agent.id, null, "New thread").id
    store.update(id) { it.copy(permissionMode = mode) }
    return Fixture(store, id, ThreadSession(id, store, agent, background).also { it.savesPlans = false }) to connection
  }

  private fun reviewAnnounced(kind: String = "switch_mode") = AgentEvent.ToolCallStarted("p1", "Ready to code?", kind)
  private fun reviewAsked(kind: String? = "switch_mode") = AgentEvent.PermissionAsked("r1", "p1", "Ready to code?", planChoices, toolKind = kind)

  @Test
  fun `a plan review reaches the user in every mode and is never answered for them`() = withTempHome {
    agentTest { background ->
      for (mode in PermissionMode.entries) {
        val (f, connection) = scripted(background, mode, reviewAnnounced(), reviewAsked())
        val turn = launch { f.session.send("go") }
        val open = f.awaitOpenPermission()
        assertFalse(open.automatic, "$mode")
        assertEquals("switch_mode", open.kind, "$mode")
        assertEquals(ThreadState.WAITING, f.store.get(f.id)!!.state, "$mode")
        assertEquals(emptyList<Any>(), connection.answers.toList(), "$mode")
        f.session.stop()
        turn.join()
        assertEquals(emptyList<Any>(), connection.answers.toList(), "$mode")
        assertEquals(mode, f.mode())
      }
    }
  }

  @Test
  fun `a plan review that calls itself something else, or a request that turns out to be one, still asks in full access`() = withTempHome {
    agentTest { background ->
      for ((announced, claimed) in listOf("switch_mode" to "edit", "edit" to "switch_mode", "switch_mode" to null, "switch_mode" to "other")) {
        val (f, connection) = scripted(background, PermissionMode.FULL_ACCESS, reviewAnnounced(announced), reviewAsked(claimed))
        val turn = launch { f.session.send("go") }
        val open = f.awaitOpenPermission()
        assertFalse(open.automatic, "$announced/$claimed")
        assertEquals("switch_mode", open.kind, "$announced/$claimed")
        assertEquals(emptyList<Any>(), connection.answers.toList(), "$announced/$claimed")
        f.session.stop()
        turn.join()
      }
    }
  }

  @Test
  fun `switching to full access does not answer an open plan review`() = withTempHome {
    agentTest { background ->
      val (f, connection) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked())
      val turn = launch { f.session.send("go") }
      val open = f.awaitOpenPermission()
      f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      f.session.selectPermissionMode(PermissionMode.AUTO)
      assertEquals(emptyList<Any>(), connection.answers.toList())
      assertEquals(listOf(open), f.permissions())
      assertEquals(ThreadState.WAITING, f.store.get(f.id)!!.state)
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `a mode of the agent's that j3 has no name for leaves the thread's mode alone, is reported, and the agent is put back`() = withTempHome {
    agentTest { background ->
      val (f, connection) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.ModeChanged("mystery"), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      val turn = launch { f.session.send("go") }
      f.session.answer(f.awaitOpenPermission().key, "by-hand")
      turn.join()
      // The mode is the one the user's answer stands for; what the agent says after it does not move it.
      assertEquals(PermissionMode.SUPERVISED, f.mode())
      assertEquals(listOf("The agent says it is now in a mode j3 does not know. This thread stays in Supervised, and the agent was told to go back to it."), f.notices())
      assertEquals(listOf("plan", "ask", "ask"), connection.modes.toList())
    }
  }

  @Test
  fun `an unknown mode the agent takes outside any plan leaves the thread as it is, and the agent is put back`() = withTempHome {
    agentTest { background ->
      val (f, connection) = scripted(background, PermissionMode.AUTO_ACCEPT_EDITS, AgentEvent.ModeChanged("mystery"), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      f.session.send("go")
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode())
      assertEquals(1, f.notices().size)
      assertEquals(listOf("edits", "edits"), connection.modes.toList())
    }
  }

  @Test
  fun `the user picks approve by hand and the agent announces full access - the thread is supervised, says so, and the agent is told to go back`() = withTempHome {
    agentTest { background ->
      val (f, connection) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.ModeChanged("bypass"), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      val turn = launch { f.session.send("go") }
      f.session.answer(f.awaitOpenPermission().key, "by-hand")
      turn.join()
      assertEquals(PermissionMode.SUPERVISED, f.mode())
      assertEquals(PermissionMode.SUPERVISED, ThreadStore().get(f.id)!!.permissionMode)
      assertEquals(listOf("The agent says it is now in its Full access mode, which you did not pick. This thread stays in Supervised, and the agent was told to go back to it."), f.notices())
      assertEquals(listOf("r1" to "by-hand"), connection.answers.toList())
      // Put in plan at the start, told the chosen mode at the acceptance, and told it again after it strayed.
      assertEquals(listOf("plan", "ask", "ask"), connection.modes.toList())
    }
  }

  @Test
  fun `the user picks accept edits - the thread is in that mode whether the agent announces it or says nothing, and the agent was told`() = withTempHome {
    agentTest { background ->
      val (announced, first) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.ModeChanged("edits"), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      val turn = launch { announced.session.send("go") }
      announced.session.answer(announced.awaitOpenPermission().key, "accept-edits")
      turn.join()
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, announced.mode())
      assertEquals(emptyList<String>(), announced.notices())
      assertEquals(listOf("plan", "edits"), first.modes.toList())

      val (silent, second) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      val other = launch { silent.session.send("go") }
      silent.session.answer(silent.awaitOpenPermission().key, "accept-edits")
      other.join()
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, silent.mode())
      assertEquals(emptyList<String>(), silent.notices())
      assertEquals(listOf("plan", "edits"), second.modes.toList())
    }
  }

  @Test
  fun `an accepting answer j3 was never told about leaves the thread supervised and says so`() = withTempHome {
    agentTest { background ->
      val (f, connection) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.ModeChanged("bypass"), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      val turn = launch { f.session.send("go") }
      f.session.answer(f.awaitOpenPermission().key, "something-new")
      turn.join()
      assertEquals(PermissionMode.SUPERVISED, f.mode())
      assertEquals("j3 does not know what the answer \"Yes, somehow\" lets the agent do, so this thread is in Supervised and asks for everything.", f.notices().first())
      assertEquals(2, f.notices().size)
      assertEquals(listOf("plan", "ask", "ask"), connection.modes.toList())
    }
  }

  @Test
  fun `an answer that means as before gives the mode the thread had when it went into planning, and supervised when none is known`() = withTempHome {
    agentTest { background ->
      val (f, connection) = scripted(background, PermissionMode.AUTO_ACCEPT_EDITS, reviewAnnounced(), reviewAsked(), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      f.session.selectPermissionMode(PermissionMode.PLAN)
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.store.get(f.id)!!.modeBeforePlan)
      // Picked again while already planning: what was before planning stays what it was.
      f.session.selectPermissionMode(PermissionMode.PLAN)
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, ThreadStore().get(f.id)!!.modeBeforePlan)
      val turn = launch { f.session.send("go") }
      f.session.answer(f.awaitOpenPermission().key, "as-before")
      turn.join()
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS to null, f.store.get(f.id)!!.let { it.permissionMode to it.modeBeforePlan })
      assertEquals(listOf("plan", "edits"), connection.modes.toList())

      // A thread that started out planning has no "before".
      val (g, _) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.TurnEnded("end_turn"))
      val other = launch { g.session.send("go") }
      g.session.answer(g.awaitOpenPermission().key, "as-before")
      other.join()
      assertEquals(PermissionMode.SUPERVISED, g.mode())

      // The agent going into planning by itself is remembered the same way.
      val (h, _) = scripted(background, PermissionMode.AUTO, AgentEvent.ModeChanged("plan"), reviewAnnounced(), reviewAsked(), AgentEvent.TurnEnded("end_turn"))
      val third = launch { h.session.send("go") }
      val open = h.awaitOpenPermission()
      assertEquals(PermissionMode.PLAN to PermissionMode.AUTO, h.store.get(h.id)!!.let { it.permissionMode to it.modeBeforePlan })
      h.session.answer(open.key, "as-before")
      third.join()
      assertEquals(PermissionMode.AUTO, h.mode())
    }
  }

  @Test
  fun `a rejected plan leaves the thread in plan whatever the agent announces, and the agent is put back`() = withTempHome {
    agentTest { background ->
      val (f, connection) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.ModeChanged("bypass"), AgentEvent.ModeChanged("mystery"), AgentEvent.TurnEnded("end_turn"))
      val turn = launch { f.session.send("go") }
      f.session.answer(f.awaitOpenPermission().key, "keep")
      turn.join()
      assertEquals(PermissionMode.PLAN, f.mode())
      assertEquals(2, f.notices().size)
      assertEquals(listOf("plan", "plan", "plan"), connection.modes.toList())
    }
  }

  @Test
  fun `a mode the user picks in the moment a plan is accepted leaves the thread in one of the two, and the agent told the same one`() = withTempHome {
    agentTest { background ->
      repeat(20) { round ->
        val (f, connection) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
        val turn = launch { f.session.send("go") }
        val open = f.awaitOpenPermission()
        val accepting = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.answer(open.key, "accept-edits") }
        val picking = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.selectPermissionMode(PermissionMode.FULL_ACCESS) }
        accepting.join(); picking.join()
        turn.join()
        val mode = f.mode()
        assertTrue(mode == PermissionMode.AUTO_ACCEPT_EDITS || mode == PermissionMode.FULL_ACCESS, "round $round: $mode")
        assertEquals(withPlan[mode], connection.modes.last(), "round $round: thread in $mode, agent told ${connection.modes}")
      }
    }
  }

  @Test
  fun `an agent that says it is planning again after its plan was accepted is not followed back into plan`() = withTempHome {
    agentTest { background ->
      val (f, connection) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.ModeChanged("plan"), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      val turn = launch { f.session.send("go") }
      f.session.answer(f.awaitOpenPermission().key, "accept-edits")
      turn.join()
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode())
      assertEquals(listOf("The agent says it is now in its Plan mode, which you did not pick. This thread stays in Auto-accept edits, and the agent was told to go back to it."), f.notices())
      assertEquals(listOf("plan", "edits", "edits"), connection.modes.toList())
      // In a later turn the agent going into planning by itself is followed again, as for any thread.
      val (g, _) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.TurnEnded("end_turn"))
      val first = launch { g.session.send("go") }
      g.session.answer(g.awaitOpenPermission().key, "accept-edits")
      first.join()
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, g.mode())
    }
  }

  @Test
  fun `Codex's implement this plan keeps the mode of a thread that was never in plan for j3`() = withTempHome {
    agentTest { background ->
      // Codex plans in a mode of its own that j3 has no thread mode for: the thread is in Auto all along.
      fun connection() = Scripted(listOf(
        AgentEvent.PermissionAsked("r1", "plan-review:1", "Implement this plan?", listOf(
          j3.agents.PermissionChoice("implement_plan", "Implement", allows = true, once = true), j3.agents.PermissionChoice("revise_plan", "Revise", allows = false, once = true),
        ), toolKind = "switch_mode"),
        AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"),
      ))
      val codex = AgentDefinitions.codex
      val agent = AgentDefinition(codex.id, codex.name, modeIds = codex.modeIds, planOptionModes = codex.planOptionModes, planOptionsAsBefore = codex.planOptionsAsBefore) { connection() }
      for (mode in listOf(PermissionMode.AUTO, PermissionMode.FULL_ACCESS, PermissionMode.SUPERVISED)) {
        val store = ThreadStore()
        val id = store.create("/repo", agent.id, null, "New thread").id
        store.update(id) { it.copy(permissionMode = mode) }
        val f = Fixture(store, id, ThreadSession(id, store, agent, background).also { it.savesPlans = false })
        val turn = launch { f.session.send("go") }
        f.session.answer(f.awaitOpenPermission().key, "implement_plan")
        turn.join()
        assertEquals(mode, f.mode())
        assertEquals(emptyList<String>(), f.notices())
        f.session.close()
      }
    }
  }

  @Test
  fun `an as-before answer in the moment the user picks a mode leaves the thread in the mode before planning or the picked one, never a third`() = withTempHome {
    agentTest { background ->
      repeat(20) { round ->
        val (f, connection) = scripted(background, PermissionMode.AUTO, reviewAnnounced(), reviewAsked(), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
        f.session.selectPermissionMode(PermissionMode.PLAN)
        val turn = launch { f.session.send("go") }
        val open = f.awaitOpenPermission()
        val accepting = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.answer(open.key, "as-before") }
        val picking = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.selectPermissionMode(PermissionMode.FULL_ACCESS) }
        accepting.join(); picking.join()
        turn.join()
        val mode = f.mode()
        assertTrue(mode == PermissionMode.AUTO || mode == PermissionMode.FULL_ACCESS, "round $round: $mode")
        assertEquals(withPlan[mode], connection.modes.last(), "round $round: thread in $mode, agent told ${connection.modes}")
      }
      // Decided one after the other, the same holds: the pick first, then the answer.
      val (g, _) = scripted(background, PermissionMode.AUTO, reviewAnnounced(), reviewAsked(), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      g.session.selectPermissionMode(PermissionMode.PLAN)
      val turn = launch { g.session.send("go") }
      val open = g.awaitOpenPermission()
      g.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      g.session.answer(open.key, "as-before")
      turn.join()
      assertEquals(PermissionMode.FULL_ACCESS, g.mode())
    }
  }

  @Test
  fun `the agents' plan answers stand for the modes their words say`() {
    val claude = AgentDefinitions.claude.planOptionModes
    assertEquals(PermissionMode.SUPERVISED, claude["exit-plan-default"])
    assertEquals(listOf(PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.AUTO_ACCEPT_EDITS), listOf(claude["exit-plan-accept-edits"], claude["exit-plan-clear-accept-edits"]))
    assertEquals(listOf(PermissionMode.AUTO, PermissionMode.AUTO), listOf(claude["exit-plan-auto"], claude["exit-plan-clear-auto"]))
    assertEquals(listOf(PermissionMode.FULL_ACCESS, PermissionMode.FULL_ACCESS), listOf(claude["exit-plan-bypass"], claude["exit-plan-clear-bypass"]))
    assertEquals(7, claude.size)
    assertEquals(mapOf("exit-plan-default" to PermissionMode.SUPERVISED, "exit-plan-accept-edits" to PermissionMode.AUTO_ACCEPT_EDITS), AgentDefinitions.replay.planOptionModes)
    assertEquals(setOf("implement_plan"), AgentDefinitions.codex.planOptionsAsBefore)
    assertEquals(emptyMap<String, PermissionMode>(), AgentDefinitions.codex.planOptionModes)
    // No answer stands for a mode the agent has no mode of its own for.
    for (agent in AgentDefinitions.all()) assertTrue(agent.planOptionModes.values.all { it in agent.modeIds }, agent.id)
  }

  @Test
  fun `an accepted plan gives the mode its answer stands for, not the looser one the agent then announces`() = withTempHome {
    agentTest { background ->
      val (f, connection) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.ModeChanged("bypass"), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      val turn = launch { f.session.send("go") }
      f.session.answer(f.awaitOpenPermission().key, "accept-edits")
      turn.join()
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode())
      assertEquals(listOf("r1" to "accept-edits"), connection.answers.toList())
      assertEquals(listOf("plan", "edits", "edits"), connection.modes.toList())
      assertEquals(1, f.notices().size)
    }
  }

  @Test
  fun `a looser mode the agent takes by itself is not followed`() = withTempHome {
    agentTest { background ->
      val (f, connection) = scripted(background, PermissionMode.SUPERVISED, AgentEvent.ModeChanged("bypass"), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      f.session.send("go")
      assertEquals(PermissionMode.SUPERVISED, f.mode())
      assertEquals(listOf("The agent says it is now in its Full access mode, which you did not pick. This thread stays in Supervised, and the agent was told to go back to it."), f.notices())
      // The agent is put back in the mode the thread shows.
      assertEquals(listOf("ask", "ask"), connection.modes.toList())

      // Not after a rejected plan either.
      val (g, _) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.ModeChanged("edits"), AgentEvent.TurnEnded("end_turn"))
      val turn = launch { g.session.send("go") }
      g.session.answer(g.awaitOpenPermission().key, "keep")
      turn.join()
      assertEquals(PermissionMode.PLAN, g.mode())
      assertEquals(1, g.notices().size)
    }
  }

  @Test
  fun `the agent going into plan by itself is followed, and its own mode said again changes nothing`() = withTempHome {
    agentTest { background ->
      val (f, _) = scripted(background, PermissionMode.SUPERVISED, AgentEvent.ModeChanged("ask"), AgentEvent.ModeChanged("plan"), AgentEvent.TurnEnded("end_turn"))
      f.session.send("go")
      assertEquals(PermissionMode.PLAN, f.mode())
      assertEquals(emptyList<String>(), f.notices())
    }
  }

  @Test
  fun `an accepted plan lets one mode update through, not a second one`() = withTempHome {
    agentTest { background ->
      val (f, _) = scripted(background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.ModeChanged("ask"), AgentEvent.ModeChanged("bypass"), AgentEvent.TurnEnded("end_turn"))
      val turn = launch { f.session.send("go") }
      f.session.answer(f.awaitOpenPermission().key, "by-hand")
      turn.join()
      assertEquals(PermissionMode.SUPERVISED, f.mode())
      assertEquals(1, f.notices().size)
    }
  }

  @Test
  fun `a tool call that becomes a plan review in an update, or spells its kind in capitals, still asks in full access`() = withTempHome {
    agentTest { background ->
      val becomes = arrayOf(
        AgentEvent.ToolCallStarted("p1", "Ready to code?", "other"),
        AgentEvent.ToolCallUpdated("p1", null, null, null, null, kind = "switch_mode"), reviewAsked(null),
      )
      val capitals = arrayOf<AgentEvent>(reviewAnnounced("SWITCH_MODE"), reviewAsked(null))
      val claimedInCapitals = arrayOf<AgentEvent>(reviewAnnounced("other"), reviewAsked("SWITCH_MODE"))
      for (events in listOf(becomes, capitals, claimedInCapitals)) {
        val (f, connection) = scripted(background, PermissionMode.FULL_ACCESS, *events)
        val turn = launch { f.session.send("go") }
        val open = f.awaitOpenPermission()
        assertFalse(open.automatic)
        assertEquals("switch_mode", open.kind)
        // Nor when the mode is picked again while it is open.
        f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
        assertEquals(emptyList<Any>(), connection.answers.toList())
        f.session.stop()
        turn.join()
      }
    }
  }

  /** Announces a tool call, asks about it, and only then says what it [becomes]. Records the answers it gets. */
  private class Relabels(private val announce: Boolean, private val becomes: String?, private val whenTold: kotlinx.coroutines.CompletableDeferred<Unit>? = null) : AgentConnection {
    val answers = CopyOnWriteArrayList<Pair<String, String?>>()
    val relabelled = kotlinx.coroutines.CompletableDeferred<Unit>()
    private val over = kotlinx.coroutines.CompletableDeferred<Unit>()
    override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      if (announce) emit(AgentEvent.ToolCallStarted("p1", "Something", "other"))
      emit(AgentEvent.PermissionAsked("r1", "p1", "May I?", listOf(
        j3.agents.PermissionChoice("yes", "Yes", allows = true, once = true), j3.agents.PermissionChoice("no", "No", allows = false, once = true),
      )))
      whenTold?.await()
      if (becomes != null) emit(AgentEvent.ToolCallUpdated("p1", null, "Ready to code?", "1. Do it", null, kind = becomes))
      emit(AgentEvent.MessageChunk("asked"))
      relabelled.complete(Unit)
      over.await()
      emit(AgentEvent.TurnEnded("cancelled"))
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) { answers += requestId to choiceId; over.complete(Unit) }
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() { over.complete(Unit) }
    override fun close() { over.complete(Unit) }
  }

  private fun relabelling(background: CoroutineScope, mode: PermissionMode, connection: Relabels): Fixture {
    val agent = AgentDefinition("relabels", "Relabels", modeIds = withPlan, planOptionModes = planOptions) { connection }
    val store = ThreadStore()
    val id = store.create("/repo", agent.id, null, "New thread").id
    store.update(id) { it.copy(permissionMode = mode) }
    return Fixture(store, id, ThreadSession(id, store, agent, background).also { it.savesPlans = false })
  }

  @Test
  fun `a request whose tool call turns into a plan review while it is open is one from then on, and no mode answers it`() = withTempHome {
    agentTest { background ->
      for (kind in listOf("switch_mode", "SWITCH_MODE")) {
        val connection = Relabels(announce = true, becomes = kind)
        val f = relabelling(background, PermissionMode.SUPERVISED, connection)
        val turn = launch { f.session.send("go") }
        f.awaitOpenPermission()
        connection.relabelled.await()
        withTimeout(10_000) { while (f.store.transcript(f.id).none { it is TranscriptItem.AgentMessage }) delay(10) }
        // The card says what the request is now.
        assertEquals("switch_mode", f.permissions().single().kind)
        // The user picks Full access while it is open: that approves actions, not plans.
        f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
        assertEquals(emptyList<Any>(), connection.answers.toList())
        assertFalse(f.permissions().single().resolved)
        assertEquals(ThreadState.WAITING, f.store.get(f.id)!!.state)
        f.session.stop()
        turn.join()
        assertEquals(emptyList<Any>(), connection.answers.toList())
      }
      // The same request that stays what it was is answered by the mode, as before.
      val plain = Relabels(announce = true, becomes = null)
      val g = relabelling(background, PermissionMode.SUPERVISED, plain)
      val turn = launch { g.session.send("go") }
      g.awaitOpenPermission()
      plain.relabelled.await()
      g.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      turn.join()
      assertEquals(listOf("r1" to "yes"), plain.answers.toList())
    }
  }

  @Test
  fun `an answer given in the moment the tool call turns into a plan review leaves the card answered, never open again`() = withTempHome {
    agentTest { background ->
      repeat(60) { round ->
        val go = kotlinx.coroutines.CompletableDeferred<Unit>()
        val connection = Relabels(announce = true, becomes = "switch_mode", whenTold = go)
        val f = relabelling(background, PermissionMode.SUPERVISED, connection)
        val turn = launch { f.session.send("go") }
        val open = f.awaitOpenPermission()
        val answering = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.answer(open.key, "no") }
        val relabelling = launch(kotlinx.coroutines.Dispatchers.Default) { go.complete(Unit) }
        answering.join(); relabelling.join()
        // An answer that the relabelling got ahead of was refused: it is given again, to the request as it is now.
        f.permissions().single().takeIf { !it.resolved }?.let { f.session.answer(it.key, "no") }
        turn.join()
        val shown = f.permissions().single()
        assertTrue(shown.resolved, "round $round: $shown")
        assertEquals("no", shown.chosenId, "round $round")
        assertEquals(listOf("r1" to "no"), connection.answers.toList(), "round $round")
      }
    }
  }

  @Test
  fun `a request about a tool call nobody announced is for the user in every mode - it could be anything, a plan review too`() = withTempHome {
    agentTest { background ->
      for (mode in listOf(PermissionMode.FULL_ACCESS, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.AUTO)) {
        // What it is comes only after the request: decided at once, the plan would have been accepted for the user.
        val connection = Relabels(announce = false, becomes = "switch_mode")
        val f = relabelling(background, mode, connection)
        val turn = launch { f.session.send("go") }
        val open = f.awaitOpenPermission()
        assertFalse(open.automatic, "$mode")
        connection.relabelled.await()
        withTimeout(10_000) { while (f.store.transcript(f.id).none { it is TranscriptItem.AgentMessage }) delay(10) }
        assertEquals(emptyList<Any>(), connection.answers.toList(), "$mode")
        assertEquals("switch_mode", f.permissions().single().kind, "$mode")
        f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
        assertEquals(emptyList<Any>(), connection.answers.toList(), "$mode")
        f.session.stop()
        turn.join()
      }
    }
  }

  private fun secondReview() = arrayOf<AgentEvent>(
    AgentEvent.ToolCallStarted("p2", "Ready to code?", "switch_mode"),
    AgentEvent.PermissionAsked("r2", "p2", "Ready to code?", planChoices, toolKind = "switch_mode"),
  )

  @Test
  fun `an accepted plan is used up by a mode j3 has no name for, and a later rejected plan lets nothing through`() = withTempHome {
    agentTest { background ->
      val (f, _) = scripted(
        background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), AgentEvent.ModeChanged("mystery"),
        *secondReview(), AgentEvent.ModeChanged("bypass"), AgentEvent.TurnEnded("end_turn"),
      )
      val turn = launch { f.session.send("go") }
      val first = f.awaitOpenPermission()
      f.session.answer(first.key, "by-hand")
      val second = withTimeout(10_000) { var p: TranscriptItem.Permission?; do { p = f.permissions().firstOrNull { !it.resolved && it.key != first.key }; if (p == null) delay(10) } while (p == null); p }
      f.session.answer(second.key, "keep")
      turn.join()
      // The first plan was accepted for approving by hand; the second, rejected, changes nothing about that.
      assertEquals(PermissionMode.SUPERVISED, f.mode())
      assertEquals(2, f.notices().size)
    }
  }

  @Test
  fun `a plan accepted and then one rejected lets no mode update through`() = withTempHome {
    agentTest { background ->
      val (f, _) = scripted(
        background, PermissionMode.PLAN, reviewAnnounced(), reviewAsked(), *secondReview(), AgentEvent.ModeChanged("bypass"), AgentEvent.TurnEnded("end_turn"),
      )
      val turn = launch { f.session.send("go") }
      val first = f.awaitOpenPermission()
      f.session.answer(first.key, "by-hand")
      val second = withTimeout(10_000) { var p: TranscriptItem.Permission?; do { p = f.permissions().firstOrNull { !it.resolved && it.key != first.key }; if (p == null) delay(10) } while (p == null); p }
      f.session.answer(second.key, "keep")
      turn.join()
      assertEquals(PermissionMode.SUPERVISED, f.mode())
      assertEquals(1, f.notices().size)
    }
  }

  @Test
  fun `a plan accepted in one turn lets no mode update through in the next`() = withTempHome {
    agentTest { background ->
      // First turn: a review that is accepted, and no mode update. Second turn: a mode update out of nowhere.
      val turns = java.util.concurrent.atomic.AtomicInteger()
      val answers = CopyOnWriteArrayList<String?>()
      val connection = object : AgentConnection {
        val answered = java.util.concurrent.atomic.AtomicReference(kotlinx.coroutines.CompletableDeferred<Unit>())
        override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
        override fun prompt(text: String): Flow<AgentEvent> = flow {
          if (turns.incrementAndGet() == 1) {
            emit(reviewAnnounced()); emit(reviewAsked())
            answered.get().await()
          }
          else emit(AgentEvent.ModeChanged("bypass"))
          emit(AgentEvent.TurnEnded("end_turn"))
        }
        override suspend fun answerPermission(requestId: String, choiceId: String?) { answers += choiceId; answered.get().complete(Unit) }
        override suspend fun selectModel(modelId: String) {}
        override suspend fun selectEffort(effortId: String) {}
        override suspend fun selectMode(modeId: String) = true
        override suspend fun cancel() {}
        override fun close() {}
      }
      val agent = AgentDefinition("two-turns", "Two turns", modeIds = withPlan, planOptionModes = planOptions) { connection }
      val store = ThreadStore()
      val id = store.create("/repo", agent.id, null, "New thread").id
      store.update(id) { it.copy(permissionMode = PermissionMode.PLAN) }
      val f = Fixture(store, id, ThreadSession(id, store, agent, background).also { it.savesPlans = false })
      val turn = launch { f.session.send("go") }
      f.session.answer(f.awaitOpenPermission().key, "accept-edits")
      turn.join()
      assertEquals(listOf<String?>("accept-edits"), answers.toList())
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode())
      f.session.send("again")
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode())
      assertEquals(1, f.notices().size)
    }
  }
}
