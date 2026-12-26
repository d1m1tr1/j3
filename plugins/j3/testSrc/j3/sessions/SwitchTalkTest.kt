package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.talk.Level
import j3.talk.TalkService
import j3.talk.changedAgent
import j3.talk.waitsForWord
import j3.threads.AgentIdentity
import j3.threads.StartedBy
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** What was approved for one agent of a thread is never delivered to another one (ruling 8 of #82). */
@OptIn(ExperimentalPathApi::class)
class SwitchTalkTest {
  // Short, as the sockets of the tools need it.
  private val home: Path = Files.createTempDirectory(Path.of("/tmp"), "j3s")

  @AfterEach
  fun after() {
    home.deleteRecursively()
  }

  private class Fixture(val store: ThreadStore, val talk: TalkService, val agents: SwitchAgents, val sessions: Map<String, ThreadSession>, val a: String, val b: String, val level: AtomicReference<Level>,
                        /** The threads whose tabs were told of a change of agent, each with the segment the thread was in then. */
                        val browser: List<Pair<String, Int>>,
                        /** Runs when the talk service asks for the time: in the decision about a message, under its lock. */
                        val atClock: AtomicReference<() -> Unit>) {
    val sender get() = sessions.getValue(a)
    val receiver get() = sessions.getValue(b)
    fun items(id: String) = store.transcript(id)
    fun notices(id: String) = items(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    fun card() = items(a).filterIsInstance<TranscriptItem.TalkAsk>().last()
    fun heard() = agents.claimed.map { (agent, text) -> agent.removeSuffix("-test") to text }
    fun from() = items(b).filterIsInstance<TranscriptItem.FromThread>().map { it.text }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Heard ${heard()}, waiting ${receiver.queued.value.map { it.text }}", e) }
    }
    suspend fun idle() = await("the receiver is idle") { !receiver.busy }
    suspend fun switch(to: AgentDefinition = agents.codex) = receiver.switchAgent(to, receiver.switchSeen(to)!!)
  }

  private val said = AgentEvent.MessageChunk("done")
  private val ended = AgentEvent.TurnEnded("end_turn")

  private fun run(byId: (SwitchAgents) -> (String) -> AgentDefinition? = { it::byId }, block: suspend CoroutineScope.(Fixture) -> Unit) = withHome(home.toString()) {
    agentTest { scope ->
      val store = ThreadStore()
      val agents = SwitchAgents()
      agents.next.answer = { listOf(said, ended) }
      val find = byId(agents)
      val sessions = HashMap<String, ThreadSession>()
      val level = AtomicReference(Level.ASK)
      val browser = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Int>>()
      val atClock = AtomicReference<() -> Unit> {}
      val talk = TalkService(
        store, home, remind = { false }, agentName = { find(it)?.name ?: it }, agentIdentity = { id -> find(id)?.let(::identityOf)?.copy(id = id) ?: AgentIdentity(id) },
        deliverer = sessionDeliverer { sessions[it] }, levels = { level.get() }, isScratch = { false }, browserTurn = { 1L },
        clock = { atClock.get()(); System.currentTimeMillis() }, browserAgentChanged = { browser += it to store.get(it)!!.segment },
      )
      val (a, b) = listOf("Sender", "Totals").map { title ->
        val id = store.create("/p", agents.claude.id, null, title).id
        store.append(id, TranscriptItem.UserMessage("t1-u", "earlier"))
        id
      }
      for (id in listOf(a, b)) sessions[id] = ThreadSession(id, store, agents.claude, scope, currentAgent = find, talk = talk, claudeConfig = { Path.of("/nonexistent-j3-test-config") })
      try { block(Fixture(store, talk, agents, sessions, a, b, level, browser, atClock)) }
      finally { talk.close() }
    }
  }

  private fun CoroutineScope.sends(f: Fixture, text: String) = async(Dispatchers.IO) { f.talk.send(f.talk.facts(f.a)!!, f.talk.facts(f.b)!!, text) }

  private suspend fun Fixture.asked() = await("the card") { items(a).any { it is TranscriptItem.TalkAsk && it.state == "asked" } }

  @Test
  fun `Send once after the receiver changed its agent delivers nothing, and the sender's agent and its thread are told why`() = run { f ->
    val reply = sends(f, "Which file?")
    f.asked()
    assertEquals(AgentIdentity("claude-test"), f.card().toIdentity)
    f.switch()
    f.talk.answerAsk(f.a, f.card().key, send = true)
    assertEquals(changedAgent("Totals"), reply.await())
    assertEquals("Not delivered: \"Totals\" changed to another agent. Send it again to ask the user anew.", f.notices(f.a).last())
    assertEquals("changed", f.card().state)
    assertEquals(emptyList<String>() to emptyList<String>(), f.receiver.queued.value.map { it.text } to f.from())
    // It is no hop: the next one is asked about, and goes to the agent that the user sees on the card.
    assertTrue(f.talk.hops().none { !it.byUser })
    val again = sends(f, "Which file?")
    f.await("the second card") { f.card().state == "asked" }
    assertEquals("Codex" to AgentIdentity("codex-test"), f.card().toAgent to f.card().toIdentity)
    f.talk.answerAsk(f.a, f.card().key, send = true)
    assertTrue("Totals" in again.await())
    assertEquals("sent", f.card().state)
    assertEquals(listOf("Which file?"), f.receiver.queued.value.map { it.text })
  }

  @Test
  fun `the same agent under another command is another agent for a card`() {
    lateinit var own: AgentDefinition
    fun mine(command: String, agents: SwitchAgents) = AgentDefinition("claude-test", "My agent", learnsModes = true, custom = j3.settings.CustomAgent("claude-test", "My agent", listOf(command)), connect = agents.claude.connect)
    run(byId = { agents -> own = mine("/opt/one", agents); { id -> if (id == "claude-test") own else agents.byId(id) } }) { f ->
      val reply = sends(f, "Which file?")
      f.asked()
      own = mine("/opt/two", f.agents)
      f.talk.answerAsk(f.a, f.card().key, send = true)
      assertEquals(changedAgent("Totals"), reply.await())
      assertEquals(emptyList<Pair<String, String>>(), f.heard())
      // One that waits already is not given to the other program either.
      f.level.set(Level.ALLOWED)
      f.agents.next.canSteer = false
      f.agents.next.holds = { true }
      f.agents.next.answer = { listOf(said) }
      f.receiver.submit("first")
      f.await("the turn runs") { f.agents.made.lastOrNull()?.holding?.isCompleted == true }
      sends(f, "Which test?").await()
      own = mine("/opt/three", f.agents)
      f.agents.made.last().finish()
      f.idle()
      assertEquals(listOf("first"), f.heard().map { it.second })
      assertEquals(listOf("Which test?"), f.receiver.queued.value.map { it.text })
    }
  }

  @Test
  fun `a change between the approval and the saving of a report saves nothing, in the transcript and in the task feed`() = run { f ->
    f.store.update(f.a) { it.copy(startedBy = StartedBy(f.b, "Totals"), state = ThreadState.WORKING, turnStartedAt = 5) }
    f.talk.toolsFor(f.store.get(f.a)!!)
    val payload = kotlinx.serialization.json.buildJsonObject {
      for ((key, value) in listOf("requestId" to "r1", "task" to "Check", "state" to "ready_for_review", "summary" to "Added")) put(key, kotlinx.serialization.json.JsonPrimitive(value))
    }
    fun CoroutineScope.reports() = async(Dispatchers.IO) { f.talk.tasks(f.talk.facts(f.a)!!, j3.talk.TOOL_REPORT, payload, f.talk.generationOf(f.a)!!) }
    val reply = reports()
    f.asked()
    f.switch()
    f.talk.answerAsk(f.a, f.card().key, send = true)
    assertTrue("changed to another agent" in reply.await().toString(), reply.await().toString())
    assertTrue(f.items(f.b).none { it is TranscriptItem.Notice && it.taskReport != null })
    // The same report can be sent again, and is saved for the agent that the card names.
    val again = reports()
    f.await("the second card") { f.card().state == "asked" }
    f.talk.answerAsk(f.a, f.card().key, send = true)
    assertFalse("changed" in again.await().toString())
    assertEquals(1, f.items(f.b).count { it is TranscriptItem.Notice && it.taskReport != null })
  }

  @Test
  fun `a change waits while a message is being saved and delivered, and the message keeps its agent`() = run { f ->
    val (inside, goOn) = CompletableDeferred<Unit>() to java.util.concurrent.CountDownLatch(1)
    val giving = async(Dispatchers.IO) {
      f.receiver.whileAgentIs(AgentIdentity("claude-test")) {
        inside.complete(Unit)
        goOn.await(10, java.util.concurrent.TimeUnit.SECONDS)
        f.receiver.deliverFromThread(f.talk.facts(f.a)!!, "Which file?", onDropped = {})
      }
    }
    inside.await()
    val change = async(Dispatchers.IO) { f.switch() }
    delay(100)
    assertEquals("claude-test", f.store.get(f.b)!!.agentId)
    assertTrue(change.isActive)
    goOn.countDown()
    assertEquals(true, giving.await()?.value)
    assertEquals(SwitchResult.Done, change.await())
    assertEquals(listOf("Which file?"), f.receiver.queued.value.map { it.text })
    assertEquals(emptyList<Pair<String, String>>(), f.heard())
    // While the change runs, and after it, nothing is let in for the agent before.
    assertEquals(null, f.receiver.whileAgentIs(AgentIdentity("claude-test")) { error("let in") })
    // It has an end: a change does not wait for ever.
    val stuck = java.util.concurrent.CountDownLatch(1)
    val held = launch(Dispatchers.IO) { f.receiver.whileAgentIs(AgentIdentity("codex-test")) { stuck.await(10, java.util.concurrent.TimeUnit.SECONDS) } }
    delay(50)
    f.receiver.switchWaitMs = 100
    assertEquals(SwitchResult.NotStopped, f.receiver.switchBack())
    stuck.countDown()
    held.join()
  }

  @Test
  fun `a queued message of another thread is held for its agent, the sender is told, and Send to Codex gives it to Codex without a start`() = run { f ->
    f.level.set(Level.ALLOWED)
    // It takes none into a turn, so the message waits.
    f.agents.next.canSteer = false
    f.agents.next.holds = { it == "first" }
    f.agents.next.answer = { if (it == "first") listOf(said) else listOf(said, ended) }
    f.receiver.submit("first")
    f.await("the turn runs") { f.agents.made.lastOrNull()?.holding?.isCompleted == true }
    sends(f, "Which file?").await()
    sends(f, "Which test?").await()
    f.switch()
    assertEquals(listOf(waitsForWord("Totals")), f.notices(f.a))
    f.receiver.submit("go on")
    f.await("the user's own went") { f.heard().any { it.first == "codex" } }
    f.idle()
    assertEquals(listOf("Which file?", "Which test?"), f.receiver.queued.value.map { it.text })
    assertEquals(0, f.heard().count { "Which" in it.second })
    // Pressed for the agent that the thread has now: that is a new word of the user.
    f.receiver.sendTo(f.receiver.queued.value[1].id)
    f.await("it went") { f.heard().any { it.first == "codex" && "Which test?" in it.second } }
    f.idle()
    assertEquals(listOf("Which file?"), f.receiver.queued.value.map { it.text })
    // Before the first message to a new agent such a press starts nothing.
    f.switch(f.agents.claude)
    f.receiver.sendTo(f.receiver.queued.value.single().id)
    delay(50)
    assertFalse(f.receiver.busy)
    f.receiver.submit("back again")
    f.await("both went") { f.receiver.queued.value.isEmpty() && !f.receiver.busy }
    assertEquals(listOf("claude", "claude"), f.heard().takeLast(2).map { it.first })
  }

  @Test
  fun `Send to counts for the agent that the user saw on the link`() = run { f ->
    f.level.set(Level.ALLOWED)
    // It takes none into a turn, so the message waits.
    f.agents.next.canSteer = false
    f.agents.next.holds = { it == "first" }
    f.agents.next.answer = { if (it == "first") listOf(said) else listOf(said, ended) }
    f.receiver.submit("first")
    f.await("the turn runs") { f.agents.made.lastOrNull()?.holding?.isCompleted == true }
    sends(f, "Which file?").await()
    f.switch()
    val message = f.receiver.queued.value.single()
    f.receiver.sendTo(message.id, AgentIdentity("other-test"))
    assertEquals(AgentIdentity("claude-test"), f.receiver.queued.value.single().approvedFor)
    f.receiver.sendTo(message.id, AgentIdentity("codex-test"))
    assertEquals(AgentIdentity("codex-test"), f.receiver.queued.value.single().approvedFor)
  }

  @Test
  fun `after a return a message goes to the agent it was meant for with no new press`() = run { f ->
    f.level.set(Level.ALLOWED)
    // It takes none into a turn, so the message waits.
    f.agents.next.canSteer = false
    f.agents.next.holds = { it == "first" }
    f.agents.next.answer = { if (it == "first") listOf(said) else listOf(said, ended) }
    f.receiver.submit("first")
    f.await("the turn runs") { f.agents.made.lastOrNull()?.holding?.isCompleted == true }
    sends(f, "Which file?").await()
    f.switch()
    f.receiver.switchBack()
    f.receiver.submit("go on")
    f.await("both went") { f.heard().size == 3 }
    assertTrue(f.heard().all { it.first == "claude" } && "Which file?" in f.heard().last().second)
    // Nothing is said of a return: the message is for the agent the thread has.
    assertEquals(1, f.notices(f.a).count { it == waitsForWord("Totals") })
  }

  @Test
  fun `an open card of the thread that changes its agent is withdrawn`() = run { f ->
    val reply = sends(f, "Which file?")
    f.asked()
    f.sender.switchAgent(f.agents.codex, f.sender.switchSeen(f.agents.codex)!!)
    assertEquals(j3.talk.NOT_ANSWERED, reply.await())
    assertEquals("gone", f.card().state)
    f.talk.answerAsk(f.a, f.card().key, send = true)
    delay(50)
    assertEquals(emptyList<String>(), f.receiver.queued.value.map { it.text })
  }

  @Test
  fun `the browser hears of each change of agent, once, after the thread has the new one`() = run { f ->
    f.switch()
    assertEquals(listOf(f.b to 1), f.browser.toList())
    f.receiver.switchBack()
    assertEquals(listOf(f.b to 1, f.b to 2), f.browser.toList())
  }

  @Test
  fun `the agent of an empty thread stays while a message approved for it is delivered`() = run { f ->
    f.store.remove(f.b, "t1-u")
    f.agents.next.holds = { true }
    f.agents.next.answer = { listOf(said) }
    f.receiver.whileAgentIs(AgentIdentity("claude-test")) {
      assertFalse(f.receiver.useAgent(f.agents.codex))
      f.receiver.deliverFromThread(f.talk.facts(f.a)!!, "Which file?", onDropped = {})
    }
    f.await("it went") { f.heard().isNotEmpty() }
    assertEquals(listOf("claude"), f.heard().map { it.first })
    f.agents.made.last().finish()
  }

  @Test
  fun `a command changed in Settings after the message was let go, up to the start of the agent, holds the message`() {
    lateinit var own: AgentDefinition
    fun mine(command: String, agents: SwitchAgents) = AgentDefinition("claude-test", "My agent", learnsModes = true, custom = j3.settings.CustomAgent("claude-test", "My agent", listOf(command)), connect = agents.claude.connect)
    var working: () -> Boolean = { false }
    run(byId = { agents -> own = mine("/opt/one", agents); { id -> if (id != "claude-test") agents.byId(id) else if (working()) mine("/opt/two", agents) else own } }) { f ->
      f.level.set(Level.ALLOWED)
      // The turn of the message has begun, and the agent is not started yet.
      working = { f.store.get(f.b)?.state == ThreadState.WORKING }
      sends(f, "Which file?").await()
      f.await("it waits") { f.receiver.queued.value.isNotEmpty() && !f.receiver.busy }
      assertEquals(emptyList<Pair<String, String>>(), f.heard())
      assertEquals(emptyList<String>(), f.from())
      assertTrue(f.notices(f.b).last().startsWith("Not sent: My agent was changed in Settings after this message was approved. "), f.notices(f.b).last())
      // Approved for one command, and the settings change while it is delivered: it is still for that one.
      working = { false }
      f.receiver.whileAgentIs(identityOf(own)) {
        own = mine("/opt/three", f.agents)
        f.receiver.deliverFromThread(f.talk.facts(f.a)!!, "Which test?", onDropped = {})
      }
      f.idle()
      assertEquals(emptyList<Pair<String, String>>(), f.heard())
      assertEquals(setOf("Which file?", "Which test?"), f.receiver.queued.value.map { it.text }.toSet())
    }
  }

  @Test
  fun `an added agent that is a catalogue agent by now gets what was approved for it`() =
    // The thread keeps the id it was made with, and the settings lead to another one.
    run(byId = { agents -> { id -> if (id == "claude-test") agents.codex else agents.byId(id) } }) { f ->
      f.level.set(Level.ALLOWED)
      sends(f, "Which file?").await()
      f.await("it went") { f.heard().isNotEmpty() }
      f.idle()
      assertEquals(listOf("codex"), f.heard().map { it.first })
      assertEquals(emptyList<String>(), f.receiver.queued.value.map { it.text })
    }

  @Test
  fun `a Stop of the sender between the decision and the delivery delivers nothing`() = run { f ->
    for (level in listOf(Level.ALLOWED, Level.ASK)) {
      f.level.set(level)
      val stop = java.util.concurrent.atomic.AtomicBoolean(level == Level.ALLOWED)
      // The decision reads the time after it looked at the Stops.
      f.atClock.set { if (Thread.currentThread().stackTrace.any { it.methodName == "decide" } && stop.compareAndSet(true, false)) f.talk.stopped(f.a) }
      val reply = sends(f, "Which file?")
      if (level == Level.ASK) {
        f.asked()
        stop.set(true)
        f.talk.answerAsk(f.a, f.card().key, send = true)
      }
      assertEquals(j3.talk.NOT_ANSWERED, reply.await())
      if (level == Level.ASK) assertEquals("gone", f.card().state)
      delay(50)
      assertEquals(emptyList<String>() to emptyList<String>(), f.receiver.queued.value.map { it.text } to f.from())
    }
  }

  @Test
  fun `another program that is confirmed under the same id gets no browser permission and no tab of the first`() = listOf("/status", "hello").forEach { message ->
    lateinit var own: AgentDefinition
    fun mine(command: String, agents: SwitchAgents) = AgentDefinition("custom:mine", "My agent", modeIds = agents.codex.modeIds, custom = j3.settings.CustomAgent("custom:mine", "My agent", listOf(command)), connect = agents.codex.connect)
    run(byId = { agents -> own = mine("/opt/one", agents); { id -> if (id == "custom:mine") own else agents.byId(id) } }) { f ->
      f.receiver.send("first")
      f.switch(own)
      // Whether the conversation is still to come, after a command of the agent, or went already.
      f.receiver.send(message)
      val segment = f.store.get(f.b)!!.segment
      f.talk.allowBrowserSite(f.b, "http://localhost:3000/")
      assertTrue(f.talk.browserMayLoad(f.b, "http://localhost:3000/", userPreview = false))
      own = mine("/opt/two", f.agents)
      f.switch(own)
      assertFalse(f.talk.browserMayLoad(f.b, "http://localhost:3000/", userPreview = false))
      assertEquals(f.b to segment + 1, f.browser.last())
      f.receiver.submit("go on")
      f.await("it starts") { f.heard().any { HANDOFF_START in it.second && it.second.endsWith("go on") } }
    }
  }

  @Test
  fun `a title with a token in it is not told to another thread as it is`() = run { f ->
    f.store.update(f.b) { it.copy(title = "API_KEY=abc123def456 is wrong") }
    f.level.set(Level.ALLOWED)
    // It takes none into a turn, so the message waits.
    f.agents.next.canSteer = false
    f.agents.next.holds = { it == "first" }
    f.agents.next.answer = { if (it == "first") listOf(said) else listOf(said, ended) }
    f.receiver.submit("first")
    f.await("the turn runs") { f.agents.made.lastOrNull()?.holding?.isCompleted == true }
    sends(f, "Which file?").await()
    f.switch()
    assertTrue(f.notices(f.a).any { "changed to another agent" in it })
    assertTrue(f.notices(f.a).none { "abc123" in it && "changed to another agent" in it }, f.notices(f.a).toString())
  }

  @Test
  fun `the notices about a change show no part of a secret that the title was cut in, of the tools of j3 or in an address`() {
    for (own in listOf(true, false)) for (known in listOf(true, false)) run { f ->
      f.receiver.send("first")
      val secret = f.talk.secretsOf(f.b).first()
      val line = if (own) "The deploy fails with this, look at the value $secret please" else "The deploy fails with https://robot:hunter2hunter2hunter2hunter2@example.com/x"
      f.store.update(f.b) { it.copy(title = line.take(TITLE_LENGTH), firstPrompt = if (known) line else null) }
      // The one that waits is told at the change, and the one that asked at its answer.
      val reply = sends(f, "Which file?")
      f.asked()
      f.switch()
      f.talk.answerAsk(f.a, f.card().key, send = true)
      val said = listOf(reply.await()) + f.notices(f.a)
      assertTrue(said.all { secret.take(4) !in it && "hunter" !in it }, said.toString())
      assertTrue(said.any { "The deploy fails" in it && "changed to another agent" in it }, said.toString())
    }
  }

  @Test
  fun `another program in a thread that never changed its agent loses what the browser allowed the first`() {
    lateinit var own: AgentDefinition
    fun mine(command: String, agents: SwitchAgents) = AgentDefinition("claude-test", "My agent", modeIds = agents.claude.modeIds, custom = j3.settings.CustomAgent("claude-test", "My agent", listOf(command)), connect = agents.claude.connect)
    run(byId = { agents -> own = mine("/opt/one", agents); { id -> if (id == "claude-test") own else agents.byId(id) } }) { f ->
      f.receiver.send("first")
      f.talk.allowBrowserSite(f.b, "http://localhost:3000/")
      f.receiver.send("second")
      assertTrue(f.talk.browserMayLoad(f.b, "http://localhost:3000/", userPreview = false))
      own = mine("/opt/two", f.agents)
      f.receiver.send("third")
      assertFalse(f.talk.browserMayLoad(f.b, "http://localhost:3000/", userPreview = false))
      assertEquals(listOf(f.b to 0), f.browser.takeLast(1))
    }
  }

  @Test
  fun `an old card with no agent on it delivers nothing`() = run { f ->
    f.store.append(f.a, TranscriptItem.TalkAsk("talk-ask-old", f.b, "Totals", "Claude Code", "p", "Which file?", "Claude Code"))
    f.talk.answerAsk(f.a, "talk-ask-old", send = true)
    delay(50)
    assertEquals("gone", f.card().state)
    assertFalse(f.receiver.busy)
    assertEquals(emptyList<String>(), f.from())
  }

  @Test
  fun `a card that is sent and refused does not say sent`() = run { f ->
    val reply = sends(f, "Which file?")
    f.asked()
    f.store.update(f.b) { it.copy(state = ThreadState.SETTLED) }
    f.talk.answerAsk(f.a, f.card().key, send = true)
    assertTrue(reply.await().startsWith("Not delivered") || "settled" in reply.await())
    assertEquals("refused", f.card().state)
  }
}
