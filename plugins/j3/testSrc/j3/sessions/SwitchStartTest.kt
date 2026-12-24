package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.AgentStartProblem
import j3.agents.Message
import j3.agents.StartTooLong
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** When the new agent does not take the first message, the message goes back and the conversation is kept (rulings 3, 7 and 15 of #82). */
class SwitchStartTest {
  private val said = AgentEvent.MessageChunk("done")
  private val ended = AgentEvent.TurnEnded("end_turn")

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents) {
    val thread get() = store.get(id)!!
    /** The messages that came back to their sender. */
    val back = CopyOnWriteArrayList<String>()
    fun items() = store.transcript(id)
    fun users() = items().filterIsInstance<TranscriptItem.UserMessage>().map { it.text }
    fun notices() = items().filterIsInstance<TranscriptItem.Notice>().map { it.text }
    fun sent() = agents.claimed.map { (agent, text) -> agent.removeSuffix("-test") to text }
    fun problem() = session.switchProblem.value
    fun kind() = problem()?.kind
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Sent ${sent()}, back $back, notices ${notices()}", e) }
    }
    suspend fun idle() = await("the session is idle") { !session.busy }
    suspend fun to(agent: AgentDefinition) = assertEquals(SwitchResult.Done, session.switchAgent(agent, session.switchSeen(agent)!!))
    fun submit(text: String) { session.submit(Message(text), onNotStarted = { back += text }) }
    /** The user's message, and the end of all that came of it. */
    suspend fun says(text: String) { submit(text); idle() }
  }

  private fun fixture(scope: CoroutineScope, agents: SwitchAgents = SwitchAgents(), mode: PermissionMode = PermissionMode.SUPERVISED,
                      byId: (String) -> AgentDefinition? = agents::byId): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", agents.claude.id, null, "Totals").id
    store.update(id) { it.copy(permissionMode = mode) }
    return Fixture(store, id, ThreadSession(id, store, agents.claude, scope, currentAgent = byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") }), agents)
  }

  /** A thread with one turn of Claude Code, changed to Codex. */
  private suspend fun switched(scope: CoroutineScope): Fixture = fixture(scope).also {
    it.session.send("first")
    it.to(it.agents.codex)
  }

  private fun needsSignIn() = com.agentclientprotocol.protocol.JsonRpcException(j3.agents.AUTH_REQUIRED_CODE, "Authentication required: key sk-live-1234567890abcdef")

  @Test
  fun `not signed in, at the start or in the prompt - the message is back, the chat has no row of it, and the conversation is due`() = withTempHome {
    agentTest { scope ->
      for (atStart in listOf(true, false)) {
        val f = switched(scope)
        val (rows, before) = f.items() to f.thread
        if (atStart) f.agents.next.onStart = { throw needsSignIn() }
        else f.agents.next.answer = { listOf(AgentEvent.Failed("Sign in", signIn = true)) }
        f.says("go on")
        assertEquals(listOf("go on"), f.back.toList())
        assertEquals(SwitchProblem(SwitchProblem.Kind.SIGN_IN, "codex-test"), f.problem())
        assertEquals(rows, f.items())
        assertTrue(f.thread.handoffDue && f.thread.opening && f.thread.previous != null)
        // The row of the thread reads as before the message, not Failed.
        assertEquals(before.copy(previous = before.previous!!.copy(tried = !atStart)), f.thread.copy(updatedAt = before.updatedAt))
        assertEquals(emptyList<String>(), f.session.queued.value.map { it.text })
      }
    }
  }

  @Test
  fun `Try again sends the conversation again, once, and the problem is over`() = withTempHome {
    agentTest { scope ->
      for (atStart in listOf(true, false)) {
        val f = switched(scope)
        if (atStart) f.agents.next.onStart = { throw needsSignIn() }
        else f.agents.next.answer = { listOf(AgentEvent.Failed("Sign in", signIn = true)) }
        f.says("go on")
        val refused = f.sent().size
        f.agents.next = SwitchAgents.Plan()
        f.says("go on")
        val sent = f.sent().drop(refused)
        assertEquals(listOf("codex"), sent.map { it.first })
        assertTrue(HANDOFF_START in sent.single().second && sent.single().second.endsWith("go on"))
        // The agent that refused is not asked again: it can have read its sign-in at its start.
        assertNull(f.agents.of("codex-test").last().askedToResume)
        assertEquals(2, f.agents.of("codex-test").size)
        assertNull(f.problem())
        assertEquals(listOf("first", "go on"), f.users())
        f.says("more")
        assertEquals("codex" to "more", f.sent().last())
      }
    }
  }

  @Test
  fun `what went with a refused message goes with the next one too`() = withTempHome { home ->
    agentTest { scope ->
      Files.writeString(home.resolve("j3.json"), """{"never": ["git stash*"]}""")
      val agents = SwitchAgents()
      val store = ThreadStore()
      val id = store.create(home.toString(), agents.claude.id, null, "Totals").id
      val f = Fixture(store, id, ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, keepsNotes = true, claudeConfig = { Path.of("/nonexistent-j3-test-config") }), agents)
      f.session.send("first")
      f.to(agents.codex)
      agents.next.answer = { listOf(AgentEvent.Failed("Sign in", signIn = true)) }
      f.says("go on")
      assertFalse(f.thread.notesTold)
      agents.next = SwitchAgents.Plan()
      f.says("go on")
      val sent = f.sent().last().second
      assertTrue("git stash*" in sent && store.notesFile(id).toString() in sent, sent)
    }
  }

  @Test
  fun `Back after a failure returns to the first agent's session, and clears the problem as another switch does`() = withTempHome {
    agentTest { scope ->
      for (back in listOf(true, false)) {
        val f = switched(scope)
        f.agents.next.onStart = { throw needsSignIn() }
        f.says("go on")
        assertEquals(SwitchProblem.Kind.SIGN_IN, f.kind())
        f.agents.next = SwitchAgents.Plan()
        if (back) assertEquals(SwitchResult.Done, f.session.switchBack()) else f.to(f.agents.claude)
        assertNull(f.problem())
        f.says("go on")
        assertEquals(f.agents.of("claude-test").first().session, f.agents.of("claude-test").last().askedToResume)
        assertEquals("claude" to "go on", f.sent().last())
      }
    }
  }

  @Test
  fun `no start in time says the time, and a start that j3 could not make says why`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      f.agents.next.onStart = { throw StartTooLong("Codex did not start within 120 s. Send the message again.", "120 s") }
      f.says("go on")
      assertEquals(SwitchProblem(SwitchProblem.Kind.TIME, "codex-test", "120 s"), f.problem())
      f.agents.next.onStart = { throw AgentStartProblem("Codex needs Node.js.") }
      f.says("go on")
      assertEquals(SwitchProblem(SwitchProblem.Kind.START, "codex-test", "Codex needs Node.js."), f.problem())
      assertEquals(listOf("go on", "go on"), f.back.toList())
      assertEquals(listOf("first"), f.users())
      assertEquals(ThreadState.IDLE, f.thread.state)
    }
  }

  @Test
  fun `the words and the key of a failed start are on no screen and not in the files of the thread`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      val key = "sk-live-1234567890abcdef"
      for (failure in listOf<() -> Exception>({ IllegalStateException("adapter says $key") }, { needsSignIn() }, { AgentStartProblem("OPENAI_API_KEY=$key was not found.") })) {
        f.agents.next.onStart = { throw failure() }
        f.says("go on")
        assertFalse(key in f.problem().toString(), f.problem().toString())
        assertFalse("adapter says" in f.problem().toString())
        assertTrue(f.items().none { key in it.toString() })
      }
      f.store.flush(f.id)
      Files.walk(j3.J3Paths.threads()).use { files -> files.filter(Files::isRegularFile).forEach { assertFalse(key in Files.readString(it), it.toString()) } }
    }
  }

  @Test
  fun `a message that waited in the queue comes back to its sender too`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.agents.next.holds = { it == "first" }
      f.agents.next.answer = { if (it == "first") listOf(said) else listOf(said, ended) }
      f.submit("first")
      f.await("the turn runs") { f.agents.made.lastOrNull()?.holding?.isCompleted == true }
      f.submit("second")
      f.to(f.agents.codex)
      assertEquals(listOf("second"), f.session.queued.value.map { it.text })
      f.agents.next.onStart = { throw needsSignIn() }
      f.session.sendNow(f.session.queued.value.single().id).join()
      f.await("it is back") { f.back.isNotEmpty() }
      f.idle()
      assertEquals(listOf("second") to emptyList<String>(), f.back.toList() to f.session.queued.value.map { it.text })
      assertEquals(listOf("first"), f.users())
    }
  }

  @Test
  fun `N90 - after a change of agent a message of the queue that meets no program stays in its place`() = withTempHome {
    agentTest { scope ->
      for (failure in listOf(j3.agents.ProgramProblem.notInstalled("codex-test", "Codex"), j3.agents.ProgramProblem.tooOld("codex-test", "Codex", "0.160.0", "0.166.0"))) {
        val f = switched(scope)
        f.agents.next.onStart = { throw failure }
        f.submit("one")
        f.idle()
        // Sent now: back in the box.
        assertEquals(listOf("one") to false, f.back.toList() to f.session.switchProblem.value!!.inQueue)
        val holds = kotlinx.coroutines.CompletableDeferred<Unit>()
        f.agents.next = SwitchAgents.Plan().also { it.onStart = { holds.await(); throw failure } }
        f.submit("two")
        f.submit("three")
        holds.complete(Unit)
        f.idle()
        assertEquals(listOf("one", "two") to listOf("three"), f.back.toList() to f.session.queued.value.map { it.text })
        f.session.sendNow(f.session.queued.value.single().id).join()
        f.idle()
        assertEquals(listOf("one", "two") to listOf("three"), f.back.toList() to f.session.queued.value.map { it.text })
        assertTrue(f.session.switchProblem.value!!.inQueue && f.thread.opening)
        // The program is there now.
        f.agents.next = SwitchAgents.Plan()
        f.session.sendNow(f.session.queued.value.single().id).join()
        f.idle()
        assertEquals(emptyList<String>() to null, f.session.queued.value.map { it.text } to f.session.switchProblem.value)
        assertEquals("three", f.users().last())
      }
    }
  }

  @Test
  fun `a message of a sender that takes nothing back waits in the queue, and the thread says why`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      f.agents.next.onStart = { throw needsSignIn() }
      f.session.submit("go on")
      f.idle()
      assertEquals(listOf("go on"), f.session.queued.value.map { it.text })
      assertEquals(listOf("first"), f.users())
      assertEquals("Not sent: Codex is not signed in. The message is in the queue: edit it or remove it.", f.notices().last())
      assertNull(f.problem())
    }
  }

  @Test
  fun `a Stop before the message goes brings it back and shows no problem`() = withTempHome {
    agentTest { scope ->
      for (atStart in listOf(true, false)) {
        val f = switched(scope)
        val rows = f.items()
        if (atStart) f.agents.next.onStart = { f.session.stop() } else f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) f.session.stop() }
        f.says("go on")
        assertEquals(listOf("go on"), f.back.toList())
        assertNull(f.problem())
        assertEquals(rows, f.items())
        assertEquals(1, f.sent().size)
        assertNull(f.thread.outcome.takeIf { it == j3.threads.TurnOutcome.STOPPED })
      }
    }
  }

  @Test
  fun `an agent that still runs and a command that was changed bring the message back as well`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.agents.next.endsAtClose = false
      f.session.closingWaitMs = 50
      f.session.send("first")
      f.to(f.agents.codex)
      f.says("go on")
      assertEquals(SwitchProblem(SwitchProblem.Kind.OLD_AGENT, "codex-test", "Claude Code"), f.problem())
      assertEquals(listOf("go on"), f.back.toList())
      f.agents.of("claude-test").single().ended.complete(j3.agents.AgentEnd())

      val agents = SwitchAgents()
      var own = mine(agents, "/opt/one")
      val g = fixture(scope, agents, byId = { if (it == "custom:mine") own else agents.byId(it) })
      g.session.send("first")
      g.to(own)
      own = mine(agents, "/opt/two")
      g.says("go on")
      assertEquals(SwitchProblem(SwitchProblem.Kind.CHANGED, "custom:mine"), g.problem())
      assertEquals(listOf("go on") to listOf("first"), g.back.toList() to g.users())
    }
  }

  @Test
  fun `a command that is changed after the first answer gets nothing before the user confirms it, also after a restart`() = withTempHome {
    agentTest { scope ->
      for (restart in listOf(false, true)) {
        val agents = SwitchAgents()
        var own = mine(agents, "/opt/one") { listOf("default") }
        val byId = { id: String -> if (id == "custom:mine") own else agents.byId(id) }
        var f = fixture(scope, agents, byId = byId)
        f.session.send("first")
        f.to(own)
        f.says("go on")
        val sent = f.sent().size
        val segment = f.thread.segment
        assertFalse(f.thread.opening)
        own = mine(agents, "/opt/two") { listOf("default") }
        agents.next.resumes = { false }
        if (restart) f = Fixture(f.store, f.id, ThreadSession(f.id, f.store, own, scope, currentAgent = byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") }), agents)
        f.says("and then")
        assertEquals(sent, f.sent().size)
        assertEquals(listOf("and then"), f.back.toList())
        assertEquals(SwitchProblem(SwitchProblem.Kind.CHANGED, "custom:mine"), f.problem())
        // One that has no sender to go back to waits in the queue.
        f.session.submit("queued")
        f.idle()
        assertEquals(listOf("queued"), f.session.queued.value.map { it.text })
        assertEquals(SwitchProblem(SwitchProblem.Kind.CHANGED, "custom:mine", inQueue = true), f.problem())
        f.to(own)
        assertNull(f.problem())
        assertEquals(segment + 1 to true, f.thread.segment to f.thread.opening)
        assertNull(f.thread.previous)
        f.says("and then")
        assertTrue(f.sent().drop(sent).first().second.let { HANDOFF_START in it && "go on" in it && it.endsWith("and then") })
      }
    }
  }

  @Test
  fun `a review agent that left its mode takes no message until it is back in it`() = withTempHome {
    agentTest { scope ->
      for (back in listOf(true, false)) {
        val f = fixture(scope)
        f.store.update(f.id) { it.copy(reviewOf = j3.review.ReviewOf("reviewed", "Totals", "")) }
        f.session.send("first")
        f.to(f.agents.codex)
        f.says("go on")
        val codex = f.agents.of("codex-test").single()
        val asked = java.util.concurrent.CountDownLatch(1)
        val answers = java.util.concurrent.CountDownLatch(1)
        codex.plan.takesMode = { asked.countDown(); answers.await(); back }
        f.agents.next = SwitchAgents.Plan()
        codex.saysMode("agent")
        f.await("it is told to go back") { asked.count == 0L }
        f.submit("and then")
        delay(200)
        assertEquals(1, codex.prompts.size)
        answers.countDown()
        f.await("the message goes") { f.sent().last().second.endsWith("and then") }
        f.idle()
        assertEquals(if (back) 2 else 1, codex.prompts.size)
        assertEquals(if (back) 1 else 2, f.agents.of("codex-test").size)
        assertEquals(emptyList<String>(), f.back.toList())
      }
    }
  }

  @Test
  fun `a steer does not go into the turn of a review agent that is out of its mode`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.store.update(f.id) { it.copy(reviewOf = j3.review.ReviewOf("reviewed", "Totals", "")) }
      f.session.send("first")
      f.to(f.agents.codex)
      f.agents.next.holds = { "go on" in it }
      f.agents.next.answer = { if ("go on" in it) listOf(said) else listOf(said, ended) }
      f.submit("go on")
      f.await("it has the message") { f.agents.of("codex-test").firstOrNull()?.holding?.isCompleted == true }
      val codex = f.agents.of("codex-test").single()
      val asked = java.util.concurrent.CountDownLatch(1)
      val answers = java.util.concurrent.CountDownLatch(1)
      codex.plan.takesMode = { asked.countDown(); answers.await(); true }
      codex.saysMode("agent")
      f.await("it is told to go back") { asked.count == 0L }
      f.session.steer(Message("now")).join()
      assertEquals(emptyList<String>(), codex.steered.toList())
      answers.countDown()
      f.await("it is back") { f.session.queued.value.size == 1 }
      codex.finish()
      f.idle()
      assertEquals(1, f.agents.of("codex-test").size)
      assertEquals("now", codex.prompts.last())
    }
  }

  /** An agent the user added, whose sessions offer [modes]. */
  private fun mine(agents: SwitchAgents, command: String = "/opt/one", modes: () -> List<String> = { emptyList() }) =
    AgentDefinition("custom:mine", "My agent", learnsModes = true, custom = j3.settings.CustomAgent("custom:mine", "My agent", listOf(command))) { scope ->
      agents.next.modes = modes()
      agents.codex.connect(scope)
    }

  @Test
  fun `an added agent whose session has no mode that asks gets nothing in a Supervised thread, and the way back stays`() = withTempHome {
    agentTest { scope ->
      val agents = SwitchAgents()
      var modes = emptyList<String>()
      val own = mine(agents) { modes }
      val f = fixture(scope, agents, byId = { if (it == own.id) own else agents.byId(it) })
      f.session.send("first")
      f.to(own)
      f.says("go on")
      assertEquals(SwitchProblem(SwitchProblem.Kind.MODE, own.id, "My agent has no mode that asks first."), f.problem())
      assertEquals(listOf("go on") to 1, f.back.toList() to f.sent().size)
      assertFalse(f.session.connected)
      assertTrue(f.thread.previous != null && f.thread.handoffDue && f.thread.permissionMode == PermissionMode.SUPERVISED)
      // One that has it, and refuses it: nothing goes either.
      modes = listOf("default")
      agents.next.takesMode = { false }
      f.says("go on")
      assertEquals(SwitchProblem.Kind.MODE, f.kind())
      assertEquals("My agent could not be put in its Supervised mode.", f.problem()!!.detail)
      assertEquals(1, f.sent().size)
      agents.next.takesMode = { true }
      f.says("go on")
      assertEquals(2, f.sent().size)
      assertNull(f.problem())
    }
  }

  @Test
  fun `an agent that does not take Plan at its start gets nothing, and the thread stays in Plan`() = withTempHome {
    agentTest { scope ->
      val agents = SwitchAgents()
      val other = AgentDefinition("other-test", "Other", modeIds = agents.claude.modeIds, connect = agents.codex.connect)
      val f = fixture(scope, agents, mode = PermissionMode.PLAN, byId = { if (it == other.id) other else agents.byId(it) })
      f.session.send("first")
      f.to(other)
      agents.next.takesMode = { it != "plan" }
      f.says("go on")
      assertEquals(SwitchProblem(SwitchProblem.Kind.MODE, other.id, "Other could not be put in its Plan mode."), f.problem())
      assertEquals(1 to PermissionMode.PLAN, f.sent().size to f.thread.permissionMode)
      assertEquals(listOf("first"), f.users())
      agents.next.takesMode = { true }
      f.says("go on")
      assertEquals(2 to PermissionMode.PLAN, f.sent().size to f.thread.permissionMode)
    }
  }

  @Test
  fun `a message that is steered before the agent is in its mode is not given to it, and what the session said of itself goes with it`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      val before = f.thread
      f.agents.next.models = listOf(j3.agents.ModelChoice("codex-1", "Codex 1"))
      f.agents.next.takesMode = {
        val job = f.session.steer(Message("psst"), onNotStarted = { f.back += "psst" })
        kotlinx.coroutines.runBlocking { withTimeout(5_000) { job.join() } }
        false
      }
      f.says("go on")
      assertEquals(SwitchProblem.Kind.MODE, f.kind())
      assertEquals(listOf("go on"), f.back.toList())
      // The other one waits: it went to no agent.
      assertEquals(listOf("psst"), f.session.queued.value.map { it.text })
      assertEquals(emptyList<String>(), f.agents.of("codex-test").single().steered.toList())
      assertEquals(before, f.thread.copy(updatedAt = before.updatedAt))
    }
  }

  @Test
  fun `a refusal of a new agent's prompt shows no key`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      val key = "sk-live-1234567890abcdef"
      f.agents.next.answer = { listOf(AgentEvent.Failed("rejected api_key=$key")) }
      f.says("go on")
      // Nobody knows whether it has the message: the message stays in the chat, with the reason.
      assertEquals(listOf("first", "go on"), f.users())
      assertTrue(f.notices().last().startsWith("rejected "), f.notices().last())
      assertTrue(f.items().none { key in it.toString() })
    }
  }

  @Test
  fun `a change of agent during a refusal keeps the message in the queue and out of the chat`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      f.agents.next.answer = {
        val back = scope.launch { f.session.switchBack() }
        delay(100)
        assertTrue(back.isActive)
        listOf(AgentEvent.Failed("Sign in", signIn = true))
      }
      f.says("go on")
      f.await("the first agent is back") { f.thread.agentId == "claude-test" }
      f.idle()
      assertEquals(listOf("go on") to listOf("first"), f.session.queued.value.map { it.text } to f.users())
      assertEquals(emptyList<String>(), f.back.toList())
    }
  }

  @Test
  fun `after a change of agent a review stops an agent that leaves its mode and does not go back, in a turn and between two`() = withTempHome {
    agentTest { scope ->
      for (inTurn in listOf(true, false)) {
        val f = fixture(scope)
        f.store.update(f.id) { it.copy(reviewOf = j3.review.ReviewOf("reviewed", "Totals", "")) }
        f.session.send("first")
        f.to(f.agents.codex)
        f.agents.next.holds = { inTurn }
        f.agents.next.answer = { if (inTurn) listOf(said) else listOf(said, ended) }
        f.submit("go on")
        f.await("it has the message") { f.agents.of("codex-test").firstOrNull()?.let { if (inTurn) it.holding.isCompleted else !f.session.busy && it.prompts.isNotEmpty() } == true }
        val codex = f.agents.of("codex-test").single()
        codex.plan.takesMode = { false }
        codex.saysMode("agent")
        f.await("the agent is closed") { codex.closed && !f.session.busy }
        assertTrue(f.notices().any { "review" in it && "stopped" in it }, f.notices().toString())
      }
    }
  }

  @Test
  fun `an agent that left the mode of its review gets no message that waited, and the next one is asked for the mode anew`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.store.update(f.id) { it.copy(reviewOf = j3.review.ReviewOf("reviewed", "Totals", "")) }
      f.session.send("first")
      f.to(f.agents.codex)
      f.agents.next.holds = { "go on" in it }
      f.agents.next.answer = { if ("go on" in it) listOf(said) else listOf(said, ended) }
      // Its stop does not end the turn: the turn ends by itself in the same moment, with a message behind it.
      f.submit("go on")
      f.await("it has the message") { f.agents.of("codex-test").firstOrNull()?.holding?.isCompleted == true }
      val first = f.agents.of("codex-test").single()
      f.submit("and then")
      first.plan.takesMode = { first.finish(); false }
      f.agents.next = SwitchAgents.Plan()
      first.saysMode("agent")
      f.await("the agent is closed") { first.closed && !f.session.busy }
      assertEquals(1, first.prompts.size)
      f.says("again")
      assertEquals(1, first.prompts.size)
      val second = f.agents.of("codex-test").last()
      assertTrue(second !== first && second.modes.isNotEmpty() && second.prompts.isNotEmpty())
    }
  }

  @Test
  fun `what an agent says when it refuses a model shows no key`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      f.agents.next.models = listOf(j3.agents.ModelChoice("m-1", "M 1"), j3.agents.ModelChoice("m-2", "M 2"))
      f.agents.next.onModel = { throw IllegalStateException("no access with API_KEY=abc123def456") }
      f.store.update(f.id) { it.copy(modelId = "m-2") }
      f.says("go on")
      assertTrue(f.notices().any { "did not take the model" in it }, f.notices().toString())
      assertTrue(f.items().none { "abc123" in it.toString() })
    }
  }

  @Test
  fun `a review asks for a mode that keeps it at each start after a change, also one after a return`() = withTempHome {
    agentTest { scope ->
      val agents = SwitchAgents()
      var modes = listOf("default")
      val own = mine(agents) { modes }
      val store = ThreadStore()
      val id = store.create("/tmp", own.id, null, "Review").id
      store.update(id) { it.copy(reviewOf = j3.review.ReviewOf("reviewed", "Totals", "")) }
      val byId = { it: String -> if (it == own.id) own else agents.byId(it) }
      val f = Fixture(store, id, ThreadSession(id, store, own, scope, currentAgent = byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") }), agents)
      f.session.send("first")
      f.to(agents.codex)
      assertEquals(SwitchResult.Done, f.session.switchBack())
      // The agent had the mode at its last session, and has it no more.
      modes = emptyList()
      f.says("go on")
      assertEquals(1, f.sent().size)
      // Sent now by the user: it is back in the box, and the line over it says why (#93).
      assertEquals("This review is read-only. j3 cannot make My agent keep that.", f.problem()?.detail)
      assertEquals(listOf("go on") to emptyList<String>(), f.back.toList() to f.session.queued.value.map { it.text })
    }
  }
}
