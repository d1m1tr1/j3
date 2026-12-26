package j3.ui.chat

import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.sessions.SwitchAgents
import j3.sessions.SwitchCommand
import j3.sessions.SwitchResult
import j3.sessions.SwitchSeen
import j3.sessions.SwitchSent
import j3.sessions.ThreadSession
import j3.sessions.shortCommand
import j3.settings.CustomAgent
import j3.threads.AgentIdentity
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** What the question before a change of agent says, and that it says what is so (#82, S2). */
class SwitchQuestionTest {
  private fun agent(id: String, name: String, custom: Boolean = false) =
    AgentDefinition(id, name, learnsModes = true, custom = if (custom) CustomAgent(id, name, listOf("/opt/x")) else null) { error("not started") }

  private val codex = agent("codex", "Codex")
  private val whole = SwitchSent(any = true, omitted = false, first = false, plan = false, notes = false)

  private fun seen(sent: SwitchSent = whole, reply: Long? = null, subagents: Int = 0, commands: List<SwitchCommand> = emptyList(), note: String? = null) =
    SwitchSeen(0, AgentIdentity("codex"), PermissionMode.SUPERVISED, reply, emptyMap(), sent, subagents = subagents, commands = commands, modeNote = note)

  private fun asked(seen: SwitchSeen, to: AgentDefinition = codex, ran: SwitchRan = SwitchRan.NOTHING) = switchQuestion(to, seen, ranBy(seen, ran))

  private fun looksUp(name: String) = "$name can also look up older messages, command results and changes of this thread."

  @Test
  fun `the words of the board, for each agent of the catalogue and for an added one`() {
    val q = asked(seen())
    assertEquals("Switch to Codex?", q.title)
    assertEquals("The conversation so far goes to OpenAI with your next message. " + looksUp("Codex"), q.sent)
    assertEquals("The commands and edits so far, and attachments. Codex sees the files as they are now.", q.notTold)
    assertEquals(listOf(null, null, null), listOf(q.stops, q.keeps, q.mode))
    fun sent(to: AgentDefinition) = asked(seen(), to).sent
    assertEquals("The conversation so far goes to Anthropic with your next message. " + looksUp("Claude Code"), sent(agent("claude", "Claude Code")))
    assertEquals("The conversation so far goes to Google with your next message. " + looksUp("Gemini CLI"), sent(agent("gemini", "Gemini CLI")))
    assertEquals("The conversation so far goes to the model service you set up in OpenCode, with your next message. " + looksUp("OpenCode"), sent(agent("opencode", "OpenCode")))
    assertEquals("The conversation so far goes to My agent with your next message. j3 does not know where My agent sends it. " + looksUp("My agent"), sent(agent("custom:mine", "My agent", true)))
  }

  @Test
  fun `a long conversation says what of it goes, with nothing to hand over it says so, and another thread's conversation is named`() {
    fun sent(s: SwitchSent) = asked(seen(s)).sent.removeSuffix(" " + looksUp("Codex"))
    val long = whole.copy(omitted = true)
    assertEquals("Your first request, the accepted plan and the latest messages go to OpenAI with your next message.", sent(long.copy(first = true, plan = true)))
    assertEquals("Your first request and the latest messages go to OpenAI with your next message.", sent(long.copy(first = true)))
    assertEquals("The accepted plan and the latest messages go to OpenAI with your next message.", sent(long.copy(plan = true)))
    assertEquals("The latest messages go to OpenAI with your next message.", sent(long))
    // A plan in a conversation that goes whole needs no word of its own.
    assertEquals("The conversation so far goes to OpenAI with your next message.", sent(whole.copy(plan = true)))
    assertEquals("Nothing of the conversation goes with your next message.", sent(whole.copy(any = false)))
    assertEquals("The conversation so far goes to OpenAI with your next message. The conversation of \"Tidy {routes}\" goes too.", sent(whole.copy(continues = "x", continuesTitle = "Tidy {routes}")))
    assertEquals("The conversation of \"Tidy\" goes to OpenAI with your next message.", sent(whole.copy(any = false, continues = "x", continuesTitle = "Tidy")))
  }

  @Test
  fun `with notes the look-up sentence names them`() {
    assertTrue(asked(seen(whole.copy(notes = true))).sent.endsWith("Codex can also look up this thread's notes, older messages, command results and changes."))
  }

  @Test
  fun `Stops names the reply, the subagents and the command, and a command that j3 cannot stop stands apart`() {
    val dev = SwitchCommand("npm run dev", true)
    val lost = SwitchCommand("npm run watch", false)
    val q = asked(seen(reply = 3, subagents = 2, commands = listOf(dev, lost)))
    assertEquals(SwitchStops(true, 2, listOf("npm run dev"), null), q.stops)
    assertEquals("The reply, 2 subagents and 1 background command", q.stops!!.sentence)
    assertEquals("1 background command: npm run watch. j3 cannot stop it.", q.keeps)
    assertEquals("2 background commands. j3 cannot stop them.", asked(seen(commands = listOf(lost, lost))).keeps)
    // With only such a command nothing stops.
    assertNull(asked(seen(commands = listOf(lost))).stops)
    assertEquals("1 subagent and 2 background commands", asked(seen(subagents = 1, commands = listOf(dev, dev))).stops!!.sentence)
    assertEquals("The reply", asked(seen(reply = 1)).stops!!.sentence)
  }

  @Test
  fun `when all ended the row stays and says so, and with nothing that ran there is none`() {
    assertEquals("Nothing. The reply has ended.", asked(seen(), ran = SwitchRan.REPLY).stops!!.sentence)
    assertEquals("Nothing. The work has ended.", asked(seen(), ran = SwitchRan.WORK).stops!!.sentence)
    assertNull(asked(seen()).stops)
    assertEquals(SwitchRan.NOTHING, ranBy(seen(commands = listOf(SwitchCommand("x", false))), SwitchRan.NOTHING))
    assertEquals(SwitchRan.REPLY, ranBy(seen(), ranBy(seen(reply = 1), SwitchRan.NOTHING)))
  }

  @Test
  fun `the Mode row stands only when the mode changes, also beside the rest`() {
    val note = "Auto becomes Supervised. OpenCode has no Auto."
    val q = asked(seen(whole.copy(omitted = true, first = true), reply = 1, note = note))
    assertEquals(note, q.mode)
    assertTrue(q.stops != null && q.sent.startsWith("Your first request"))
  }

  @Test
  fun `a long command is cut and stands in one line`() {
    assertEquals("npm run dev -- --port 3000", shortCommand("npm run dev --\n  --port 3000"))
    assertEquals("a".repeat(80) + "…", shortCommand("a".repeat(500)))
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents, val asking: SwitchAsking) {
    val q get() = asking.question.value!!
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. The question: ${asking.question.value}", e) }
    }
  }

  /** A thread with one turn of Claude Code, and the open question about Codex. With [running] a second reply runs. */
  private suspend fun open(scope: CoroutineScope, running: Boolean = false, find: (SwitchAgents) -> AgentDefinition? = { it.codex }): Fixture {
    val store = ThreadStore()
    val agents = SwitchAgents()
    val id = store.create("/tmp", agents.claude.id, null, "Totals").id
    val session = ThreadSession(id, store, agents.claude, scope, currentAgent = { if (it == agents.codex.id) find(agents) else agents.byId(it) }, keepsNotes = true, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
    session.send("first")
    if (running) reply(session, agents)
    val asking = SwitchAsking(session, { find(agents) }, "Codex", scope).also { it.followMs = 20 }
    asking.look()
    return Fixture(store, id, session, agents, asking)
  }

  private suspend fun reply(session: ThreadSession, agents: SwitchAgents) {
    agents.next.holds = { true }
    agents.next.answer = { listOf(AgentEvent.MessageChunk("so")) }
    val plan = agents.made.last().plan
    plan.holds = { true }
    plan.answer = { listOf(AgentEvent.MessageChunk("so")) }
    session.submit("more")
    withTimeout(10_000) { while (!agents.made.last().holding.isCompleted) delay(5) }
  }

  @Test
  fun `the open question follows the reply, the notes and the mode`() = withTempHome {
    agentTest { scope ->
      val f = open(scope)
      val follows = scope.launch { f.asking.follow() }
      assertNull(f.q.stops)
      reply(f.session, f.agents)
      f.await("the reply is named") { f.q.stops?.reply == true }
      f.agents.made.last().finish()
      f.await("it says that the reply ended") { f.q.stops?.sentence == "Nothing. The reply has ended." }
      assertFalse("notes" in f.q.sent)
      val notes = f.store.notesFile(f.id)
      Files.createDirectories(notes.parent)
      Files.writeString(notes, j3.threads.notesTemplate())
      delay(100)
      assertFalse("notes" in f.q.sent)
      Files.writeString(notes, "## Decisions\n\nRound the totals.\n")
      f.await("the notes are named") { "this thread's notes" in f.q.sent }
      follows.cancelAndJoin()
    }
  }

  @Test
  fun `nothing stops or changes before the press, and a cancel leaves all as it was`() = withTempHome {
    agentTest { scope ->
      val f = open(scope, running = true)
      f.asking.cancel()
      assertNull(f.asking.result.await())
      assertTrue(f.session.busy)
      f.asking.press(f.q)
      delay(50)
      assertEquals("claude-test", f.store.get(f.id)!!.agentId)
      f.agents.made.last().finish()
    }
  }

  @Test
  fun `Switch does what the question said, once`() = withTempHome {
    agentTest { scope ->
      val f = open(scope, running = true)
      f.asking.press(f.q)
      f.asking.press(f.q)
      f.asking.cancel()
      assertEquals(SwitchResult.Done, f.asking.result.await())
      assertEquals("codex-test" to 1, f.store.get(f.id)!!.let { it.agentId to it.segment })
    }
  }

  @Test
  fun `work that started after what the user saw is asked about, and is not stopped`() = withTempHome {
    agentTest { scope ->
      val f = open(scope)
      val old = f.q
      reply(f.session, f.agents)
      f.asking.press(old)
      f.await("the question is back") { !f.asking.pressed.value }
      assertFalse(f.asking.over.isCompleted)
      assertTrue(f.q.stops!!.reply && f.session.busy)
      assertEquals("claude-test", f.store.get(f.id)!!.agentId)
      f.asking.press(f.q)
      assertEquals(SwitchResult.Done, f.asking.result.await())
    }
  }

  @Test
  fun `a conversation that became long meanwhile, and a command changed in Settings, are asked about again`() = withTempHome {
    agentTest { scope ->
      var command = "/opt/one"
      val f = open(scope, find = { agents -> AgentDefinition("codex-test", "Codex", modeIds = agents.codex.modeIds, custom = CustomAgent("codex-test", "Codex", listOf(command)), connect = agents.codex.connect) })
      val old = f.q
      f.session.send("x".repeat(30_000))
      f.asking.press(old)
      f.await("it is asked again") { !f.asking.pressed.value && f.q.sent.startsWith("Your first request") }
      val before = f.q
      command = "/opt/two"
      f.asking.look()
      assertTrue(before.seen.to != f.q.seen.to)
      f.asking.press(before)
      f.await("it is asked again") { !f.asking.pressed.value }
      assertEquals("claude-test", f.store.get(f.id)!!.agentId)
    }
  }

  @Test
  fun `a change of the mode row alone is asked about again`() = withTempHome {
    agentTest { scope ->
      val f = open(scope, find = { AgentDefinition("codex-test", "Codex", modeIds = mapOf(PermissionMode.SUPERVISED to "read-only"), connect = it.codex.connect) })
      val old = f.q
      assertNull(old.mode)
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.AUTO) }
      f.asking.press(old)
      f.await("it is asked again") { !f.asking.pressed.value && f.q.mode != null }
      assertEquals("claude-test", f.store.get(f.id)!!.agentId)
    }
  }

  @Test
  fun `the other thread's notes are named, and a thread that is gone is not promised`() = withTempHome {
    agentTest { scope ->
      val f = open(scope)
      val other = f.store.create("/tmp", f.agents.claude.id, null, "Tidy routes").id
      f.store.append(other, j3.threads.TranscriptItem.UserMessage("t1-u", "what the other said"))
      f.store.update(f.id) { it.copy(continues = other, continuesTitle = "Tidy routes") }
      f.asking.look()
      assertTrue("The conversation of \"Tidy routes\" goes too." in f.q.sent && "notes" !in f.q.sent, f.q.sent)
      val notes = f.store.notesFile(other)
      Files.createDirectories(notes.parent)
      Files.writeString(notes, "## Decisions\n\nRound the totals.\n")
      f.asking.look()
      assertTrue("this thread's notes" in f.q.sent, f.q.sent)
      f.store.delete(other)
      f.asking.look()
      assertTrue("Tidy routes" !in f.q.sent && "notes" !in f.q.sent, f.q.sent)
    }
  }

  @Test
  fun `the platform closing the window after the press does not hide what came of it, and a scope that ends closes the question`() = withTempHome {
    agentTest { scope ->
      val f = open(scope, running = true)
      f.asking.press(f.q)
      f.asking.gone()
      assertEquals(SwitchResult.Done, f.asking.result.await())
      val own = CoroutineScope(kotlinx.coroutines.Job() + kotlinx.coroutines.Dispatchers.Default)
      val g = open(scope)
      val asking = SwitchAsking(g.session, { g.agents.codex }, "Codex", own)
      asking.look()
      own.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin()
      asking.press(asking.question.value!!)
      assertNull(withTimeout(5_000) { asking.result.await() })
      assertTrue(asking.over.isCompleted)
    }
  }

  @Test
  fun `a window that closes while a press looks again leaves an answer, and a scope that is cancelled closes the question at once`() = withTempHome {
    agentTest { scope ->
      val f = open(scope)
      val old = f.q
      f.session.send("second")
      f.store.update(f.id) { it.copy(continues = "x") }
      f.session.rewind("t2-u", restoreFiles = false)
      f.asking.press(old)
      f.asking.gone()
      assertEquals(SwitchResult.LookAgain, withTimeout(5_000) { f.asking.result.await() })
      val own = CoroutineScope(kotlinx.coroutines.Job() + kotlinx.coroutines.Dispatchers.Default)
      val g = open(scope)
      val asking = SwitchAsking(g.session, { g.agents.codex }, "Codex", own)
      asking.look()
      // As the window does: a child of the scope that ends only with the question.
      val window = java.util.concurrent.CountDownLatch(1)
      own.launch { window.await() }
      asking.over.invokeOnCompletion { window.countDown() }
      own.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
      withTimeout(5_000) { asking.over.await() }
    }
  }

  @Test
  fun `a thread that is deleted closes the question, one that was settled says why, and so does an agent that is gone`() = withTempHome {
    agentTest { scope ->
      val f = open(scope)
      f.store.delete(f.id)
      f.asking.look()
      assertNull(f.asking.result.await())
      val g = open(scope)
      g.store.update(g.id) { it.copy(state = ThreadState.SETTLED) }
      g.asking.look()
      assertEquals(SwitchResult.Refused("This thread is settled. Open it again to change its agent."), g.asking.result.await())
      var there = true
      val h = open(scope, find = { agents -> agents.codex.takeIf { there } })
      there = false
      h.asking.look()
      assertEquals(SwitchResult.Refused("Codex is not set up as it was."), h.asking.result.await())
    }
  }

  @Test
  fun `the question says how much of the terminal goes`() {
    fun sent(terminal: Boolean) = switchQuestion(codex, seen(whole.copy(terminal = terminal)), SwitchRan.NOTHING).sent
    assertTrue(" What was said in the terminal goes as far as j3 could read it. " in sent(true), sent(true))
    assertTrue("terminal" !in sent(false))
  }
}
