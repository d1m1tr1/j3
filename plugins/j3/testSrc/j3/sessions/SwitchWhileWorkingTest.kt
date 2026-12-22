package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentEnd
import j3.agents.AgentEvent
import j3.agents.PermissionChoice
import j3.agents.agentTest
import j3.threads.BackgroundStart
import j3.threads.TRIAL_OUTPUT
import j3.threads.TRIAL_PATH
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

private const val WORK_TASK = "bii5195wh"
private const val WORK_PROJECT = "-private-tmp-j3-spike-work"

/** A change of agent while the agent works: what stops, what is signalled, and what a new start waits for (rulings 9 and 13 of #82). */
class SwitchWhileWorkingTest {
  private val said = AgentEvent.MessageChunk("done")
  private val ended = AgentEvent.TurnEnded("end_turn")
  private val followed = BackgroundStart(WORK_TASK, "/private/tmp/claude-501/$WORK_PROJECT/s-1/tasks/$WORK_TASK.output")
  private fun command() = trialEvents(start = followed, output = TRIAL_OUTPUT.replace(TRIAL_PATH, followed.outputPath))

  /** j3 10; the agent 20 with its program 21; the command's shell 30 and its child 31; another command 60 of the same agent. */
  private fun table() = FakeTable().apply {
    val now = System.currentTimeMillis()
    add(1, null, 0); add(10, 1, 100); add(20, 10, 200); add(21, 20, 210); add(30, 21, now); add(31, 30, now + 1); add(60, 21, 600)
    writersOf = { p -> if (p.toString() == followed.outputPath) Observed.Complete(setOf(30L, 31L)) else Observed.Complete(emptySet()) }
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents, val table: FakeTable, val record: Path) {
    val thread get() = store.get(id)!!
    fun items() = store.transcript(id)
    fun live() = session.liveWork.value.entries
    fun background() = items().filterIsInstance<TranscriptItem.Background>()
    fun notices() = items().filterIsInstance<TranscriptItem.Notice>().map { it.text }
    fun sent() = agents.claimed.map { (agent, text) -> agent.removeSuffix("-test") to text.substringAfter("$HANDOFF_END\n\n") }
    val claude get() = agents.of("claude-test")
    val codex get() = agents.of("codex-test")
    fun waiting() = session.queued.value.map { it.text }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Sent ${sent()}, live ${live()}, notices ${notices()}", e) }
    }
    suspend fun idle() = await("the session is idle") { !session.busy }
    suspend fun seen(agent: AgentDefinition = agents.codex) = session.switchSeen(agent)!!
  }

  private fun fixture(scope: CoroutineScope, home: Path, answer: (String) -> List<AgentEvent> = { listOf(said) }, holds: (String) -> Boolean = { it == "first" }, talk: j3.talk.TalkLink = j3.talk.TalkLink.NONE): Fixture {
    val config = home.resolve("claude-config")
    val record = Files.createDirectories(config.resolve("projects").resolve(WORK_PROJECT)).resolve("s-1.jsonl")
    Files.writeString(record, "{\"type\":\"user\"}\n")
    val store = ThreadStore()
    val agents = SwitchAgents()
    val table = table()
    agents.next.process = table.id(20)
    agents.next.session = "s-1"
    agents.next.answer = { if (holds(it)) answer(it) else answer(it) + if (answer(it).lastOrNull() is AgentEvent.TurnEnded) emptyList() else listOf(ended) }
    agents.next.holds = holds
    val id = store.create("/tmp", agents.claude.id, null, "Totals").id
    val session = ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, claudeConfig = { config }, processes = table, talk = talk)
    session.recordPollMs = 20
    session.liveCheckMs = 20
    session.agentsDoneWaitMs = 50
    session.rootSlackBeforeMs = 60_000
    session.liveStop.killMs = 200
    session.liveStop.lookMs = 50
    return Fixture(store, id, session, agents, table, record)
  }

  /** The turn `first` runs, held open, with what [answer] gives first. */
  private suspend fun running(scope: CoroutineScope, home: Path, answer: (String) -> List<AgentEvent> = { listOf(said) }): Fixture {
    val f = fixture(scope, home, { if (it == "first") answer(it) else listOf(said) })
    f.session.submit("first")
    f.await("the turn runs") { f.claude.firstOrNull()?.holding?.isCompleted == true }
    return f
  }

  /** An idle thread with a command that runs in the background, whose process j3 knows ([known]) or not. */
  private suspend fun withCommand(scope: CoroutineScope, home: Path, known: Boolean = true): Fixture {
    val f = fixture(scope, home, { if (it == "first") command() + said else listOf(said) }, holds = { false })
    if (!known) f.table.writersOf = { Observed.Complete(emptySet()) }
    f.session.send("first")
    if (known) f.await("j3 knows the process") { f.live().single().identity != null } else f.await("the command runs") { f.live().size == 1 }
    return f
  }

  @Test
  fun `the reply stops, a subagent and the command read Stopped, and then the agent changes`() = withTempHome { home ->
    agentTest { scope ->
      val f = running(scope, home) { command() + OPEN_SUBAGENT + said }
      f.await("j3 knows the process") { f.live().singleOrNull()?.identity != null }
      val seen = f.seen()
      assertNotNull(seen.reply)
      assertEquals(listOf(true), seen.work.values.toList())
      assertEquals(SwitchResult.Done, f.session.switchAgent(f.agents.codex, seen))
      assertEquals("codex-test" to ThreadState.IDLE, f.thread.agentId to f.thread.state)
      assertEquals(j3.threads.TurnOutcome.STOPPED, f.thread.outcome)
      assertTrue("Stopped." in f.notices())
      f.await("the command is stopped") { f.background().single().state == "stopped" }
      assertEquals(listOf("TERM 30", "TERM 31"), f.table.signals.sorted().reversed().sortedBy { it })
      assertEquals(1, f.claude.single().cancels.get())
      assertTrue(f.claude.single().closed)
      assertEquals(listOf("claude" to "first"), f.sent())
      assertEquals(0, f.thread.live.commands)
    }
  }

  @Test
  fun `the question names a command with its token hidden, and whether j3 can stop it`() = withTempHome { home ->
    agentTest { scope ->
      for (known in listOf(true, false)) {
        val f = fixture(scope, home, { command().map { event -> if (event is AgentEvent.ToolCallUpdated && event.command != null) event.copy(command = "npm run dev --api-key=sk-live-1234567890abcdef") else event } + said }, holds = { false })
        if (!known) f.table.writersOf = { Observed.Complete(emptySet()) }
        f.session.send("first")
        if (known) f.await("j3 knows the process") { f.live().single().identity != null }
        val command = f.seen().commands.single()
        assertEquals(known, command.knows)
        assertTrue("sk-live" !in command.text && "npm run dev" in command.text, command.text)
      }
    }
  }

  @Test
  fun `the question hides a secret of j3's own tools in a command, which only the session knows, also where the command is cut`() = withTempHome { home ->
    agentTest { scope ->
      // No shape gives it away: what masks a command as it is recorded leaves it.
      val secret = "quiet harbour lantern forty"
      val talk = object : j3.talk.TalkLink by j3.talk.TalkLink.NONE { override fun secretsOf(threadId: String) = listOf(secret) }
      for (before in listOf("npm run dev ", "npm run dev " + "x".repeat(56) + " ")) {
        val f = fixture(scope, home, { command().map { event -> if (event is AgentEvent.ToolCallUpdated && event.command != null) event.copy(command = "$before$secret now") else event } + said }, holds = { false }, talk = talk)
        f.session.send("first")
        f.await("the command runs") { f.live().size == 1 }
        // The record of the command has it: the question is what hides it.
        assertTrue(secret in f.live().single().command)
        val text = f.seen().commands.single().text
        assertTrue(text.startsWith("npm run dev") && "quiet" !in text && "harbour" !in text, text)
      }
    }
  }

  @Test
  fun `a background subagent gets no signal and reads Stopped when its agent is closed`() = withTempHome { home ->
    agentTest { scope ->
      val f = fixture(scope, home, { if (it == "first") subagentEvents() + said else listOf(said) }, holds = { false })
      f.session.send("first")
      f.await("the subagent runs") { f.live().singleOrNull()?.kind == LiveKind.SUBAGENT }
      val seen = f.seen()
      assertEquals(null to 1, seen.reply to seen.work.size)
      assertEquals(SwitchResult.Done, f.session.switchAgent(f.agents.codex, seen))
      assertEquals(LiveState.STOPPED, f.live().single().state)
      assertEquals("stopped" to emptyList<String>(), f.background().single().state to f.table.signals)
      f.session.send("go on")
      assertEquals("codex" to "go on", f.sent().last())
    }
  }

  @Test
  fun `the old agent gets no message - no stop request and no queued one`() = withTempHome { home ->
    agentTest { scope ->
      val f = withCommand(scope, home)
      // An ordinary Stop asks the agent; the confirmation takes its place.
      val seen = f.seen()
      assertEquals(SwitchResult.Done, f.session.switchAgent(f.agents.codex, seen))
      f.await("the command is stopped") { f.background().single().state == "stopped" }
      assertEquals(listOf("claude" to "first"), f.sent())
      assertEquals(false, f.live().single().stop?.asked)
      assertEquals(emptyList<String>(), f.waiting())
    }
  }

  @Test
  fun `a command with a kept identity gets SIGTERM at once and SIGKILL later, and nothing else is signalled`() = withTempHome { home ->
    agentTest { scope ->
      val f = withCommand(scope, home)
      f.table.procs.getValue(30).immune = true
      f.table.procs.getValue(31).immune = true
      f.session.switchAgent(f.agents.codex, f.seen())
      f.await("SIGTERM") { "TERM 30" in f.table.signals }
      assertFalse(f.table.signals.any { it.startsWith("KILL") })
      f.await("SIGKILL") { "KILL 30" in f.table.signals && "KILL 31" in f.table.signals }
      // Not the agent, not its program, and not the command that the question did not name.
      assertEquals(setOf("30", "31"), f.table.signals.map { it.substringAfter(' ') }.toSet())
      // It outlived its stop: it runs, and says what became of the stop. It holds no start of the new agent.
      f.await("the stop failed") { f.live().single().state == LiveState.RUNNING }
      assertEquals(StopFailure.OUTLIVED to 30L, f.live().single().stop!!.let { it.failure to it.outlived })
      f.session.send("go on")
      assertEquals("codex" to "go on", f.sent().last())
    }
  }

  @Test
  fun `a kept pid that now has another start is not signalled`() = withTempHome { home ->
    agentTest { scope ->
      val f = withCommand(scope, home)
      val seen = f.seen()
      f.session.liveCheckMs = 60_000
      delay(50)
      f.table.add(30, 1, 999)
      f.table.procs.getValue(31).living = false
      f.session.switchAgent(f.agents.codex, seen)
      delay(400)
      assertEquals(emptyList<String>(), f.table.signals)
      f.session.send("go on")
      assertEquals("codex", f.sent().last().first)
    }
  }

  @Test
  fun `a command with no kept identity gets no signal, does not read Stopping, and does not hold the switch`() = withTempHome { home ->
    agentTest { scope ->
      val f = withCommand(scope, home, known = false)
      val states = java.util.concurrent.CopyOnWriteArrayList<LiveState>()
      val watch = scope.async { f.session.liveWork.collect { s -> s.entries.firstOrNull()?.let { states += it.state } } }
      val seen = f.seen()
      assertEquals(listOf(false), seen.work.values.toList())
      assertEquals(SwitchResult.Done, f.session.switchAgent(f.agents.codex, seen))
      f.session.send("go on")
      assertEquals("codex" to "go on", f.sent().last())
      watch.cancel()
      assertFalse(LiveState.STOPPING in states)
      assertEquals(emptyList<String>(), f.table.signals)
      // j3 cannot see whether it lives. It reads as ended with its session, as at every close of an agent.
      assertEquals("gone", f.background().single().state)
    }
  }

  @Test
  fun `a command of an earlier session is stopped too`() = withTempHome { home ->
    agentTest { scope ->
      val f = withCommand(scope, home)
      // The agent went away, and the command lives on. Another one has the thread since.
      f.session.close()
      f.session.send("second")
      assertEquals(LiveState.RUNNING, f.live().single { it.identity != null }.state)
      val seen = f.seen()
      f.session.switchAgent(f.agents.codex, seen)
      f.await("it is stopped") { f.background().first().state == "stopped" }
      assertTrue("TERM 30" in f.table.signals)
    }
  }

  @Test
  fun `another reply, more work, and work whose process j3 lost or found since make it look again, and nothing stops`() = withTempHome { home ->
    agentTest { scope ->
      val f = running(scope, home) { command() + said }
      f.await("j3 knows the process") { f.live().singleOrNull()?.identity != null }
      val seen = f.seen()
      val key = seen.work.keys.single()
      for (before in listOf(seen.copy(reply = null), seen.copy(reply = seen.reply!! - 1), seen.copy(work = emptyMap()), seen.copy(work = mapOf(key to false)), seen.copy(work = mapOf(key.copy(owner = 99) to true)))) {
        assertEquals(SwitchResult.LookAgain, f.session.switchAgent(f.agents.codex, before))
      }
      assertEquals(0 to emptyList<String>(), f.claude.single().cancels.get() to f.table.signals)
      assertTrue(f.session.busy)
      assertEquals(LiveState.RUNNING, f.live().single().state)
      // A message that waits goes on as before.
      f.session.submit("second")
      f.claude.single().finish()
      f.await("it went") { f.sent().size == 2 }
    }
  }

  @Test
  fun `work that ended meanwhile does not hold the switch`() = withTempHome { home ->
    agentTest { scope ->
      val f = running(scope, home) { command() + said }
      f.await("j3 knows the process") { f.live().singleOrNull()?.identity != null }
      val seen = f.seen()
      f.claude.single().finish()
      f.idle()
      f.table.procs.getValue(30).living = false
      f.table.procs.getValue(31).living = false
      f.await("the command ended") { f.background().single().state != "running" }
      // The reply grew no longer than it was, so the words of the question still hold.
      assertEquals(SwitchResult.Done, f.session.switchAgent(f.agents.codex, seen))
      assertEquals(emptyList<String>(), f.table.signals)
      assertEquals(0, f.claude.single().cancels.get())
    }
  }

  @Test
  fun `an open approval of the old agent is closed and never reaches the new one`() = withTempHome { home ->
    agentTest { scope ->
      val f = running(scope, home) {
        listOf(said, AgentEvent.ToolCallStarted("c", "rm x", "execute"), AgentEvent.PermissionAsked("r1", "c", "rm x", listOf(PermissionChoice("yes", "Yes", allows = true, once = true))))
      }
      f.await("it asks") { f.thread.state == ThreadState.WAITING }
      val card = f.items().filterIsInstance<TranscriptItem.Permission>().single()
      assertEquals(SwitchResult.Done, f.session.switchAgent(f.agents.codex, f.seen()))
      assertTrue(f.items().filterIsInstance<TranscriptItem.Permission>().single().resolved)
      f.session.answer(card.key, "yes", card.revision)
      f.session.send("go on")
      assertEquals(null, f.items().filterIsInstance<TranscriptItem.Permission>().single().chosenId)
      assertEquals(null, f.thread.waitingOn)
    }
  }

  @Test
  fun `a new start waits for the old agent's end, and an end that says nothing is left lets it go on`() = withTempHome { home ->
    agentTest { scope ->
      for (end in listOf(AgentEnd(), AgentEnd(unsure = true))) {
        val f = fixture(scope, home)
        f.agents.next.endsAtClose = false
        f.agents.next.holds = { false }
        f.agents.next.answer = { listOf(said, ended) }
        f.session.send("first")
        f.session.switchAgent(f.agents.codex, f.seen())
        val old = f.claude.single()
        f.session.submit("go on")
        delay(100)
        assertEquals(emptyList<SwitchAgents.Connection>(), f.codex)
        old.exited.complete(0)
        old.ended.complete(end)
        f.await("the new one starts") { f.sent().lastOrNull() == "codex" to "go on" }
        f.idle()
      }
    }
  }

  @Test
  fun `another program under the same id starts after the first one has ended`() = withTempHome { home ->
    agentTest { scope ->
      val table = table()
      val store = ThreadStore()
      val agents = SwitchAgents()
      fun mine(command: String) = AgentDefinition("custom:mine", "My agent", modeIds = agents.codex.modeIds, custom = j3.settings.CustomAgent("custom:mine", "My agent", listOf(command)), connect = agents.codex.connect)
      var own = mine("/opt/one")
      val id = store.create("/tmp", agents.claude.id, null, "Totals").id
      val session = ThreadSession(id, store, agents.claude, scope, currentAgent = { if (it == "custom:mine") own else agents.byId(it) }, claudeConfig = { home.resolve("claude-config") }, processes = table)
      session.send("first")
      assertEquals(SwitchResult.Done, session.switchAgent(own, session.switchSeen(own)!!))
      agents.next.endsAtClose = false
      session.send("/status")
      val first = agents.of("codex-test").single()
      own = mine("/opt/two")
      assertEquals(SwitchResult.Done, session.switchAgent(own, session.switchSeen(own)!!))
      session.submit("go on")
      delay(150)
      assertEquals(1, agents.of("codex-test").size)
      first.exited.complete(0)
      first.ended.complete(AgentEnd())
      withTimeout(10_000) { while (agents.of("codex-test").getOrNull(1)?.prompts?.size != 1) delay(5) }
    }
  }

  @Test
  fun `when the old agent still runs at the limit nothing is sent, and the message waits`() = withTempHome { home ->
    agentTest { scope ->
      // It does not end, it cannot tell and its process is there, or it left a process that lives.
      for (end in listOf(null, AgentEnd(unsure = true), AgentEnd(listOf(ProcessHandle.current())))) {
        val f = fixture(scope, home)
        f.agents.next.endsAtClose = false
        f.agents.next.holds = { false }
        f.agents.next.answer = { listOf(said, ended) }
        f.session.closingWaitMs = 100
        f.session.send("first")
        f.session.switchAgent(f.agents.codex, f.seen())
        val rows = f.items().size
        end?.let { f.claude.single().ended.complete(it) }
        f.session.submit("go on")
        f.idle()
        assertEquals(emptyList<SwitchAgents.Connection>(), f.codex)
        assertEquals(listOf("go on"), f.waiting())
        assertEquals("Not sent: Claude Code has not closed yet. The message is in the queue: edit it or remove it.", f.notices().last())
        assertEquals(rows + 1, f.items().size)
        assertTrue(f.thread.opening && f.thread.previous != null && f.thread.handoffDue)
        // A return waits for it as well: it would open the same session twice.
        assertEquals(SwitchResult.Done, f.session.switchBack())
        f.session.sendNow(f.session.queued.value.single().id).join()
        f.idle()
        assertEquals(1, f.claude.size)
        if (end == null) {
          f.claude.single().ended.complete(AgentEnd())
          f.session.sendNow(f.session.queued.value.single().id).join()
          f.await("it goes on in its session") { f.sent().last() == "claude" to "go on" }
          assertEquals(f.claude.first().session, f.claude.last().askedToResume)
          f.idle()
        }
      }
    }
  }

  @Test
  fun `a Stop during the wait ends the wait`() = withTempHome { home ->
    agentTest { scope ->
      val f = fixture(scope, home)
      f.agents.next.endsAtClose = false
      f.agents.next.holds = { false }
      f.agents.next.answer = { listOf(said, ended) }
      f.session.send("first")
      f.session.switchAgent(f.agents.codex, f.seen())
      f.session.submit("go on")
      delay(50)
      assertTrue(f.session.busy)
      f.session.stop()
      f.idle()
      assertEquals(emptyList<SwitchAgents.Connection>(), f.codex)
      // It did not go: it is out of the chat and waits.
      assertEquals(listOf("go on"), f.waiting())
    }
  }

  @Test
  fun `an agent that does not answer the cancel is closed, and the switch goes on`() = withTempHome { home ->
    agentTest { scope ->
      val f = running(scope, home)
      f.claude.single().plan.cancels = false
      f.session.cancelTimeoutMs = 100
      assertEquals(SwitchResult.Done, f.session.switchAgent(f.agents.codex, f.seen()))
      assertTrue(f.claude.single().closed)
      f.session.send("go on")
      assertEquals("codex" to "go on", f.sent().last())
    }
  }

  @Test
  fun `an agent that the Stop had to close is waited for too, and one that was closed just before the switch`() = withTempHome { home ->
    agentTest { scope ->
      for (before in listOf(false, true)) {
        val f = running(scope, home)
        val old = f.claude.single()
        old.plan.cancels = false
        old.plan.endsAtClose = false
        f.session.cancelTimeoutMs = 50
        if (before) {
          f.session.stop()
          f.await("it is closed") { old.closed }
          f.idle()
        }
        assertEquals(SwitchResult.Done, f.session.switchAgent(f.agents.codex, f.seen()))
        assertTrue(old.closed)
        f.agents.next = SwitchAgents.Plan().apply { answer = { listOf(said, ended) } }
        f.session.submit("go on")
        delay(100)
        assertEquals(emptyList<SwitchAgents.Connection>(), f.codex, "$before")
        old.ended.complete(AgentEnd())
        f.await("the new one starts") { f.sent().last() == "codex" to "go on" }
        f.idle()
      }
    }
  }

  @Test
  fun `an agent that left a process before the switch holds the start`() = withTempHome { home ->
    agentTest { scope ->
      val f = running(scope, home)
      f.claude.single().plan.endsAtClose = false
      f.session.closingWaitMs = 100
      f.session.close()
      f.idle()
      f.claude.single().ended.complete(AgentEnd(listOf(ProcessHandle.current())))
      assertEquals(SwitchResult.Done, f.session.switchAgent(f.agents.codex, f.seen()))
      f.session.submit("go on")
      f.idle()
      assertEquals(emptyList<SwitchAgents.Connection>(), f.codex)
      assertEquals(listOf("go on"), f.waiting())
    }
  }

  @Test
  fun `a start waits for the SIGKILL of a child whose command has ended already`() = withTempHome { home ->
    agentTest { scope ->
      val f = withCommand(scope, home)
      f.session.close()
      f.table.procs.getValue(31).immune = true
      f.session.liveStop.killMs = 400
      assertTrue(f.session.stopLive(listOf(f.live().single().key)))
      f.await("the command reads stopped, and its child lives") { f.background().single().state == "stopped" }
      f.session.switchAgent(f.agents.codex, f.seen())
      f.session.submit("go on")
      delay(50)
      assertEquals(emptyList<SwitchAgents.Connection>(), f.codex)
      f.await("the new one starts") { f.codex.isNotEmpty() }
      assertTrue("KILL 31" in f.table.signals)
      f.idle()
    }
  }

  @Test
  fun `a command of the old agent that lives on neither holds the Done of the new one nor tells one`() = withTempHome { home ->
    agentTest { scope ->
      val f = withCommand(scope, home)
      f.table.procs.getValue(30).immune = true
      f.table.procs.getValue(31).immune = true
      f.session.switchAgent(f.agents.codex, f.seen())
      f.await("it outlived the stop") { f.live().single().stop?.failure == StopFailure.OUTLIVED }
      f.session.send("go on")
      val finished = f.thread.finishedAt
      assertEquals(f.thread.turnFinishedAt, finished)
      assertEquals(1, f.thread.live.commands)
      f.table.procs.getValue(30).living = false
      f.table.procs.getValue(31).living = false
      f.await("the item has its end") { f.background().single().state != "running" }
      delay(200)
      assertEquals(finished, f.thread.finishedAt)
    }
  }

  @Test
  fun `after a restart a command of the old agent still holds no Done of the new one`() = withTempHome { home ->
    agentTest { scope ->
      val f = withCommand(scope, home)
      f.await("the process is kept") { f.background().single().pid != null }
      // It outlives the change, as one whose stop did not reach it.
      for (pid in listOf(30L, 31L)) f.table.procs.getValue(pid).immune = true
      f.session.switchAgent(f.agents.codex, f.seen())
      f.agents.next.process = null
      f.session.send("go on")
      // As after a restart of the app: no session of this run started the command.
      f.session.forgetStarts()
      val agents = SwitchAgents()
      agents.next.holds = { false }
      val again = ThreadSession(f.id, ThreadStore(), agents.codex, scope, currentAgent = agents::byId, claudeConfig = { home.resolve("claude-config") }, processes = f.table)
      again.swept.join()
      withTimeout(5_000) { while (again.liveWork.value.live.isEmpty()) delay(10) }
      assertTrue(again.liveWork.value.live.single().before)
    }
  }

  @Test
  fun `a stop that never ends does not hold a start beyond the limit`() = withTempHome { home ->
    agentTest { scope ->
      val f = withCommand(scope, home)
      for (pid in listOf(30L, 31L)) f.table.procs.getValue(pid).immune = true
      f.session.liveStop.killMs = 60_000
      f.session.closingWaitMs = 200
      f.session.switchAgent(f.agents.codex, f.seen())
      f.session.submit("go on")
      f.await("it is not held for ever") { !f.session.busy }
      assertEquals(emptyList<SwitchAgents.Connection>(), f.codex)
      assertEquals(listOf("go on"), f.waiting())
    }
  }

  @Test
  fun `an answer that never reaches the agent does not hold the change beyond its limit`() = withTempHome { home ->
    agentTest { scope ->
      val f = running(scope, home) { listOf(said, AgentEvent.QuestionAsked("q1", null, "Which?", listOf(j3.agents.QuestionField("a", "Which?", freeText = true)))) }
      f.await("it asks") { f.thread.state == ThreadState.WAITING }
      f.claude.single().plan.onAnswer = { kotlinx.coroutines.awaitCancellation() }
      f.session.switchWaitMs = 200
      val result = withTimeout(5_000) { f.session.switchAgent(f.agents.codex, f.seen()) }
      assertEquals(SwitchResult.NotStopped, result)
      assertEquals("claude-test", f.thread.agentId)
    }
  }

  @Test
  fun `a Stop of the change that comes late does not stop the new agent`() = withTempHome { home ->
    agentTest { scope ->
      repeat(20) {
        val f = running(scope, home)
        val switch = scope.async { f.session.switchAgent(f.agents.codex, f.seen()) }
        assertEquals(SwitchResult.Done, switch.await())
        f.session.send("go on")
        assertEquals(j3.threads.TurnOutcome.DONE, f.thread.outcome)
        assertEquals(0, f.codex.single().cancels.get())
      }
    }
  }

  @Test
  fun `a reply that never ends leaves the old agent and its commands, and says so`() = withTempHome { home ->
    agentTest { scope ->
      val f = running(scope, home) { command() + said }
      f.await("j3 knows the process") { f.live().singleOrNull()?.identity != null }
      f.claude.single().plan.cancels = false
      f.claude.single().plan.closeEndsTurn = false
      f.session.switchWaitMs = 200
      f.session.submit("second")
      assertEquals(SwitchResult.NotStopped, f.session.switchAgent(f.agents.codex, f.seen()))
      assertEquals("claude-test" to 0, f.thread.agentId to f.thread.segment)
      assertEquals("Claude Code did not stop, so the agent was not changed.", f.notices().last())
      assertEquals(emptyList<String>(), f.table.signals)
      f.claude.single().finish(AgentEvent.TurnEnded("cancelled"))
      f.idle()
      assertEquals(listOf("second"), f.waiting())
    }
  }

  @Test
  fun `a message typed while the old agent stops goes to the new one, and one from before waits`() = withTempHome { home ->
    agentTest { scope ->
      val f = running(scope, home)
      f.claude.single().plan.cancels = false
      f.session.submit("before")
      val seen = f.seen()
      val switch = scope.async { f.session.switchAgent(f.agents.codex, seen) }
      f.await("the reply is being stopped") { f.claude.single().cancels.get() > 0 }
      f.session.submit("typed meanwhile")
      f.claude.single().finish(AgentEvent.TurnEnded("cancelled"))
      assertEquals(SwitchResult.Done, switch.await())
      f.await("all went") { f.sent().size == 3 }
      assertEquals(listOf("claude" to "first", "codex" to "typed meanwhile", "codex" to "before"), f.sent())
      f.idle()
    }
  }

  @Test
  fun `A to B to back and A to B to C to back wait for each process that still closes`() = withTempHome { home ->
    agentTest { scope ->
      val f = fixture(scope, home)
      f.agents.next.endsAtClose = false
      f.agents.next.holds = { false }
      f.agents.next.answer = { listOf(said, ended) }
      f.session.send("first")
      f.session.switchAgent(f.agents.codex, f.seen())
      // Codex starts and asks for a sign-in: it is closed at the return, and waited for too.
      f.claude.single().ended.complete(AgentEnd())
      f.agents.next.answer = { listOf(AgentEvent.TurnEnded("cancelled")) }
      f.agents.next.takesMode = { false }
      f.session.send("go on")
      f.agents.next.takesMode = { true }
      f.agents.next.answer = { listOf(said, ended) }
      assertEquals(SwitchResult.Done, f.session.switchBack())
      f.session.submit("again")
      delay(50)
      assertEquals(1, f.claude.size)
      f.codex.forEach { it.ended.complete(AgentEnd()) }
      f.await("it goes on") { f.sent().last() == "claude" to "again" }
      f.idle()
    }
  }

  @Test
  fun `a new agent that started and refused is closed at a return`() = withTempHome { home ->
    agentTest { scope ->
      val f = fixture(scope, home, holds = { false })
      f.session.send("first")
      f.session.switchAgent(f.agents.codex, f.seen())
      // The start went well, and the Stop came before the message went.
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) f.session.stop() }
      f.session.send("go on")
      f.session.switchSeams.at = null
      assertFalse(f.codex.single().closed)
      assertEquals(SwitchResult.Done, f.session.switchBack())
      assertTrue(f.codex.single().closed)
    }
  }

  @Test
  fun `an entry that is stopping already is waited for, not stopped twice`() = withTempHome { home ->
    agentTest { scope ->
      val f = withCommand(scope, home)
      f.session.close()
      f.await("it lives on alone") { f.live().single().let { it.state == LiveState.RUNNING && !it.agentAlive } }
      f.table.procs.getValue(30).immune = true
      f.table.procs.getValue(31).immune = true
      f.session.liveStop.killMs = 300
      assertTrue(f.session.stopLive(listOf(f.live().single().key)))
      f.await("SIGTERM") { f.table.signals.size == 2 }
      f.session.switchAgent(f.agents.codex, f.seen())
      f.session.submit("go on")
      delay(50)
      assertEquals(emptyList<SwitchAgents.Connection>(), f.codex)
      f.await("the new one starts after the stop") { f.sent().last().first == "codex" }
      assertEquals(listOf("KILL 30", "KILL 31", "TERM 30", "TERM 31"), f.table.signals.sorted())
      f.idle()
    }
  }

  @Test
  fun `a late end in the old agent's record ends its item and does not touch the new segment`() = withTempHome { home ->
    agentTest { scope ->
      val f = withCommand(scope, home)
      f.table.procs.getValue(30).immune = true
      f.table.procs.getValue(31).immune = true
      f.session.switchAgent(f.agents.codex, f.seen())
      f.await("it outlived the stop") { f.live().single().stop?.failure == StopFailure.OUTLIVED }
      f.session.send("go on")
      val (thread, codex) = f.thread to f.codex.single()
      f.table.procs.getValue(30).living = false
      f.table.procs.getValue(31).living = false
      f.await("the item has its end") { f.background().single().state != "running" }
      assertEquals(listOf(thread.agentId, thread.segment, thread.sessionId, thread.usage, thread.permissionMode, ThreadState.IDLE), f.thread.let { listOf(it.agentId, it.segment, it.sessionId, it.usage, it.permissionMode, it.state) })
      assertFalse(codex.closed)
      assertEquals(0, f.thread.live.commands)
    }
  }
}
