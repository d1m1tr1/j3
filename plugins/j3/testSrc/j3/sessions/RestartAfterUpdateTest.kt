package j3.sessions

import j3.agents.AGENT_GATE
import j3.agents.AgentEnd
import j3.agents.AgentEvent
import j3.agents.AgentProgramFinder
import j3.agents.AgentPrograms
import j3.agents.GateHeld
import j3.agents.InstalledProgram
import j3.agents.Message
import j3.agents.agentTest
import j3.agents.fakeCli
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** A restart for a new version (#90, Task 9): it ends no work, and it is decided in one step. */
class RestartAfterUpdateTest {
  /** The installed program: a file in the home of the test, and the version that it says. */
  private class Program(private val dir: Path) {
    @Volatile var version: String? = "2.1.352"
    val reads = AtomicInteger()
    @Volatile var now = 1_000L
    val finder = AgentProgramFinder({ mapOf("PATH" to "$dir") }, read = { _: InstalledProgram, _ -> reads.incrementAndGet(); version }, now = { now })
    init { put(version) }
    /** Another file, as an update in another terminal leaves it. */
    fun put(version: String?) {
      this.version = version
      fakeCli(dir, "claude", version ?: "none", exit = reads.get() % 100)
      Files.setLastModifiedTime(dir.resolve("claude"), java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000 + 1_000L * puts.incrementAndGet()))
    }
    private companion object { val puts = AtomicInteger() }
    fun remove() { Files.delete(dir.resolve("claude")) }
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents, val program: Program) {
    val thread get() = store.get(id)!!
    val made get() = agents.made.toList()
    val back = CopyOnWriteArrayList<String>()
    fun items() = store.transcript(id)
    fun notices() = items().filterIsInstance<TranscriptItem.Notice>().map { it.text }
    fun answers() = items().filterIsInstance<TranscriptItem.AgentMessage>().map { it.text }
    fun live() = session.liveWork.value.live
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. ${made.map { it.prompts }}, notices ${notices()}, live ${live()}, queue ${session.queued.value.map { it.text }}", e) }
    }
    suspend fun idle() = await("idle") { !session.busy }
    fun submit(text: String) { session.submit(Message(text), onNotStarted = { back += text }) }
    suspend fun says(text: String) { submit(text); idle() }
    /** What the connections that are made from now on are started with. */
    fun next(change: (SwitchAgents.Plan) -> Unit = {}) { agents.next = SwitchAgents.Plan().also { it.version = program.version; change(it) } }
  }

  private val ended = AgentEvent.TurnEnded("end_turn")

  /** An idle thread after one reply; [first] is what the agent does for it. */
  private suspend fun thread(scope: CoroutineScope, home: Path, first: List<AgentEvent> = emptyList(), plan: (SwitchAgents.Plan) -> Unit = {}): Fixture {
    val program = Program(home.resolve("bin"))
    AgentPrograms.forTest = program.finder
    val agents = SwitchAgents("claude")
    val store = ThreadStore()
    val id = store.create("/tmp", "claude", null, "New thread").id
    val session = ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") })
    session.agentsDoneWaitMs = 20
    val f = Fixture(store, id, session, agents, program)
    f.next {
      it.answer = { text -> (if (text == "first") first else emptyList()) + AgentEvent.MessageChunk("to $text") + ended }
      plan(it)
    }
    f.says("first")
    return f
  }

  private fun restartTest(body: suspend CoroutineScope.(scope: CoroutineScope, home: Path) -> Unit) = withTempHome { home ->
    try { agentTest { scope -> body(scope, home) } } finally { AgentPrograms.forTest = null }
  }

  private suspend fun Fixture.updated(to: String = "2.1.357") {
    val hold = closeGate("claude")
    hold.read {
      // The file of a script stays as it is.
      program.version = to
      program.finder.versions.forget("claude")
      program.finder.installed("claude")
    }
    hold.end()
    next()
  }

  private fun Fixture.stays(vararg texts: String) {
    assertEquals(1, made.size, "the agent stays: ${made.map { it.prompts }}")
    assertFalse(made.single().closed)
    assertEquals(listOf("first") + texts, made.single().prompts.toList())
    assertEquals(GateHeld(), AGENT_GATE.held("claude"))
  }

  private fun Fixture.restarted(vararg texts: String) {
    assertEquals(2, made.size, "a new agent: ${made.map { it.prompts }}")
    assertTrue(made.first().closed)
    assertEquals(made.first().session, made.last().askedToResume)
    assertEquals(texts.toList(), made.last().prompts.toList())
    assertFalse(made.last().closed)
  }

  @Test
  fun `after an update the next message starts the new version and takes the session up`() = restartTest { scope, home ->
    val f = thread(scope, home)
    f.updated()
    f.says("second")
    f.restarted("second")
    assertEquals(emptyList<String>(), f.notices(), "the chat says nothing of it")
    // Once: the version of the new agent is the installed one.
    f.says("third")
    f.restarted("second", "third")
  }

  @Test
  fun `an update in another terminal does the same, and one that failed restarts nothing`() = restartTest { scope, home ->
    val f = thread(scope, home)
    f.updated("2.1.352")
    f.says("second")
    f.stays("second")
    f.program.put("2.1.357")
    f.next()
    f.says("third")
    f.restarted("third")
  }

  @Test
  fun `with a running command the agent stays and takes the message, and the first one after its end restarts`() = restartTest { scope, home ->
    val f = thread(scope, home, trialEvents())
    f.await("the command runs") { f.live().size == 1 }
    f.updated()
    f.says("second")
    f.stays("second")
    assertEquals(1, f.live().size, "the command lives")
    f.session.backgroundEnded(f.live().single().taskId, j3.threads.BackgroundState.FINISHED, 0, System.currentTimeMillis(), from = f.made.single())
    f.await("the command has ended") { f.live().isEmpty() }
    f.says("third")
    f.restarted("third")
  }

  @Test
  fun `the same with a subagent, and with work that is being stopped`() = restartTest { scope, home ->
    val f = thread(scope, home, subagentEvents())
    f.await("the subagent runs") { f.live().singleOrNull()?.kind == LiveKind.SUBAGENT }
    f.updated()
    f.says("second")
    f.stays("second")
    // Its Stop asks the agent, which does not answer: it is on its way out, and still there.
    f.session.liveStop.termMs = 60_000
    assertTrue(f.session.stopLive(listOf(f.live().single().key)))
    f.await("it is being stopped") { f.live().singleOrNull()?.state == LiveState.STOPPING }
    f.idle()
    val before = f.made.single().prompts.size
    f.says("third")
    assertEquals(1, f.made.size)
    assertEquals(before + 1, f.made.single().prompts.size)
    f.made.single().step(AgentEvent.BackgroundReported(j3.threads.TRIAL_AGENT))
    f.await("the subagent has ended") { f.live().isEmpty() }
    f.says("fourth")
    assertEquals(2, f.made.size)
    assertEquals(listOf("fourth"), f.made.last().prompts.toList())
  }

  @Test
  fun `an agent that cannot take up a session stays, and so does one whose version was not read`() = restartTest { scope, home ->
    for (plan in listOf<(SwitchAgents.Plan) -> Unit>({ it.canResume = false }, { it.version = null })) {
      val f = thread(scope, home, plan = plan)
      f.updated()
      f.says("second")
      f.stays("second")
      f.session.close()
    }
  }

  @Test
  fun `a message of another thread, a note, an automatic one and a command of the agent restart nothing`() = restartTest { scope, home ->
    val f = thread(scope, home)
    f.updated()
    f.says("/usage")
    val other = j3.talk.ThreadFacts("other", "Other", "Codex", "/tmp", ThreadState.IDLE, null, false)
    f.session.deliverFromThread(other, "from a thread", {})
    f.idle()
    f.session.deliverFromThread(other, "a note", {}, note = true)
    f.idle()
    assertTrue(f.session.submitIfIdle("continue", { true }))
    f.idle()
    assertEquals(1, f.made.size)
    assertEquals(5, f.made.single().prompts.size)
    f.says("mine")
    assertEquals(2, f.made.size)
  }

  @Test
  fun `work that starts between the mark and the last step keeps the agent, and is in the chat once`() = restartTest { scope, home ->
    val starts = mapOf<String, suspend (Fixture) -> Unit>(
      // A command that a subagent's step, or a turn of its own, started: the session reads it in that moment.
      "an own turn that waits" to { f -> f.made.single().wakes(told(AgentEvent.MessageChunk("by itself"), ended), signals = false) },
      "an own turn that is due" to { f -> f.made.single().wakes(told(AgentEvent.MessageChunk("by itself"), ended)); delay(50) },
      "a late report" to { f -> f.made.single().step(AgentEvent.BackgroundReported("unknown-task")); delay(50) },
      "something it wrote" to { f -> f.made.single().plan.quiet = { false } },
    )
    for ((what, start) in starts) {
      val f = thread(scope, home)
      f.updated()
      f.session.restartStep = { if (it == RestartStep.MARKED) start(f) }
      f.says("second")
      f.session.restartStep = null
      assertEquals(1, f.made.size, what)
      assertEquals(listOf("first", "second"), f.made.single().prompts.toList(), what)
      f.await("$what is read") { !f.session.busy }
      if ("own" in what) assertEquals(1, f.answers().count { it == "by itself" }, what)
      assertEquals(ThreadState.IDLE, f.thread.state)
      f.session.close()
    }
  }

  @Test
  fun `a message that is steered in that moment waits in the queue`() = restartTest { scope, home ->
    val f = thread(scope, home)
    f.updated()
    f.next { it.holds = { text -> text == "second" } }
    val marked = CompletableDeferred<Unit>()
    val go = CompletableDeferred<Unit>()
    f.session.restartStep = { if (it == RestartStep.MARKED) { marked.complete(Unit); go.await() } }
    f.submit("second")
    marked.await()
    f.session.steer(Message("steered")).join()
    assertEquals(listOf("steered"), f.session.queued.value.map { it.text })
    assertEquals(emptyList<String>(), f.made.single().steered.toList())
    go.complete(Unit)
    f.await("the new agent has the message") { f.made.size == 2 && f.made.last().holding.isCompleted }
    f.made.last().finish()
    f.idle()
    f.restarted("second", "steered")
  }

  @Test
  fun `a Stop, a close and a deletion in that moment send nothing and leave one agent or none`() = restartTest { scope, home ->
    val acts = mapOf<String, suspend (Fixture) -> Unit>("stop" to { it.session.stop() }, "close" to { it.session.close() }, "delete" to { f -> scope.async { f.session.retire() }; f.await("the Stop") { f.session.stopIsRequested } })
    for ((what, act) in acts) {
      val f = thread(scope, home)
      f.updated()
      f.session.restartStep = { if (it == RestartStep.MARKED) act(f) }
      f.says("second")
      assertEquals(1, f.made.size, what)
      assertEquals(listOf("first"), f.made.single().prompts.toList(), what)
      assertEquals(what == "close", f.made.single().closed, what)
      assertEquals(0, f.made.single().cancels.get(), what)
      assertEquals(GateHeld(), AGENT_GATE.held("claude"), what)
      f.session.close()
    }
  }

  @Test
  fun `the new agent starts after the old process has ended, and a message comes back when it does not end in time`() = restartTest { scope, home ->
    val f = thread(scope, home) { it.endsAtClose = false }
    f.updated()
    f.session.closingWaitMs = 200
    f.says("second")
    assertEquals(listOf("second"), f.back.toList())
    assertEquals(1, f.made.size, "never beside the old one")
    assertEquals(SwitchProblem.Kind.OLD_AGENT, f.session.switchProblem.value?.kind)
    assertEquals(listOf("first"), f.items().filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
    f.session.closingWaitMs = 10_000
    f.submit("third")
    f.await("it waits for the old one") { f.session.busy }
    delay(100)
    assertEquals(1, f.made.size)
    f.made.single().ended.complete(AgentEnd())
    f.idle()
    f.restarted("third")
  }

  @Test
  fun `an agent that runs takes a message when its program is gone or too old by now`() = restartTest { scope, home ->
    val f = thread(scope, home)
    f.program.remove()
    f.says("second")
    f.stays("second")
    assertNull(f.session.switchProblem.value)
    // It could not be started again: the message would come back.
    f.session.close()
    val g = thread(scope, home)
    g.program.put("2.1.290")
    g.says("second")
    g.stays("second")
  }

  @Test
  fun `a launcher whose program behind it changed is found a day later, for the message after`() = restartTest { scope, home ->
    val f = thread(scope, home)
    // As the start read it. The file of the launcher stays as it was.
    f.program.finder.installed("claude")
    f.program.version = "2.1.357"
    f.next()
    f.says("second")
    f.stays("second")
    val reads = f.program.reads.get()
    f.program.now += 24 * 3_600_000L
    f.says("third")
    f.await("it is read beside the message") { f.program.reads.get() == reads + 1 }
    f.stays("second", "third")
    f.await("the answer is kept") { kotlinx.coroutines.runBlocking { f.program.finder.installed("claude").second } == "2.1.357" }
    f.says("fourth")
    f.restarted("fourth")
  }

  @Test
  fun `another folder and an ended process are handled as before, whatever runs`() = restartTest { scope, home ->
    val f = thread(scope, home, trialEvents())
    val folder = Files.createDirectories(home.resolve("elsewhere"))
    f.next()
    f.store.update(f.id) { it.copy(worktreePath = folder.toString()) }
    f.says("second")
    f.restarted("second")
    f.made.last().exited.complete(1)
    f.next()
    f.says("third")
    assertEquals(3, f.made.size)
    assertEquals(emptyList<Boolean>(), f.made.flatMap { it.asksToClose })
  }

  /** An own turn that has its end. */
  private fun told(vararg events: AgentEvent): j3.agents.OwnTurn = object : j3.agents.OwnTurn {
    override val startedAt = System.currentTimeMillis()
    override val events = kotlinx.coroutines.flow.flowOf(*events)
    override val endedBy = "mark"
    override fun end(reason: String) {}
  }
}
