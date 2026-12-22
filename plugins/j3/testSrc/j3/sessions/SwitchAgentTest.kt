package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.ModelChoice
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.AgentIdentity
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.agentOfTurn
import j3.threads.cutIsLast
import j3.threads.visibleItems
import j3.usage.ThreadUsage
import j3.usage.UsageLimit
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/** The change of the agent of an idle thread, and the way back (rulings 4, 5 and 9 of #82). */
class SwitchAgentTest {
  private val said = AgentEvent.MessageChunk("done")
  private val ended = AgentEvent.TurnEnded("end_turn")

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents) {
    val thread get() = store.get(id)!!
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>()
    fun answers() = store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().map { it.text }
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    fun sent() = agents.claimed.map { (agent, text) -> agent.removeSuffix("-test") to text }
    val claude get() = agents.of("claude-test")
    val codex get() = agents.of("codex-test")
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Sent ${sent()}, notices ${notices()}", e) }
    }
    suspend fun idle() = await("the session is idle") { !session.busy }
    suspend fun to(agent: AgentDefinition) = session.switchAgent(agent, session.switchSeen(agent)!!)
  }

  private fun fixture(scope: CoroutineScope, store: ThreadStore = ThreadStore(), agents: SwitchAgents = SwitchAgents(), id: String = store.create("/tmp", agents.claude.id, null, "Totals").id,
                      byId: (String) -> AgentDefinition? = agents::byId): Fixture =
    Fixture(store, id, ThreadSession(id, store, byId(store.get(id)!!.agentId)!!, scope, currentAgent = byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") }), agents)

  /** A thread with one turn of Claude Code. */
  private suspend fun talked(scope: CoroutineScope): Fixture = fixture(scope).also { it.session.send("first") }

  @Test
  fun `after a switch the thread has the new agent and nothing is sent to it`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      val rows = f.store.transcript(f.id)
      assertEquals(SwitchResult.Done, f.to(f.agents.codex))
      assertEquals("codex-test" to 1, f.thread.agentId to f.thread.segment)
      assertTrue(f.claude.single().closed)
      delay(50)
      assertEquals(emptyList<SwitchAgents.Connection>(), f.codex)
      assertEquals(listOf("claude" to "first"), f.sent())
      // The chat stays as it was: no row is written, and Undo of a rewind keeps working.
      assertEquals(rows, f.store.transcript(f.id))
      assertFalse(f.session.busy)
    }
  }

  @Test
  fun `the next message starts it with the conversation, and stores the very text that was sent`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.to(f.agents.codex)
      f.session.send("go on")
      val stored = f.users().last().handover!!
      assertEquals(withHandoff(stored.text, "go on"), f.sent().last().second)
      assertTrue("> User: first\n> Agent: done" in stored.text)
      assertEquals("codex-test" to f.codex.single().session, f.users().last().agentId to f.thread.sessionId)
      assertNull(f.codex.single().askedToResume)
      assertEquals(null to listOf("claude-test"), f.thread.previous to f.thread.segments.map { it.agent.id })
      f.session.send("more")
      assertEquals("codex" to "more", f.sent().last())
    }
  }

  @Test
  fun `Back before a message resumes the first agent's own session, with no conversation, also after a restart of j3`() = withTempHome {
    agentTest { scope ->
      for (restart in listOf(false, true)) {
        val f = talked(scope)
        val session = f.thread.sessionId
        f.to(f.agents.codex)
        val again = if (restart) fixture(scope, ThreadStore(), f.agents, f.id) else f
        assertEquals(SwitchResult.Done, again.session.switchBack())
        again.session.send("second")
        assertEquals(session, f.claude.last().askedToResume)
        assertEquals("claude" to "second", f.sent().last())
        assertEquals(session to 2, again.thread.sessionId to again.thread.segment)
        assertEquals(emptyList<SwitchAgents.Connection>(), f.codex)
        // Picked by its name it is the same way back.
        f.store.delete(f.id)
      }
    }
  }

  @Test
  fun `a pick of the agent before is the way back`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      val session = f.thread.sessionId
      f.to(f.agents.codex)
      assertEquals(SwitchResult.Done, f.to(f.agents.claude))
      assertEquals(session to null, f.thread.sessionId to f.thread.previous)
      // And a pick of the agent that the thread has changes nothing.
      val same = f.thread
      assertEquals(SwitchResult.Done, f.to(f.agents.claude))
      assertEquals(same, f.thread)
    }
  }

  @Test
  fun `after the new agent took a message a switch back opens a new session with the conversation`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.to(f.agents.codex)
      f.session.send("second")
      assertEquals(SwitchResult.Refused("Codex has had a message already. Pick Claude Code to change back: the conversation goes to it."), f.session.switchBack())
      assertEquals(SwitchResult.Done, f.to(f.agents.claude))
      f.session.send("third")
      assertNull(f.claude.last().askedToResume)
      assertTrue("> User: first" in f.sent().last().second && "> User: second" in f.sent().last().second)
      assertEquals(listOf("claude-test", "codex-test"), f.thread.segments.map { it.agent.id })
    }
  }

  @Test
  fun `a rewind between switch and message takes the old session away - Back carries the visible conversation`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.session.send("hidden")
      f.to(f.agents.codex)
      assertEquals("hidden", f.session.rewind(f.users().last().key, restoreFiles = false))
      assertEquals(SwitchResult.Done, f.session.switchBack())
      f.session.send("again")
      assertNull(f.claude.last().askedToResume)
      val sent = f.sent().last().second
      assertTrue(HANDOFF_START in sent && "User: first" in sent && "hidden" !in sent, sent)
    }
  }

  @Test
  fun `Undo of a rewind works after a switch`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.session.send("second")
      f.session.rewind(f.users().last().key, restoreFiles = false)
      f.to(f.agents.codex)
      val cut = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Cut>().single().key
      assertTrue(cutIsLast(f.store.transcript(f.id), cut))
      assertTrue(f.session.undoRewind(cut))
      f.session.send("go on")
      assertTrue("> User: second" in f.sent().last().second)
    }
  }

  @Test
  fun `a rewind writes the work that the agent did by itself before its cut`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.session.send("second")
      f.session.ownSignalsHeldForTest = true
      // The own turn waits at the connection: no worker took it before the rewind.
      f.claude.single().wakes(Own(flowOf("late work")))
      delay(50)
      f.session.ownSignalsHeldForTest = false
      assertNotNull(f.session.rewind(f.users().last().key, restoreFiles = false))
      f.idle()
      assertTrue("late work" in f.answers())
      val items = f.store.transcript(f.id)
      assertTrue(cutIsLast(items, items.filterIsInstance<TranscriptItem.Cut>().single().key), items.map { it.key }.toString())
      assertTrue(visibleItems(items).none { it is TranscriptItem.AgentMessage && it.text == "late work" })
    }
  }

  private fun flowOf(text: String) = kotlinx.coroutines.flow.flowOf(AgentEvent.MessageChunk(text), AgentEvent.TurnEnded("end_turn"))
  private class Own(override val events: kotlinx.coroutines.flow.Flow<AgentEvent>) : j3.agents.OwnTurn {
    override val startedAt = System.currentTimeMillis()
    override val endedBy: String? = null
    override fun end(reason: String) {}
  }

  @Test
  fun `an own turn of the old agent that was put aside leaves its rows and changes no state`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.session.ownSignalsHeldForTest = true
      f.claude.single().wakes(Own(kotlinx.coroutines.flow.flowOf(
        AgentEvent.MessageChunk("late work"), AgentEvent.Usage(ThreadUsage(99, 100, cost = 9.0)), AgentEvent.ModeChanged("auto"),
        AgentEvent.CommandsAvailable(listOf(j3.agents.AgentCommand("old", "Old"))), AgentEvent.ToolCallStarted("c", "ls", "execute"), AgentEvent.Failed("broke"),
      )))
      f.to(f.agents.codex)
      assertTrue("late work" in f.answers())
      // Under the turn it came after, and closed.
      val items = f.store.transcript(f.id)
      assertTrue(items.filter { it.key.startsWith("t1-o1-") }.any { it is TranscriptItem.ToolCall && it.endedAt != null })
      assertEquals("claude-test", agentOfTurn(items, 1, f.thread))
      assertEquals(listOf<Any?>(null, ThreadState.IDLE, null, PermissionMode.SUPERVISED), f.thread.let { listOf(it.usage, it.state, it.problem, it.permissionMode) })
      assertEquals(emptyList<j3.agents.AgentCommand>(), f.session.commands.value)
      assertEquals(emptyList<String>(), f.notices())
      assertFalse(f.session.busy)
    }
  }

  @Test
  fun `own turns that are not read in time change nothing later`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.session.ownSignalsHeldForTest = true
      val late = CompletableDeferred<Unit>()
      f.claude.single().wakes(Own(kotlinx.coroutines.flow.flow {
        late.await()
        emit(AgentEvent.MessageChunk("too late"))
      }))
      assertEquals(SwitchResult.Done, f.to(f.agents.codex))
      val rows = f.store.transcript(f.id)
      late.complete(Unit)
      delay(100)
      assertEquals(rows, f.store.transcript(f.id))
    }
  }

  @Test
  fun `a mode, a model list and a wake of the old connection change nothing after the switch`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      val old = f.claude.single()
      f.to(f.agents.codex)
      val (before, rows) = f.thread to f.store.transcript(f.id)
      // What a connection says after it was let go, by each way there is, with the collectors held back.
      f.session.heardForTest(old, AgentEvent.ModeChanged("auto"))
      f.session.heardForTest(old, j3.agents.ModelsListed(listOf(ModelChoice("m", "M")), "m", listOf(ModelChoice("high", "High")), "high"))
      f.session.heardForTest(old, Unit)
      // A step of a subagent whose start the session had not read: it is not kept for a subagent of the new agent.
      f.session.heardForTest(old, AgentEvent.ToolCallStarted("step", "ls", "execute", parent = "sub-1"))
      assertEquals(0, f.session.earlyStepsForTest())
      old.wakes(Own(flowOf("woken")))
      delay(100)
      assertEquals(before, f.thread)
      assertEquals(rows, f.store.transcript(f.id))
      assertEquals(emptyList<ModelChoice>(), f.session.models.value)
      assertFalse(f.session.busy)
    }
  }

  @Test
  fun `the limits and the usage of the old agent stay its own`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val limits = listOf(UsageLimit("five_hour", "rejected", 100.0, 9_999_999_999))
      f.agents.next.answer = { listOf(AgentEvent.Usage(ThreadUsage(5, 10, cost = 1.0, limits = limits, limitsAt = 5)), said, AgentEvent.TurnEnded("refusal")) }
      f.session.send("first")
      assertEquals(j3.threads.TurnOutcome.LIMITED, f.thread.outcome)
      f.to(f.agents.codex)
      assertEquals(null to null, f.thread.usage to f.thread.outcome)
      assertEquals(limits, f.thread.previous!!.usage!!.limits)
      f.session.switchBack()
      assertEquals(j3.threads.TurnOutcome.LIMITED to limits, f.thread.outcome to f.thread.usage!!.limits)
    }
  }

  @Test
  fun `a model or a mode picked in the same moment lands before the switch or on the new agent, never mixed`() = withTempHome {
    agentTest { scope ->
      repeat(20) { round ->
        val f = talked(scope)
        val seen = f.session.switchSeen(f.agents.codex)!!
        val picks = listOf(
          scope.launch { delay((0..5L).random()); f.session.selectModel("claude-model", forAgent = "claude-test") },
          scope.launch { delay((0..5L).random()); f.session.selectEffort("claude-effort", forAgent = "claude-test") },
          scope.launch { delay((0..5L).random()); f.session.selectPermissionMode(PermissionMode.AUTO) },
        )
        val result = f.session.switchAgent(f.agents.codex, seen)
        picks.forEach { it.join() }
        if (result == SwitchResult.Done) {
          assertEquals(listOf("codex-test", null, null), f.thread.let { listOf(it.agentId, it.modelId, it.effortId) }, "$round")
        }
        // The mode was picked first, so it is another one than the question said.
        else assertEquals(SwitchResult.LookAgain to "claude-test", result to f.thread.agentId, "$round")
        assertEquals(PermissionMode.AUTO, f.thread.permissionMode, "$round")
        assertFalse(f.notices().any { "Codex" in it }, "$round: ${f.notices()}")
      }
    }
  }

  @Test
  fun `a settled, deleted or archived thread is not switched, and neither is one that cannot keep its mode`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      val seen = f.session.switchSeen(f.agents.codex)!!
      f.store.update(f.id) { it.copy(state = ThreadState.SETTLED) }
      assertNull(f.session.switchSeen(f.agents.codex))
      assertEquals(SwitchResult.Refused("This thread is settled. Open it again to change its agent."), f.session.switchAgent(f.agents.codex, seen))
      f.store.update(f.id) { it.copy(archivedAt = 5) }
      assertEquals(SwitchResult.Refused("This thread is archived. Take it out of the archive to change its agent."), f.session.switchAgent(f.agents.codex, seen))
      f.store.update(f.id) { it.copy(state = ThreadState.IDLE) }
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.PLAN) }
      assertEquals(SwitchResult.Refused("Codex has no Plan mode. Leave Plan to switch."), f.session.switchAgent(f.agents.codex, seen))
      // Settled in the last moment: seen under the locks.
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
      f.session.switchSeams.at = { if (it == SwitchStep.CHANGING) f.store.update(f.id) { t -> t.copy(state = ThreadState.SETTLED) } }
      assertEquals(SwitchResult.LookAgain, f.session.switchAgent(f.agents.codex, seen))
      assertEquals("claude-test" to ThreadState.SETTLED, f.thread.agentId to f.thread.state)
      f.session.switchSeams.at = null
      f.store.update(f.id) { it.copy(state = ThreadState.IDLE) }
      assertEquals(SwitchResult.Refused("Claude Code is the only agent this thread has had. There is none to go back to."), f.session.switchBack())
      f.store.delete(f.id)
      assertEquals(SwitchResult.Refused("This thread is being deleted."), f.session.switchAgent(f.agents.codex, seen))
      assertEquals(SwitchResult.Refused("This thread is being deleted."), f.session.switchBack())
    }
  }

  @Test
  fun `what the question said must still be so`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      val seen = f.session.switchSeen(f.agents.codex)!!
      assertEquals(SwitchSent(any = true, omitted = false, first = false, plan = false, notes = false), seen.sent)
      for (other in listOf(seen.copy(segment = 4), seen.copy(mode = PermissionMode.AUTO), seen.copy(to = AgentIdentity("codex-test", "other")), seen.copy(sent = seen.sent.copy(omitted = true)))) {
        assertEquals(SwitchResult.LookAgain, f.session.switchAgent(f.agents.codex, other))
      }
      assertEquals("claude-test" to false, f.thread.agentId to f.claude.single().closed)
      // Nothing was held back by it.
      f.session.send("second")
      assertEquals("claude" to "second", f.sent().last())
    }
  }

  @Test
  fun `an agent that was removed or changed in Settings cannot be the way back`() = withTempHome {
    agentTest { scope ->
      val agents = SwitchAgents()
      var claude: AgentDefinition? = agents.claude
      val f = fixture(scope, agents = agents, byId = { if (it == "claude-test") claude else agents.byId(it) })
      f.session.send("first")
      f.to(agents.codex)
      claude = null
      assertEquals(SwitchResult.Refused("Claude Code is not set up as it was."), f.session.switchBack())
      claude = AgentDefinition("claude-test", "Claude Code", learnsModes = true, custom = j3.settings.CustomAgent("claude-test", "Claude Code", listOf("/other"))) { error("started") }
      assertTrue(f.session.switchBack() is SwitchResult.Refused)
      assertEquals("codex-test", f.thread.agentId)
      f.session.send("go on")
      assertEquals("codex", f.sent().last().first)
    }
  }

  @Test
  fun `a target whose command was changed in Settings is not started, and the message waits`() = withTempHome {
    agentTest { scope ->
      val agents = SwitchAgents()
      fun mine(command: String) = AgentDefinition("custom:mine", "My agent", learnsModes = true, custom = j3.settings.CustomAgent("custom:mine", "My agent", listOf(command)), connect = agents.codex.connect)
      var own = mine("/opt/one")
      val f = fixture(scope, agents = agents, byId = { if (it == "custom:mine") own else agents.byId(it) })
      f.session.send("first")
      assertEquals(SwitchResult.Done, f.to(own))
      own = mine("/opt/two")
      f.session.submit("go on")
      f.idle()
      assertEquals(listOf("claude" to "first"), f.sent())
      assertEquals(listOf("go on"), f.session.queued.value.map { it.text })
      assertEquals("Not sent: My agent was changed in Settings after you picked it. Pick it again. The message is in the queue: edit it or remove it.", f.notices().last())
      assertTrue(f.thread.opening && f.thread.previous != null)
      assertEquals(1, f.users().size)
    }
  }

  @Test
  fun `a command that is changed while the first message starts, or after a slash command, is not started with the conversation`() = withTempHome {
    agentTest { scope ->
      for (slash in listOf(false, true)) {
        val agents = SwitchAgents()
        fun mine(command: String) = AgentDefinition("custom:mine", "My agent", learnsModes = true, custom = j3.settings.CustomAgent("custom:mine", "My agent", listOf(command)), connect = agents.codex.connect)
        var own = mine("/opt/one")
        agents.next.modes = listOf("default")
        // The settings change right after the message was checked: at the third look at this agent, by the start.
        var changesAt = Int.MAX_VALUE
        var looks = 0
        val f = fixture(scope, agents = agents, byId = { id -> if (id != "custom:mine") agents.byId(id) else { if (++looks > changesAt) own = mine("/opt/two"); own } })
        f.session.send("first")
        assertEquals(SwitchResult.Done, f.to(own))
        if (slash) {
          f.session.send("/status")
          assertNull(f.thread.previous)
          own = mine("/opt/two")
        }
        else { looks = 0; changesAt = 1 }
        f.session.submit("go on")
        f.idle()
        assertFalse(f.sent().any { HANDOFF_START in it.second }, "$slash")
        assertEquals(listOf("go on"), f.session.queued.value.map { it.text }, "$slash")
        assertTrue("My agent was changed in Settings" in f.notices().last(), "$slash")
        assertTrue(f.thread.opening && f.thread.handoffDue)
      }
    }
  }

  @Test
  fun `a return to an agent that still waits for the conversation holds it to the program that the user confirmed`() = withTempHome {
    agentTest { scope ->
      val agents = SwitchAgents()
      fun mine(command: String) = AgentDefinition("custom:mine", "My agent", learnsModes = true, custom = j3.settings.CustomAgent("custom:mine", "My agent", listOf(command)), connect = agents.codex.connect)
      var own = mine("/opt/one")
      agents.next.modes = listOf("default")
      val f = fixture(scope, agents = agents, byId = { if (it == "custom:mine") own else agents.byId(it) })
      f.session.send("first")
      f.to(own)
      f.session.send("/status")
      f.to(agents.claude)
      assertEquals(SwitchResult.Done, f.session.switchBack())
      own = mine("/opt/two")
      f.session.submit("go on")
      f.idle()
      assertFalse(f.sent().any { HANDOFF_START in it.second })
      assertEquals(listOf("go on"), f.session.queued.value.map { it.text })
    }
  }

  @Test
  fun `a crash after a slash command went leaves no free way back`() = withTempHome { home ->
    agentTest { scope ->
      val f = talked(scope)
      f.to(f.agents.codex)
      val held = CompletableDeferred<Unit>()
      f.agents.next = SwitchAgents.Plan().apply { answer = { held.complete(Unit); kotlinx.coroutines.awaitCancellation() } }
      val turn = scope.launch { f.session.send("/status") }
      withTimeout(10_000) { held.await() }
      val left = filesAtCrash(j3.J3Paths.threads(), home.resolve("crash"))
      turn.cancel()
      val again = fixture(scope, ThreadStore(left), f.agents, f.id)
      assertTrue(again.session.switchBack() is SwitchResult.Refused)
      assertEquals(listOf(null, true, true), again.thread.let { listOf(it.previous, it.handoffDue, it.opening) })
      // A refusal that ended its turn leaves the way back.
      val refused = talked(scope)
      refused.to(refused.agents.codex)
      refused.agents.next = SwitchAgents.Plan().apply { answer = { listOf(AgentEvent.Failed("sign in", signIn = true)) } }
      refused.session.send("go on")
      val opened = fixture(scope, ThreadStore(), refused.agents, refused.id)
      assertEquals(SwitchResult.Done, opened.session.switchBack())
    }
  }

  @Test
  fun `a rewind in a thread that changed its agent writes no notice about a new session, and the text names who got it`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.to(f.agents.codex)
      f.session.send("go on")
      assertEquals("Codex" to "Codex", f.users().last().handover!!.let { it.agentName to it.to })
      f.session.send("more")
      f.session.rewind(f.users().last().key, restoreFiles = false)
      assertFalse(NEW_SESSION_NOTICE in f.notices())
      // Undo brings all of it back.
      val cut = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Cut>().single().key
      assertTrue(cutIsLast(f.store.transcript(f.id), cut))
    }
  }

  @Test
  fun `a free way back does not stop a message that has started meanwhile`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.to(f.agents.codex)
      f.agents.next.holds = { true }
      f.agents.next.answer = { emptyList() }
      f.session.submit("go on")
      f.await("it runs") { f.codex.firstOrNull()?.holding?.isCompleted == true }
      assertEquals(SwitchResult.LookAgain, f.session.switchBack(onlyIdle = true))
      assertTrue(f.session.busy && f.codex.single().cancels.get() == 0)
      f.codex.single().finish()
      f.idle()
    }
  }

  @Test
  fun `a return that was asked about does not stop a message that the user did not see`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.to(f.agents.codex)
      val seen = f.session.switchSeen(f.agents.claude)!!
      f.agents.next.holds = { true }
      f.agents.next.answer = { emptyList() }
      f.session.submit("go on")
      f.await("it runs") { f.codex.firstOrNull()?.holding?.isCompleted == true }
      assertEquals(SwitchResult.LookAgain, f.session.switchAgent(f.agents.claude, seen))
      assertTrue(f.session.busy && f.codex.single().cancels.get() == 0)
      f.codex.single().finish()
      f.idle()
    }
  }

  @Test
  fun `another program that is confirmed knows nothing of what the first one listed`() = withTempHome {
    agentTest { scope ->
      val agents = SwitchAgents()
      fun mine(command: String) = AgentDefinition("custom:mine", "My agent", modeIds = mapOf(PermissionMode.SUPERVISED to "s"), custom = j3.settings.CustomAgent("custom:mine", "My agent", listOf(command)), connect = agents.codex.connect)
      var own = mine("/opt/one")
      val f = fixture(scope, agents = agents, byId = { if (it == "custom:mine") own else agents.byId(it) })
      f.session.send("first")
      f.to(own)
      agents.next.models = listOf(ModelChoice("m", "M"))
      agents.next.answer = { listOf(AgentEvent.Failed("Sign in", signIn = true)) }
      f.session.submit("go on")
      f.idle()
      assertEquals(1, f.session.models.value.size)
      own = mine("/opt/two")
      assertEquals(SwitchResult.Done, f.to(own))
      assertEquals(emptyList<ModelChoice>() to null, f.session.models.value to f.session.promptCapabilities.value)
    }
  }

  @Test
  fun `another program that the user confirms under the same id starts fresh, in the mode that was asked about`() = withTempHome {
    agentTest { scope ->
      val agents = SwitchAgents()
      fun mine(command: String, vararg modes: PermissionMode) = AgentDefinition("custom:mine", "My agent", modeIds = modes.associateWith { it.name }, custom = j3.settings.CustomAgent("custom:mine", "My agent", listOf(command)), connect = agents.codex.connect)
      var own = mine("/opt/one", PermissionMode.SUPERVISED, PermissionMode.AUTO)
      val f = fixture(scope, agents = agents, byId = { if (it == "custom:mine") own else agents.byId(it) })
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.AUTO) }
      f.session.send("first")
      assertEquals(SwitchResult.Done, f.to(own))
      f.store.update(f.id) { it.copy(sessionId = "of-the-first-program", modelId = "m-1", effortId = "high") }
      own = mine("/opt/two", PermissionMode.SUPERVISED)
      val seen = f.session.switchSeen(own)!!
      assertEquals("Auto becomes Supervised. My agent has no Auto.", seen.modeNote)
      assertEquals(SwitchResult.Done, f.session.switchAgent(own, seen))
      assertEquals(listOf(null, null, null, PermissionMode.SUPERVISED), f.thread.let { listOf(it.sessionId, it.modelId, it.effortId, it.permissionMode) })
      f.session.send("go on")
      assertNull(f.codex.single().askedToResume)
      assertTrue(HANDOFF_START in f.sent().last().second)
    }
  }

  @Test
  fun `a rewind while the first switch waits keeps its notice, for the way back`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.session.send("second")
      f.to(f.agents.codex)
      f.session.rewind(f.users().last().key, restoreFiles = false)
      assertTrue(NEW_SESSION_NOTICE in f.notices())
    }
  }

  @Test
  fun `the question knows of the conversation of another thread that is still due`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      val seen = f.session.switchSeen(f.agents.codex)!!
      assertNull(seen.sent.continues)
      val other = f.store.create("/tmp", f.agents.claude.id, null, "The other").id
      f.store.append(other, TranscriptItem.UserMessage("t1-u", "what the other said"))
      f.store.update(f.id) { it.copy(continues = other) }
      assertEquals(other, f.session.switchSeen(f.agents.codex)!!.sent.continues)
      assertEquals(SwitchResult.LookAgain, f.session.switchAgent(f.agents.codex, seen))
    }
  }

  @Test
  fun `an Undo that is under way when the user confirms makes it look again`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.session.send("hidden")
      f.session.rewind(f.users().last().key, restoreFiles = false)
      val seen = f.session.switchSeen(f.agents.codex)!!
      val cut = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Cut>().single().key
      // The cut goes between the press and the write of the thread.
      val undo = scope.launch { f.session.whileIdleForTest { delay(100); f.store.remove(f.id, cut) } }
      f.await("the Undo runs") { f.session.busy }
      assertEquals(SwitchResult.LookAgain, f.session.switchAgent(f.agents.codex, seen))
      undo.join()
      assertEquals("claude-test", f.thread.agentId)
    }
  }

  @Test
  fun `a Done that waits when the agent changes does not make the thread unread later`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      f.session.agentsDoneWaitMs = 100
      f.session.waitDoneForTest()
      f.to(f.agents.codex)
      val finished = f.thread.finishedAt
      delay(300)
      assertEquals(finished, f.thread.finishedAt)
      assertNull(f.session.liveWork.value.pendingDone)
    }
  }

  @Test
  fun `a deletion during the change ends in a refusal, and waits for the change`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      val seen = f.session.switchSeen(f.agents.codex)!!
      f.session.switchSeams.at = { if (it == SwitchStep.CHANGING) f.store.delete(f.id) }
      assertTrue(f.session.switchAgent(f.agents.codex, seen) is SwitchResult.Refused)
      val other = talked(scope)
      val look = other.session.switchSeen(other.agents.codex)!!
      val (held, goOn) = CompletableDeferred<Unit>() to CompletableDeferred<Unit>()
      other.session.switchSeams.at = { if (it == SwitchStep.CHANGING) { held.complete(Unit); goOn.await() } }
      val change = scope.launch { other.session.switchAgent(other.agents.codex, look) }
      held.await()
      val retires = scope.launch { other.session.retire() }
      delay(100)
      assertTrue(retires.isActive)
      goOn.complete(Unit)
      change.join()
      // The deletion came first: the thread that goes away is not given another agent.
      assertEquals("claude-test", other.thread.agentId)
      withTimeout(5_000) { retires.join() }
    }
  }

  @Test
  fun `the old connection starts no worker and writes no notice after the switch`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      val old = f.claude.single()
      // The process of the old agent ends after it was let go.
      f.to(f.agents.codex)
      val rows = f.store.transcript(f.id)
      old.exited.complete(1)
      old.ended.complete(j3.agents.AgentEnd())
      delay(100)
      assertEquals(rows, f.store.transcript(f.id))
      assertFalse(f.session.busy)
    }
  }

  @Test
  fun `a thread with old turns names Claude Code for them while the switch waits`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.store.append(f.id, TranscriptItem.UserMessage("t1-u", "before j3 kept the agent"))
      f.to(f.agents.codex)
      assertEquals("claude-test", agentOfTurn(f.store.transcript(f.id), 1, f.thread))
      f.session.send("go on")
      assertEquals(listOf("claude-test", "codex-test"), listOf(1, 2).map { agentOfTurn(f.store.transcript(f.id), it, f.thread) })
    }
  }

  @Test
  fun `A to B to C and back gives A's session`() = withTempHome {
    agentTest { scope ->
      val agents = SwitchAgents()
      val third = AgentDefinition("third", "Third", learnsModes = true) { error("not started") }
      val f = fixture(scope, agents = agents, byId = { if (it == "third") third else agents.byId(it) })
      f.session.send("first")
      val session = f.thread.sessionId
      f.to(agents.codex)
      assertEquals(SwitchResult.Done, f.to(third))
      assertEquals("third" to "claude-test", f.thread.agentId to f.thread.previous!!.agent.id)
      f.session.switchBack()
      assertEquals(listOf("claude-test", session, 3), f.thread.let { listOf(it.agentId, it.sessionId, it.segment) })
    }
  }

  @Test
  fun `a file that cannot be written changes the agent all the same, or not at all`() = withTempHome {
    agentTest { scope ->
      val f = talked(scope)
      val folder = j3.J3Paths.threads().resolve(f.id)
      // The disk refuses the thread file: the running app has the new agent, and the file catches up.
      java.nio.file.Files.createDirectory(folder.resolve("thread.json.tmp"))
      assertEquals(SwitchResult.Done, f.to(f.agents.codex))
      java.nio.file.Files.delete(folder.resolve("thread.json.tmp"))
      f.session.send("go on")
      assertEquals("codex", f.sent().last().first)
      assertEquals("codex-test", ThreadStore().get(f.id)!!.agentId)
    }
  }
}
