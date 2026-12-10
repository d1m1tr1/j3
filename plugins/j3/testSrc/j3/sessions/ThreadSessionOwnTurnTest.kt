package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.OwnTurn
import j3.agents.PermissionChoice
import j3.agents.QuestionField
import j3.agents.QuestionOption
import j3.agents.SessionInfo
import j3.agents.SteerOutcome
import j3.agents.ToolStatus
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.ui.chat.turnOf
import j3.usage.ThreadUsage
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

internal const val WAKE_COMMAND = "echo woke > woke.txt"

/** The work of an own turn in the trial of 2026-12-10 (`wake-auto.jsonl`, lines 30 to 37). The events are as the connection gives them. */
internal fun wakeEvents(id: String = "wake-1"): List<AgentEvent> = listOf(
  AgentEvent.ToolCallStarted(id, "Terminal", "execute", toolName = "Bash"),
  AgentEvent.ToolCallUpdated(id, null, WAKE_COMMAND, null, null, command = WAKE_COMMAND),
  AgentEvent.ToolCallUpdated(id, ToolStatus.DONE, null, null, null),
  AgentEvent.MessageChunk("ended"),
)

/**
 * An agent that answers each message with the events that [turn] gives for it, and that can start a turn by itself
 * ([wake]). Its session is `s-1`. It keeps the rules of the real connection: a prompt ends each own turn that is
 * open, and an own turn that opens while a prompt is read is given after that prompt.
 */
internal class WakingAgent(
  private val steers: Boolean = false,
  private val turn: (String) -> List<AgentEvent> = { listOf(AgentEvent.MessageChunk("started"), AgentEvent.TurnEnded("end_turn")) },
) : AgentConnection {
  /** One own turn of this agent. A test sends its events and ends it. */
  inner class Woken(override val startedAt: Long) : OwnTurn {
    private val channel = Channel<AgentEvent>(Channel.UNLIMITED)
    @Volatile override var endedBy: String? = null
      private set
    override val events: Flow<AgentEvent> = channel.receiveAsFlow()

    fun send(vararg events: AgentEvent) {
      for (event in events) {
        asks(event, this)
        channel.trySend(event)
      }
    }

    /** Ends the turn as the agent does: [last] is its last event. */
    fun finish(last: AgentEvent = AgentEvent.TurnEnded("end_turn"), by: String = "mark") {
      synchronized(this) {
        if (endedBy != null) return
        endedBy = by
      }
      // The end of an own turn cancels its requests. A prompt that takes the turn over does not.
      if (by != "prompt") cancelRequests(this)
      channel.trySend(last)
      channel.close()
    }

    /** Ends the turn with no end event, as a connection that closed does. */
    fun cut() {
      synchronized(this) {
        if (endedBy != null) return
        endedBy = "closed"
      }
      cancelRequests(this)
      channel.close()
    }

    override fun end(reason: String) = finish(by = reason)
  }

  private val signals = Channel<Unit>(Channel.UNLIMITED)
  private val waiting = ConcurrentLinkedQueue<Woken>()
  private val lock = Any()
  private var prompting = false
  private val late = ArrayList<Woken>()

  /** The requests of the agent that wait for an answer, each with the own turn that asked it. A request of a prompt has no own turn. */
  private val waitingRequests = java.util.concurrent.ConcurrentHashMap<String, Any>()

  /** The requests that the agent cancelled because their turn ended, a Stop came, or the connection closed. */
  val cancelledRequests = CopyOnWriteArrayList<String>()

  private fun asks(event: AgentEvent, owner: Any) {
    if (event is AgentEvent.PermissionAsked) waitingRequests[event.requestId] = owner
    if (event is AgentEvent.QuestionAsked) waitingRequests[event.requestId] = owner
  }

  /** Cancels the requests of [owner] that wait. With no owner, each request that waits. */
  private fun cancelRequests(owner: Any? = null) {
    for ((id, of) in waitingRequests.entries.toList()) {
      if ((owner == null || of === owner) && waitingRequests.remove(id) != null) cancelledRequests += id
    }
  }

  /** Each own turn that this agent opened, in order. */
  val woken = CopyOnWriteArrayList<Woken>()
  val cancels = AtomicInteger()
  val prompts = CopyOnWriteArrayList<String>()
  val permissionAnswers = CopyOnWriteArrayList<Pair<String, String?>>()
  val questionAnswers = CopyOnWriteArrayList<Pair<String, Map<String, List<String>>?>>()
  val steered = CopyOnWriteArrayList<String>()
  @Volatile var closed = false

  /** Runs at each `cancel`. */
  @Volatile var onCancel: () -> Unit = {}

  /** When set, a prompt waits for it before it starts. [promptEntered] completes when the prompt waits. */
  @Volatile var promptGate: CompletableDeferred<Unit>? = null
  @Volatile var promptEntered = CompletableDeferred<Unit>()

  /** What the agent answers to a steered message. */
  @Volatile var steerAnswer = SteerOutcome.INJECTED

  override val ownTurnSignals: Flow<Unit> = signals.receiveAsFlow()
  override fun takeOwnTurn(): OwnTurn? = waiting.poll()

  /** Opens an own turn that starts at [startedAt]. It is given at once, or after the prompt that is read now. */
  fun wake(startedAt: Long = System.currentTimeMillis()): Woken {
    val own = Woken(startedAt)
    woken += own
    // Under the lock: the turns are given in the order in which they opened.
    synchronized(lock) { if (prompting) late += own else give(own) }
    return own
  }

  private fun give(own: Woken) {
    waiting += own
    signals.trySend(Unit)
  }

  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s-1", emptyList(), null, canSteer = steers)

  override fun prompt(text: String): Flow<AgentEvent> = flow {
    promptEntered.complete(Unit)
    promptGate?.await()
    // The prompt starts: each own turn that is open ends, as the connection ends it.
    synchronized(lock) { prompting = true }
    for (own in woken) own.end("prompt")
    prompts += text
    try {
      for (event in turn(text)) {
        asks(event, lock)
        emit(event)
      }
    }
    finally {
      // The end of a prompt cancels its requests, and those of the own turns that it took over.
      cancelRequests()
      synchronized(lock) {
        prompting = false
        for (own in late) give(own)
        late.clear()
      }
    }
  }

  override suspend fun steer(message: Message): SteerOutcome {
    steered += message.text
    return steerAnswer
  }

  override suspend fun answerPermission(requestId: String, choiceId: String?) {
    deliverPermission(requestId, choiceId)
  }

  override suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) {
    deliverQuestion(requestId, answers)
  }

  /** As the real connection: only a request that still waits takes an answer. */
  override suspend fun deliverPermission(requestId: String, choiceId: String?): Boolean {
    if (waitingRequests.remove(requestId) == null) return false
    permissionAnswers += requestId to choiceId
    return true
  }

  override suspend fun deliverQuestion(requestId: String, answers: Map<String, List<String>>?): Boolean {
    if (waitingRequests.remove(requestId) == null) return false
    questionAnswers += requestId to answers
    return true
  }

  override suspend fun selectModel(modelId: String) {}
  override suspend fun selectEffort(effortId: String) {}
  override suspend fun selectMode(modeId: String) = true

  override suspend fun cancel() {
    cancels.incrementAndGet()
    // A Stop cancels the requests of the turns that are open.
    cancelRequests()
    onCancel()
  }

  override fun close() {
    closed = true
    cancelRequests()
    for (own in woken) own.cut()
    signals.close()
  }
}

class ThreadSessionOwnTurnTest {
  internal class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, private val made: List<WakingAgent>) {
    fun agent(): WakingAgent = made.last()
    fun thread() = store.get(id)!!
    fun items() = store.transcript(id)
    fun keys() = items().map { it.key }
    fun notices() = items().filterIsInstance<TranscriptItem.Notice>()
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try {
        while (!condition()) delay(5)
      }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Waited too long for: $what. Items: ${keys()}, state ${store.get(id)?.state}", e)
      }
    }

    /** Waits until the worker of the session is released and the thread says that no turn runs. */
    suspend fun awaitIdle() = await("the session is idle") { !session.busy && thread().state.let { it == ThreadState.IDLE || it == ThreadState.SETTLED } }
  }

  internal companion object {
    fun fixture(scope: CoroutineScope, folder: String = "/tmp", agentId: String = "scripted", steers: Boolean = false, turn: ((String) -> List<AgentEvent>)? = null): Fixture {
      val store = ThreadStore()
      val id = store.create(folder, agentId, null, "New thread").id
      val made = CopyOnWriteArrayList<WakingAgent>()
      val agent = AgentDefinition(agentId, "Scripted") { (if (turn == null) WakingAgent(steers) else WakingAgent(steers, turn)).also { made += it } }
      val session = ThreadSession(id, store, agent, scope, claudeConfig = { Path.of("/nonexistent-j3-test-config") })
      return Fixture(store, id, session, made)
    }
  }

  @Test
  fun `the items of an own turn are kept after the items of the prompt, and the state goes Working and then done`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      assertEquals(listOf("t1-u", "t1-m1"), f.keys())
      val before = f.thread()
      assertEquals(ThreadState.IDLE, before.state)
      f.store.update(f.id) { it.copy(readAt = System.currentTimeMillis()) }
      val read = f.thread().readAt
      delay(5)
      val own = f.agent().wake(startedAt = 1_765_000_000_000)
      own.send(wakeEvents().first())
      f.await("the first row of the own turn") { "t1-o1-tool-wake-1" in f.keys() }
      // The thread says Working at the first event, with the start of the own turn as the start of the turn.
      val working = f.thread()
      assertEquals(ThreadState.WORKING, working.state)
      assertEquals(1_765_000_000_000, working.turnStartedAt)
      assertNull(working.outcome)
      assertTrue(f.session.busy)
      own.send(*wakeEvents().drop(1).toTypedArray())
      own.finish()
      f.awaitIdle()
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-tool-wake-1", "t1-o1-m1"), f.keys())
      val call = f.items()[2] as TranscriptItem.ToolCall
      assertEquals(WAKE_COMMAND, call.command)
      assertEquals(ToolStatus.DONE, call.status)
      assertEquals(TranscriptItem.AgentMessage("t1-o1-m1", "ended"), f.items()[3])
      val done = f.thread()
      assertEquals(ThreadState.IDLE, done.state)
      assertEquals(TurnOutcome.DONE, done.outcome)
      assertNull(done.turnStartedAt)
      assertTrue(done.finishedAt!! > before.finishedAt!!, "finished at ${done.finishedAt}, before ${before.finishedAt}")
      // Unread: the turn finished after the user last read the thread.
      assertTrue(done.finishedAt!! > read)
      assertFalse(f.session.busy)
    }
  }

  @Test
  fun `an own turn writes no message of the user, and is no new turn`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val own = f.agent().wake()
      own.send(*wakeEvents().toTypedArray())
      own.finish()
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(1, f.items().count { it is TranscriptItem.UserMessage })
      assertEquals(1, turnOf(f.items()))
      // Only the prompt went to the agent.
      assertEquals(listOf("go"), f.agent().prompts)
      // The next message of the user is turn 2: a key with a part still counts as a key of turn 1.
      f.session.send("more")
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-tool-wake-1", "t1-o1-m1", "t2-u", "t2-m1"), f.keys())
    }
  }

  @Test
  fun `a second own turn gets the next part, and changes no row of the first`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val first = f.agent().wake()
      first.send(*wakeEvents().toTypedArray())
      first.finish()
      f.await("the answer of the first own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      val rows = f.items().filter { it.key.startsWith("t1-o1-") }
      val second = f.agent().wake()
      // The agent uses the same id again for its call.
      second.send(*wakeEvents().toTypedArray())
      second.finish()
      f.await("the answer of the second own turn") { "t1-o2-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-tool-wake-1", "t1-o1-m1", "t1-o2-tool-wake-1", "t1-o2-m1"), f.keys())
      assertEquals(rows, f.items().filter { it.key.startsWith("t1-o1-") })
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }

  @Test
  fun `a usage event in an own turn is written to the usage of the thread`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      assertNull(f.thread().usage)
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("ended"), AgentEvent.Usage(ThreadUsage(used = 1_200, size = 200_000, cost = 0.25, currency = "USD")))
      own.finish()
      f.await("the usage") { f.thread().usage != null }
      f.awaitIdle()
      assertEquals(ThreadUsage(used = 1_200, size = 200_000, cost = 0.25, currency = "USD"), f.thread().usage)
    }
  }

  @Test
  fun `an own turn in a thread with no message yet is kept as a part of turn 1`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      // The rows of the prompt are gone, as after a rewind to the start. The connection is still there.
      for (key in f.keys()) f.store.remove(f.id, key)
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("ended"))
      own.finish()
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(listOf("t1-o1-m1"), f.keys())
    }
  }

  @Test
  fun `messages that waited before an own turn still wait after it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      // A message that a settled thread did not take waits in the queue. The user must send it.
      f.store.update(f.id) { it.copy(state = ThreadState.SETTLED) }
      f.session.send("held")
      f.store.update(f.id) { it.copy(state = ThreadState.IDLE) }
      assertEquals(listOf("held"), f.session.queued.value.map { it.text })
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("ended"))
      own.finish()
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      delay(100)
      assertEquals(listOf("go"), f.agent().prompts)
      assertEquals(listOf("held"), f.session.queued.value.map { it.text })
      assertFalse(f.session.busy)
    }
  }

  @Test
  fun `Stop cancels an own turn, and the thread says that it was stopped`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val own = f.agent().wake()
      own.send(wakeEvents().first())
      f.await("the call of the own turn") { "t1-o1-tool-wake-1" in f.keys() }
      // The agent ends its turn as cancelled when it is told to stop.
      f.agent().onCancel = { own.finish(AgentEvent.TurnEnded("cancelled"), by = "stop") }
      f.session.stop()
      f.awaitIdle()
      assertEquals(1, f.agent().cancels.get())
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-tool-wake-1", "t1-o1-n1"), f.keys())
      assertEquals(TranscriptItem.Notice("t1-o1-n1", "Stopped.", isError = false), f.items().last())
      // The call that was open is closed as interrupted.
      val call = f.items()[2] as TranscriptItem.ToolCall
      assertEquals(ToolStatus.FAILED, call.status)
      assertTrue(call.interrupted)
      assertEquals(TurnOutcome.STOPPED, f.thread().outcome)
      assertEquals(ThreadState.IDLE, f.thread().state)
      assertTrue(f.session.connected)
      // The agent can start the next turn by itself.
      val next = f.agent().wake()
      next.send(AgentEvent.MessageChunk("ended"))
      next.finish()
      f.await("the answer of the next own turn") { "t1-o2-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }

  @Test
  fun `an agent that does not stop loses its session, and the thread says so`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val agent = f.agent()
      val own = agent.wake()
      own.send(AgentEvent.MessageChunk("still at work"))
      f.await("the words of the own turn") { "t1-o1-m1" in f.keys() }
      agent.onCancel = { own.finish(AgentEvent.Failed(j3.agents.acp.OWN_NOT_STOPPED), by = "stop") }
      f.session.stop()
      f.awaitIdle()
      assertEquals(TranscriptItem.Notice("t1-o1-n1", j3.agents.acp.OWN_NOT_STOPPED, isError = true), f.items().last())
      assertFalse(f.session.connected)
      assertTrue(agent.closed)
      assertEquals(TurnOutcome.STOPPED, f.thread().outcome)
      assertEquals(ThreadState.IDLE, f.thread().state)
    }
  }

  @Test
  fun `a Stop with no turn does nothing, and the next own turn runs`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val before = f.thread()
      f.session.stop()
      assertEquals(0, f.agent().cancels.get())
      assertEquals(before, f.thread())
      assertEquals(listOf("t1-u", "t1-m1"), f.keys())
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("ended"))
      own.finish()
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }

  private val choices = listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))

  /** A project folder under [home], with [rules] as its j3.json when they are given. */
  private fun project(home: Path, rules: String? = null): Path {
    val project = Files.createDirectories(home.toRealPath().resolve("project-${System.nanoTime()}"))
    if (rules != null) Files.writeString(project.resolve("j3.json"), rules)
    return project
  }

  private fun Fixture.permissions() = items().filterIsInstance<TranscriptItem.Permission>()
  private fun Fixture.questions() = items().filterIsInstance<TranscriptItem.Question>()

  /** The call and the request for the command of the trial, as `wake-default.jsonl` has them. */
  private fun commandAsk(id: String = "wake-1", request: String = "r1", command: String = WAKE_COMMAND): List<AgentEvent> = listOf(
    AgentEvent.ToolCallStarted(id, "Terminal", "execute", toolName = "Bash", command = command),
    AgentEvent.PermissionAsked(request, id, command, choices, toolKind = "execute", command = command),
  )

  private fun editAsk(file: String): List<AgentEvent> = listOf(
    AgentEvent.ToolCallStarted("edit-1", "Edit", "edit", paths = listOf(file)),
    AgentEvent.PermissionAsked("r-edit", "edit-1", "Edit a file", choices, toolKind = "edit", paths = listOf(file)),
  )

  @Test
  fun `a request in an own turn of a Supervised thread shows the card, and the answer of the user reaches the agent`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, folder = project(home).toString())
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
      f.session.send("go")
      val own = f.agent().wake()
      own.send(*commandAsk().toTypedArray())
      f.await("the open request") { f.permissions().any { !it.resolved } }
      f.await("the thread waits") { f.thread().state == ThreadState.WAITING }
      val card = f.permissions().single()
      assertEquals("perm-r1", card.key)
      assertEquals("t1-o1-tool-wake-1", card.toolCallKey)
      assertEquals(WAKE_COMMAND, card.command)
      assertFalse(card.automatic)
      assertNull(card.chosenId)
      assertEquals(card.key, f.thread().waitingOn)
      // Nothing was answered for the user.
      assertEquals(emptyList<Pair<String, String?>>(), f.agent().permissionAnswers.toList())
      f.session.answer(card.key, "allow", card.revision)
      assertEquals(listOf("r1" to "allow"), f.agent().permissionAnswers.toList())
      assertEquals(ThreadState.WORKING, f.thread().state)
      assertNull(f.thread().waitingOn)
      val answered = f.permissions().single()
      assertTrue(answered.resolved && !answered.automatic)
      assertEquals("allow", answered.chosenId)
      own.send(AgentEvent.ToolCallUpdated("wake-1", ToolStatus.DONE, null, null, null), AgentEvent.MessageChunk("ended"))
      own.finish()
      f.awaitIdle()
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
      assertEquals(listOf("r1" to "allow"), f.agent().permissionAnswers.toList())
    }
  }

  /** What the session did with each request: the fields of the card, and what the agent was answered. */
  private data class Decided(val cards: List<List<Any?>>, val answers: List<Pair<String, String?>>, val cancelled: List<String>)

  private fun Fixture.decided() = Decided(
    permissions().map { listOf(it.key, it.chosenId, it.resolved, it.automatic, it.mode, it.kind, it.command, it.paths, it.rule?.kind, it.rule?.pattern) },
    agent().permissionAnswers.toList(),
    agent().cancelledRequests.toList(),
  )

  @Test
  fun `in each mode a request in an own turn gets the answer that it gets in a turn of a prompt`() = withTempHome { home ->
    agentTest { background ->
      val rules = """{"never": ["git stash*"]}"""
      val outside = Files.createDirectories(home.toRealPath().resolve("outside")).resolve("b.txt").toString()
      for (mode in PermissionMode.entries) {
        // The same four requests: a command, an edit in the folder, an edit out of the folder, and a command that a
        // rule of the project refuses.
        fun asks(folder: Path) = commandAsk() + editAsk(folder.resolve("a.txt").toString()) +
          listOf(
            AgentEvent.ToolCallStarted("edit-2", "Edit", "edit", paths = listOf(outside)),
            AgentEvent.PermissionAsked("r-out", "edit-2", "Edit a file", choices, toolKind = "edit", paths = listOf(outside)),
          ) + commandAsk("stash-1", "r-stash", "git stash list")
        // In a turn of a prompt. The turn ends with the requests that nobody answered.
        val inPrompt = project(home, rules)
        val p = fixture(background, folder = inPrompt.toString()) { asks(inPrompt) + AgentEvent.TurnEnded("end_turn") }
        p.store.update(p.id) { it.copy(permissionMode = mode) }
        p.session.send("go")
        assertEquals(4, p.permissions().size, "mode $mode: the turn of the prompt took the requests")
        // In an own turn.
        val inOwn = project(home, rules)
        val o = fixture(background, folder = inOwn.toString())
        o.store.update(o.id) { it.copy(permissionMode = mode) }
        o.session.send("go")
        val own = o.agent().wake()
        own.send(*asks(inOwn).toTypedArray())
        // The turn ends after the session took each request, as the turn of the prompt does.
        o.await("the four requests in $mode") { o.permissions().size == 4 }
        own.finish()
        o.awaitIdle()
        // The paths differ by the project folder. The rest is the same.
        fun Decided.plain(folder: Path) = copy(cards = cards.map { card -> card.map { if (it is List<*>) it.map { path -> path.toString().replace(folder.toString(), "<project>") } else it } })
        assertEquals(p.decided().plain(inPrompt), o.decided().plain(inOwn), "mode $mode")
        // And what that is, said in full. j3 gives no approval that the mode does not give.
        val allows = when (mode) {
          PermissionMode.FULL_ACCESS -> listOf("r1", "r-edit", "r-out")
          PermissionMode.AUTO_ACCEPT_EDITS -> listOf("r-edit")
          PermissionMode.PLAN, PermissionMode.SUPERVISED, PermissionMode.AUTO -> emptyList()
        }
        // Per request: the answer on the card, whether j3 gave it, and the mode that gave it.
        val cards = o.permissions().associate { it.key.removePrefix("perm-") to Triple(it.chosenId, it.automatic, it.mode) }
        val expected = listOf("r1", "r-edit", "r-out").associateWith { if (it in allows) Triple("allow", true, mode) else Triple<String?, Boolean, PermissionMode?>(null, false, null) } +
          ("r-stash" to Triple("reject", true, mode))
        assertEquals(expected, cards, "mode $mode")
        assertTrue(o.permissions().all { it.resolved }, "mode $mode")
        // What the agent heard: the approvals of the mode, the refusal of the rule, and nothing else.
        assertEquals((allows.map { it to "allow" } + ("r-stash" to "reject")).toSet(), o.agent().permissionAnswers.toSet(), "mode $mode")
        // The end of the turn cancelled at the agent each request that no mode and no rule answered.
        assertEquals((listOf("r1", "r-edit", "r-out") - allows.toSet()).toSet(), o.agent().cancelledRequests.toSet(), "mode $mode")
      }
    }
  }

  @Test
  fun `a never rule of the project refuses a request in an own turn, with the notice of the rule`() = withTempHome { home ->
    agentTest { background ->
      val project = project(home, """{"never": ["git stash*"]}""")
      val f = fixture(background, folder = project.toString())
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.FULL_ACCESS) }
      f.session.send("go")
      val own = f.agent().wake()
      own.send(*commandAsk("stash-1", "r-stash", "git stash list").toTypedArray())
      f.await("the refusal") { f.permissions().any { it.resolved } }
      own.finish()
      f.awaitIdle()
      val refused = f.permissions().single()
      assertEquals("reject", refused.chosenId)
      assertTrue(refused.resolved && refused.automatic)
      assertEquals(j3.permissions.rules.RuleKind.NEVER, refused.rule?.kind)
      val notice = f.notices().single { it.text.startsWith("Refused") }
      assertEquals("Refused by this project's rule `git stash*` (j3.json). The agent was told no.", notice.text)
      assertTrue(notice.isError)
      assertEquals(listOf("r-stash" to "reject"), f.agent().permissionAnswers.toList())
    }
  }

  @Test
  fun `a question in an own turn is shown, its answer reaches the agent, and a Stop dismisses an open one`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val own = f.agent().wake()
      val field = QuestionField("which", "Which one?", options = listOf(QuestionOption("a", "A"), QuestionOption("b", "B")))
      own.send(AgentEvent.QuestionAsked("q1", null, "Pick one.", listOf(field)))
      f.await("the open question") { f.questions().any { !it.resolved } }
      val first = f.questions().single()
      assertEquals("Pick one.", first.message)
      f.await("the thread waits") { f.thread().state == ThreadState.WAITING }
      assertTrue(f.session.answerQuestion(first.key, mapOf("which" to listOf("b"))))
      assertEquals(listOf<Pair<String, Map<String, List<String>>?>>("q1" to mapOf("which" to listOf("b"))), f.agent().questionAnswers.toList())
      assertEquals(mapOf("which" to listOf("b")), f.questions().single().answers)
      // A second question is open when the user stops the turn.
      own.send(AgentEvent.QuestionAsked("q2", null, "And now?", listOf(field)))
      f.await("the second question") { f.questions().size == 2 && f.questions().any { !it.resolved } }
      f.agent().onCancel = { own.finish(AgentEvent.TurnEnded("cancelled"), by = "stop") }
      f.session.stop()
      f.awaitIdle()
      val second = f.questions().last()
      assertTrue(second.resolved && second.dismissed)
      assertNull(second.answers)
      assertEquals("q2" to null, f.agent().questionAnswers.last())
      assertEquals(TurnOutcome.STOPPED, f.thread().outcome)
    }
  }

  @Test
  fun `a request that is open when the own turn ends is shown as dismissed`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, folder = project(home).toString())
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
      f.session.send("go")
      val own = f.agent().wake()
      own.send(*commandAsk().toTypedArray())
      f.await("the open request") { f.permissions().any { !it.resolved } }
      own.finish()
      f.awaitIdle()
      val card = f.permissions().single()
      assertTrue(card.resolved && !card.automatic)
      assertNull(card.chosenId)
      assertNull(f.thread().waitingOn)
      assertEquals(ThreadState.IDLE, f.thread().state)
      // No answer went to the agent in the name of the user. The end of the turn cancelled the request at the agent.
      assertEquals(emptyList<Pair<String, String?>>(), f.agent().permissionAnswers.toList())
      assertEquals(listOf("r1"), f.agent().cancelledRequests.toList())
      // An answer that comes now is too late: it changes nothing and reaches nobody.
      f.session.answer(card.key, "allow", card.revision)
      assertEquals(emptyList<Pair<String, String?>>(), f.agent().permissionAnswers.toList())
      assertNull(f.permissions().single().chosenId)
    }
  }

  @Test
  fun `Codex on 97a2390549d2 - an own turn that the session cannot read to its end is ended at the connection`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, folder = project(home).toString())
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
      f.session.send("go")
      val own = f.agent().wake()
      own.send(*commandAsk().toTypedArray())
      f.await("the open request") { f.permissions().any { !it.resolved } }
      // The thread is deleted under the turn: the next row cannot be written, and the reader of the turn ends.
      val store = f.store
      val session = f.session
      store.delete(f.id)
      own.send(AgentEvent.MessageChunk("more"))
      withTimeout(10_000) { while (session.busy) delay(5) }
      // The connection is told: the turn has an end, so its request does not wait for ever with no reader.
      withTimeout(10_000) { while (own.endedBy == null) delay(5) }
      assertEquals("reader", own.endedBy)
    }
  }

  @Test
  fun `Codex on 97a2390549d2 - an own turn that opened while its thread was to be deleted runs when the deletion fails`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      f.session.refuseWork()
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("ended"))
      own.finish()
      delay(150)
      assertEquals(listOf("t1-u", "t1-m1"), f.keys())
      assertFalse(f.session.busy)
      // The deletion failed: the thread is in use again, and the turn that waited is run.
      f.session.revive()
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }
}
