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
import kotlinx.coroutines.launch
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

/** The agent's id of the first step of the subagent in the trial of 2026-12-10 (`subagent.jsonl` line 28). */
internal const val STEP_CALL = "toolu_01W2MqkYpUg36zRx53MuCigS"

/** The step of the subagent in that trial, as the connection gives it: `subagent.jsonl` lines 28, 29 and 30. */
internal fun stepEvents(id: String = STEP_CALL, parent: String = AGENT_CALL): List<AgentEvent> = listOf(
  AgentEvent.ToolCallStarted(id, "sleep 12", "execute", toolName = "Bash", parent = parent, command = "sleep 12"),
  AgentEvent.ToolCallUpdated(id, null, null, null, null, toolName = "Bash", parent = parent),
  AgentEvent.ToolCallUpdated(id, ToolStatus.DONE, null, "```console\n(Bash completed with no output)\n```", null, toolName = "Bash", parent = parent),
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

    /** Set when a prompt starts after this turn opened, as the real connection does. */
    @Volatile override var beforePrompt = false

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

  /** What a prompt goes on with after its events, up to the end of its turn: a test sends it. Null ends the prompt with its events. */
  @Volatile var feed: Channel<AgentEvent>? = null

  /** What the agent says to a message with files before it is sent: null takes it. */
  @Volatile var checks: suspend () -> String? = { null }

  override suspend fun check(message: j3.agents.Message): String? = checks()

  private val signals = Channel<Unit>(Channel.UNLIMITED)
  private val waiting = ConcurrentLinkedQueue<Woken>()
  private val lock = Any()
  private var prompting = false
  private val late = ArrayList<Woken>()

  /** The own turns that the prompt that is read now took over. */
  private val adopted = CopyOnWriteArrayList<Woken>()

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

  /** Runs in a prompt before its last event. */
  @Volatile var beforeLast: (suspend () -> Unit)? = null

  /** What the agent answers to a steered message. */
  @Volatile var steerAnswer = SteerOutcome.INJECTED

  /** When set, the answer to a steered message waits for it. */
  @Volatile var steerGate: CompletableDeferred<Unit>? = null

  override val ownTurnSignals: Flow<Unit> = signals.receiveAsFlow()

  /** The steps of background subagents that this agent sends with no prompt open. A test puts them in. */
  val steps = Channel<AgentEvent>(Channel.UNLIMITED)
  override val backgroundSteps: Flow<AgentEvent> = steps.receiveAsFlow()

  /**
   * Puts [events] in [steps] and waits until the session has read them. The words after them are no step: the
   * reader takes one event at a time, so it took the words only after it was done with the last of [events].
   */
  fun stepsRead(vararg events: AgentEvent) {
    for (event in events) steps.trySend(event)
    steps.trySend(AgentEvent.MessageChunk("after the steps"))
    val limit = System.nanoTime() + 10_000_000_000
    while (!steps.isEmpty) {
      check(System.nanoTime() < limit) { "the steps were not read" }
      Thread.sleep(2)
    }
  }

  /** The calls whose background subagent the session told the end of. */
  val agentsEnded = CopyOnWriteArrayList<String>()
  /** The place on the wire that this agent gives for the last event before such an end. */
  @Volatile var lastWire = Long.MAX_VALUE
  override fun backgroundAgentEnded(callId: String, last: (Long) -> Unit) {
    last(lastWire)
    agentsEnded += callId
  }

  /** Changes each own turn as it is taken. A test gives a turn whose events come slowly. */
  @Volatile var taken: (OwnTurn) -> OwnTurn = { it }

  override fun takeOwnTurn(): OwnTurn? = waiting.poll()?.let { taken(it) }

  /** Opens an own turn that starts at [startedAt]. It is given at once, or after the prompt that is read now. */
  fun wake(startedAt: Long = System.currentTimeMillis()): Woken {
    val own = Woken(startedAt)
    woken += own
    // Under the lock: the turns are given in the order in which they opened.
    synchronized(lock) { if (prompting) late += own else give(own) }
    return own
  }

  /**
   * Opens an own turn and gives it at once, also while a prompt is read. The real connection behind its process
   * wrapper does this: the wrapper reads the prompt to its end before the session has read what the wrapper keeps.
   */
  fun wakeNow(): Woken {
    val own = Woken(System.currentTimeMillis())
    woken += own
    synchronized(lock) { give(own) }
    return own
  }

  private fun give(own: Woken) {
    waiting += own
    signals.trySend(Unit)
  }

  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
    greeting()
    asked = wanted()
    return SessionInfo("s-1", emptyList(), null, canSteer = steers)
  }

  /** Whether the session asked for suggestions, and what the agent proposes. */
  @Volatile var asked = false
  val proposals = Channel<j3.agents.Proposal>(Channel.UNLIMITED)
  /** Runs while the agent starts, before its greeting goes. */
  @Volatile var greeting: () -> Unit = {}
  private var wanted: () -> Boolean = { false }
  override fun askForSuggestions(wanted: () -> Boolean) { this.wanted = wanted }
  /** Runs when the session asks whether the greeting went with the question. */
  @Volatile var whenAsked: () -> Unit = {}
  override val asksSuggestions: Boolean get() = asked.also { whenAsked() }
  /** How many read now what the agent says of its mode between turns. */
  val hearing = AtomicInteger()
  override val modeAnnouncements: Flow<AgentEvent.ModeChanged> = flow {
    hearing.incrementAndGet()
    try { kotlinx.coroutines.awaitCancellation() } finally { hearing.decrementAndGet() }
  }
  /** How many read the proposals now. */
  val listening = AtomicInteger()
  override val suggestionUpdates: Flow<j3.agents.Proposal> = flow {
    listening.incrementAndGet()
    try { for (proposal in proposals) emit(proposal) } finally { listening.decrementAndGet() }
  }

  override fun prompt(text: String): Flow<AgentEvent> = flow {
    promptEntered.complete(Unit)
    promptGate?.await()
    // The prompt starts: each own turn that is open ends, as the connection ends it.
    synchronized(lock) {
      prompting = true
      for (own in woken) own.beforePrompt = true
    }
    for (own in woken) if (own.endedBy == null) {
      own.end("prompt")
      adopted += own
    }
    prompts += text
    try {
      val events = turn(text)
      for ((index, event) in events.withIndex()) {
        if (index == events.lastIndex) beforeLast?.invoke()
        asks(event, lock)
        emit(event)
      }
      feed?.let {
        for (event in it) {
          asks(event, lock)
          emit(event)
          if (event is AgentEvent.TurnEnded) break
        }
      }
    }
    finally {
      // The end of a prompt cancels its requests, and those of the own turns that it took over. No other request.
      cancelRequests(lock)
      for (own in adopted) cancelRequests(own)
      adopted.clear()
      synchronized(lock) {
        prompting = false
        for (own in late) give(own)
        late.clear()
      }
    }
  }

  override suspend fun steer(message: Message): SteerOutcome {
    steered += message.text
    steerGate?.await()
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
  /** Whether the agent is in the mode that it was put in; asked with true right before a message goes, after the agent confirmed the mode. */
  @Volatile var reads: (late: Boolean) -> Boolean = { true }
  override suspend fun confirmsMode(modeId: String) = reads(false)
  override fun isInMode(modeId: String) = reads(true)

  override suspend fun cancel() {
    cancels.incrementAndGet()
    feed?.trySend(AgentEvent.TurnEnded("cancelled"))
    // A Stop cancels the requests of the turns that are open.
    cancelRequests()
    onCancel()
  }

  override fun close() {
    closed = true
    cancelRequests()
    for (own in woken) own.cut()
    signals.close()
    steps.close()
  }
}

class ThreadSessionOwnTurnTest {
  internal class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, private val made: List<WakingAgent>) {
    fun agent(): WakingAgent = made.last()
    fun agentOrNull(): WakingAgent? = made.lastOrNull()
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
    fun fixture(
      scope: CoroutineScope, folder: String = "/tmp", agentId: String = "scripted", steers: Boolean = false, config: Path? = null, suggesting: SuggestionHub? = null, starts: (WakingAgent) -> Unit = {},
      turn: ((String) -> List<AgentEvent>)? = null,
    ): Fixture {
      val store = ThreadStore()
      val id = store.create(folder, agentId, null, "New thread").id
      val made = CopyOnWriteArrayList<WakingAgent>()
      val agent = AgentDefinition(agentId, "Scripted", modeIds = mapOf(j3.permissions.PermissionMode.SUPERVISED to "ask")) { (if (turn == null) WakingAgent(steers) else WakingAgent(steers, turn)).also { starts(it); made += it } }
      // Without a config folder of the test, the record is looked for where there is none.
      val session = ThreadSession(id, store, agent, scope, claudeConfig = { config ?: Path.of("/nonexistent-j3-test-config") }, suggesting = suggesting)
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
      val msg1 = f.items()[3] as TranscriptItem.AgentMessage
      assertEquals(TranscriptItem.AgentMessage("t1-o1-m1", "ended"), msg1.copy(startedAt = null))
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
  fun `final review - a Stop between the pick of an own turn and its read stops that turn`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val agent = f.agent()
      // The user presses Stop when the worker picked the own turn and did not start to read it.
      f.session.ownPicked = {
        f.session.ownPicked = null
        f.session.stop()
      }
      val own = agent.wake()
      // The agent ends its turn as cancelled only when it is told to stop.
      agent.onCancel = { own.finish(AgentEvent.TurnEnded("cancelled"), by = "stop") }
      // The turn has an open call and no event that shows new work. Nothing but a Stop ends it.
      own.send(AgentEvent.ToolCallUpdated("wake-1", ToolStatus.RUNNING, null, null, null))
      f.await("the notice of the Stop") { "t1-o1-n1" in f.keys() }
      f.awaitIdle()
      assertEquals("stop", own.endedBy)
      assertEquals(1, agent.cancels.get())
      assertEquals(TurnOutcome.STOPPED, f.thread().outcome)
      assertEquals(ThreadState.IDLE, f.thread().state)
      assertEquals(TranscriptItem.Notice("t1-o1-n1", "Stopped.", isError = false), f.items().last())
    }
  }

  @Test
  fun `Codex on 04d2fc3e3220 - a Stop for an own turn that ended at the agent sends no cancel to the next one`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val agent = f.agent()
      val woke = CompletableDeferred<WakingAgent.Woken>()
      // The turn ends at the agent before the Stop and before the read. A cancel would stop the next turn of the agent.
      f.session.ownPicked = {
        f.session.ownPicked = null
        val own = woke.await()
        own.send(AgentEvent.MessageChunk("ended"))
        own.finish()
        f.session.stop()
      }
      woke.complete(agent.wake())
      f.await("the end of the own turn") { "t1-o1-m1" in f.keys() && f.thread().outcome != null }
      f.awaitIdle()
      delay(100)
      assertEquals(0, agent.cancels.get())
    }
  }

  @Test
  fun `final review - an own turn that opened before its connection is closed for a failure keeps its work`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val agent = f.agent()
      val first = agent.wake()
      first.send(AgentEvent.MessageChunk("still at work"))
      f.await("the words of the first own turn") { "t1-o1-m1" in f.keys() }
      // The first turn fails at the Stop limit. The agent has the next turn open before the session reads the failure.
      agent.onCancel = {
        val second = agent.wake()
        second.send(*wakeEvents("wake-2").toTypedArray())
        first.finish(AgentEvent.Failed(j3.agents.acp.OWN_NOT_STOPPED), by = "stop")
      }
      f.session.stop()
      f.await("the work of the second own turn") { "t1-o2-m1" in f.keys() }
      f.awaitIdle()
      assertTrue(agent.closed)
      assertFalse(f.session.connected)
      // The failure of the first turn, then each row of the second turn.
      val keys = f.keys()
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-m1", "t1-o1-n1", "t1-o2-tool-wake-2", "t1-o2-m1"), keys.take(6), "$keys")
      val msg2 = f.items()[5] as TranscriptItem.AgentMessage
      assertEquals(TranscriptItem.AgentMessage("t1-o2-m1", "ended"), msg2.copy(startedAt = null))
      assertEquals(ToolStatus.DONE, (f.items()[4] as TranscriptItem.ToolCall).status)
      // The second turn has no end: its connection closed.
      assertEquals("closed", agent.woken[1].endedBy)
      assertEquals(ThreadState.IDLE, f.thread().state)
    }
  }

  @Test
  fun `Codex on 51ac818c9432 - a Stop while the session reads an own turn that ended at the agent sends no cancel`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val agent = f.agent()
      // The reader gets the first event and then waits: the turn has its end at the agent, and the session still reads it.
      val goOn = CompletableDeferred<Unit>()
      agent.taken = { turn ->
        object : OwnTurn by turn {
          override val events: Flow<AgentEvent> = flow {
            turn.events.collect {
              emit(it)
              goOn.await()
            }
          }
        }
      }
      val own = agent.wake()
      own.send(AgentEvent.MessageChunk("ended"))
      own.finish()
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      assertTrue(f.session.busy)
      // A cancel would stop the next turn of the agent, which the user did not stop.
      f.session.stop()
      goOn.complete(Unit)
      f.awaitIdle()
      delay(100)
      assertEquals(0, agent.cancels.get())
      assertEquals(TurnOutcome.STOPPED, f.thread().outcome)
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

  @Test
  fun `Codex on dee0b7bd8152 - a message that was on its way during a stop waits also when the deletion fails and an own turn runs`() = withTempHome {
    agentTest { background ->
      for (before in listOf(true, false)) {
        val f = fixture(background, steers = true) { text ->
          if (text == "second") OPEN_SUBAGENT + AgentEvent.MessageChunk("I wait") + AgentEvent.TurnEnded("cancelled")
          else listOf(AgentEvent.MessageChunk("answer"), AgentEvent.TurnEnded("end_turn"))
        }
        f.session.send("first")
        val agent = f.agent()
        val stopped = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        agent.beforeLast = { stopped.await() }
        agent.onCancel = { stopped.complete(Unit) }
        agent.steerGate = answer
        agent.steerAnswer = SteerOutcome.NO_RUNNING_TURN
        f.session.submit("second")
        f.await("the subagent runs") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "I wait" } }
        val sending = f.session.sendNow(f.session.queue("third").id)
        f.await("the agent is asked") { agent.steered.size == 1 }
        assertTrue(f.session.retire(waitMs = 10_000))
        // The session hears of the own turn before the deletion fails, or after it.
        if (!before) f.session.revive()
        val own = agent.wake()
        if (before) delay(100)
        own.send(AgentEvent.MessageChunk("woke"))
        if (before) f.session.revive()
        f.await("the own turn runs") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "woke" } }
        answer.complete(Unit)
        sending.join()
        own.finish()
        f.awaitIdle()
        assertEquals(listOf("third"), f.session.queued.value.map { it.text })
        assertEquals(listOf("first", "second"), agent.prompts.toList())
      }
    }
  }

  private fun Fixture.answers() = items().filterIsInstance<TranscriptItem.AgentMessage>().map { it.text }
  private fun Fixture.users() = items().filterIsInstance<TranscriptItem.UserMessage>()

  @Test
  fun `a message that is sent while an own turn runs waits, and is sent as the next turn after it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("at work"))
      f.await("the words of the own turn") { "t1-o1-m1" in f.keys() }
      val submitted = f.session.submit("next")!!
      assertTrue(submitted.waiting)
      assertEquals(listOf("next"), f.session.queued.value.map { it.text })
      // Nothing went to the agent while its own turn runs.
      delay(100)
      assertEquals(listOf("go"), f.agent().prompts.toList())
      own.send(AgentEvent.MessageChunk(", and done"))
      own.finish()
      f.await("the answer of turn 2") { "t2-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-m1", "t2-u", "t2-m1"), f.keys())
      assertEquals(listOf("go", "next"), f.agent().prompts.toList())
      assertEquals(listOf("go", "next"), f.users().map { it.text })
      assertEquals("at work, and done", (f.items()[2] as TranscriptItem.AgentMessage).text)
      assertTrue(f.session.queued.value.isEmpty())
    }
  }

  @Test
  fun `after a Stop of an own turn a queued message waits, as after any Stop`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("at work"))
      f.await("the words of the own turn") { "t1-o1-m1" in f.keys() }
      f.session.submit("next")
      f.agent().onCancel = { own.finish(AgentEvent.TurnEnded("cancelled"), by = "stop") }
      f.session.stop()
      f.awaitIdle()
      delay(100)
      assertEquals(listOf("go"), f.agent().prompts.toList())
      assertEquals(listOf("next"), f.session.queued.value.map { it.text })
      assertEquals(TurnOutcome.STOPPED, f.thread().outcome)
      // The user sends it: it goes as turn 2.
      f.session.sendNow(f.session.queued.value.single().id).join()
      f.awaitIdle()
      assertEquals(listOf("go", "next"), f.agent().prompts.toList())
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-m1", "t1-o1-n1", "t2-u", "t2-m1"), f.keys())
    }
  }

  @Test
  fun `a message steers an own turn when the agent takes it, and waits when the agent has no turn`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, steers = true)
      f.session.send("go")
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("first words"))
      f.await("the words of the own turn") { "t1-o1-m1" in f.keys() }
      val events = CopyOnWriteArrayList<String>()
      withTimeout(10_000) { f.session.steer(Message("look here"), onAccepted = { events += "accepted" }, onDropped = { events += "dropped" }, onWaiting = { events += "waiting" }).join() }
      assertEquals(listOf("accepted"), events.toList())
      assertEquals(listOf("look here"), f.agent().steered.toList())
      val steered = f.users().last()
      assertTrue(steered.steer)
      assertEquals("look here", steered.text)
      // What the agent says next stands under the steered message, in a new row of the own turn.
      own.send(AgentEvent.MessageChunk("second words"))
      f.await("the next words") { "t1-o1-m2" in f.keys() }
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-m1", steered.key, "t1-o1-m2"), f.keys())
      assertEquals("first words", (f.items()[2] as TranscriptItem.AgentMessage).text)
      // The agent says that it has no turn: the message waits behind the own turn, as a queued message does.
      f.agent().steerAnswer = SteerOutcome.NO_RUNNING_TURN
      withTimeout(10_000) { f.session.steer(Message("and this"), onAccepted = { events += "accepted" }, onDropped = { events += "dropped" }, onWaiting = { events += "waiting" }).join() }
      assertEquals(listOf("and this"), f.session.queued.value.map { it.text })
      assertTrue("waiting" in events)
      assertEquals(1, f.users().count { it.steer })
      own.finish()
      f.await("the answer of turn 2") { "t2-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(listOf("go", "and this"), f.agent().prompts.toList())
      assertEquals(1, turnOf(f.items().filter { it.key.startsWith("t1-") }))
    }
  }

  @Test
  fun `an own turn that opens while the worker ends a turn is run by that worker, before a queued message`() = withTempHome {
    agentTest { background ->
      lateinit var f: Fixture
      // The agent opens its turn while the prompt `go` is read. The connection gives it when that prompt is over.
      f = fixture(background) { text ->
        if (text == "go") f.agent().wake().also { it.send(AgentEvent.MessageChunk("woke")); it.finish() }
        listOf(AgentEvent.MessageChunk("answer to $text"), AgentEvent.TurnEnded("end_turn"))
      }
      f.session.send("first")
      val agent = f.agent()
      val gate = CompletableDeferred<Unit>()
      agent.promptEntered = CompletableDeferred()
      agent.promptGate = gate
      val turn = launch { f.session.send("go") }
      withTimeout(10_000) { agent.promptEntered.await() }
      // The next message is in the queue before the turn of `go` ends.
      assertTrue(f.session.submit("next")!!.waiting)
      agent.promptGate = null
      gate.complete(Unit)
      turn.join()
      f.awaitIdle()
      assertEquals(listOf("t1-u", "t1-m1", "t2-u", "t2-m1", "t2-o1-m1", "t3-u", "t3-m1"), f.keys())
      assertEquals(listOf("answer to first", "answer to go", "woke", "answer to next"), f.answers())
      assertEquals(listOf("first", "go", "next"), agent.prompts.toList())
    }
  }

  @Test
  fun `an own turn that opens after a message was picked is written once, in that turn, before the answer`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val agent = f.agent()
      val gate = CompletableDeferred<Unit>()
      agent.promptEntered = CompletableDeferred()
      agent.promptGate = gate
      val turn = launch { f.session.send("second") }
      // Turn 2 is picked and its prompt has not started. The agent opens a turn by itself now.
      withTimeout(10_000) { agent.promptEntered.await() }
      val own = agent.wake()
      for (n in 0 until 20) own.send(AgentEvent.MessageChunk("$n "))
      own.send(*wakeEvents().toTypedArray())
      delay(50)
      // The session reads one stream at a time: nothing of the own turn is written while turn 2 waits for its prompt.
      assertEquals(listOf("t1-u", "t1-m1", "t2-u"), f.keys())
      agent.promptGate = null
      gate.complete(Unit)
      turn.join()
      f.awaitIdle()
      assertEquals("prompt", own.endedBy)
      // The rows of the own turn have keys of turn 2. They stand before the first event of the prompt, in order, once.
      assertEquals(listOf("t1-u", "t1-m1", "t2-u", "t2-m1", "t2-tool-wake-1", "t2-m2", "t2-m3"), f.keys())
      assertEquals(listOf("started", (0 until 20).joinToString("") { "$it " }, "ended", "started"), f.answers())
      assertEquals(ToolStatus.DONE, (f.items()[4] as TranscriptItem.ToolCall).status)
      assertEquals(listOf("go", "second"), agent.prompts.toList())
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
      assertEquals(2, turnOf(f.items()))
      // No worker runs it a second time.
      delay(100)
      assertEquals(7, f.items().size)
      assertFalse(f.session.busy)
    }
  }

  @Test
  fun `a request of an own turn that a prompt took over is shown and answered in the turn of that prompt`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, folder = project(home).toString())
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
      f.session.send("go")
      val agent = f.agent()
      val gate = CompletableDeferred<Unit>()
      agent.promptEntered = CompletableDeferred()
      agent.promptGate = gate
      // The prompt ends only after the request has its answer.
      agent.beforeLast = { withTimeout(10_000) { while (agent.permissionAnswers.isEmpty()) delay(5) } }
      val turn = launch { f.session.send("second") }
      withTimeout(10_000) { agent.promptEntered.await() }
      val own = agent.wake()
      own.send(*commandAsk().toTypedArray())
      agent.promptGate = null
      gate.complete(Unit)
      f.await("the open request") { f.permissions().any { !it.resolved } }
      f.await("the thread waits") { f.thread().state == ThreadState.WAITING }
      val card = f.permissions().single()
      assertEquals("t2-tool-wake-1", card.toolCallKey)
      // The start of the prompt did not cancel the request, and nothing answered it.
      assertEquals(emptyList<Pair<String, String?>>(), agent.permissionAnswers.toList())
      f.session.answer(card.key, "allow", card.revision)
      turn.join()
      f.awaitIdle()
      assertEquals(listOf("r1" to "allow"), agent.permissionAnswers.toList())
      val answered = f.permissions().single()
      assertTrue(answered.resolved && !answered.automatic)
      assertEquals("allow", answered.chosenId)
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }

  @Test
  fun `a request of an own turn that a prompt took over is shown while the prompt gives no event`() = withTempHome { home ->
    agentTest { background ->
      // The agent holds the prompt `second` behind the request: the only event of that prompt comes after the answer.
      val f = fixture(background, folder = project(home).toString()) { text ->
        if (text == "second") listOf(AgentEvent.TurnEnded("end_turn")) else listOf(AgentEvent.MessageChunk("started"), AgentEvent.TurnEnded("end_turn"))
      }
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
      f.session.ownTakeOverMs = 10
      f.session.send("go")
      val agent = f.agent()
      val gate = CompletableDeferred<Unit>()
      agent.promptEntered = CompletableDeferred()
      agent.promptGate = gate
      agent.beforeLast = { withTimeout(10_000) { while (agent.permissionAnswers.isEmpty()) delay(5) } }
      val turn = launch { f.session.send("second") }
      withTimeout(10_000) { agent.promptEntered.await() }
      val own = agent.wake()
      own.send(AgentEvent.MessageChunk("woke"))
      own.send(*commandAsk().toTypedArray())
      // The session looks for the own turn several times while it is open. Nothing of it is written in that time.
      delay(80)
      assertNull(own.endedBy)
      assertEquals(listOf("t1-u", "t1-m1", "t2-u"), f.keys())
      agent.promptGate = null
      gate.complete(Unit)
      // The prompt started and gives no event. The card shows all the same.
      f.await("the open request") { f.permissions().any { !it.resolved } }
      f.await("the thread waits") { f.thread().state == ThreadState.WAITING }
      assertEquals("prompt", own.endedBy)
      assertEquals(listOf("go", "second"), agent.prompts.toList())
      val card = f.permissions().single()
      assertEquals("t2-tool-wake-1", card.toolCallKey)
      assertEquals(card.key, f.thread().waitingOn)
      assertEquals(emptyList<Pair<String, String?>>(), agent.permissionAnswers.toList())
      assertEquals(emptyList<String>(), agent.cancelledRequests.toList())
      f.session.answer(card.key, "allow", card.revision)
      turn.join()
      f.awaitIdle()
      assertEquals(listOf("r1" to "allow"), agent.permissionAnswers.toList())
      // Each row is there once, with a key of turn 2, in the order of the wire.
      assertEquals(listOf("t1-u", "t1-m1", "t2-u", "t2-m1", "t2-tool-wake-1", "perm-r1"), f.keys())
      assertEquals("woke", (f.items()[3] as TranscriptItem.AgentMessage).text)
      val answered = f.permissions().single()
      assertTrue(answered.resolved && !answered.automatic)
      assertEquals("allow", answered.chosenId)
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
      // No worker runs the own turn a second time.
      delay(100)
      assertEquals(6, f.items().size)
      assertFalse(f.session.busy)
    }
  }

  @Test
  fun `final review - an own turn that opened and ended just before the prompt started is written before the answer`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val agent = f.agent()
      val gate = CompletableDeferred<Unit>()
      agent.promptEntered = CompletableDeferred()
      agent.promptGate = gate
      val turn = launch { f.session.send("second") }
      // The session called the prompt, and the prompt has not started at the agent.
      withTimeout(10_000) { agent.promptEntered.await() }
      // An own turn opens after that call, and ends by itself before the prompt starts. No prompt took it over.
      val own = agent.wake(startedAt = System.currentTimeMillis() + 60_000)
      own.send(*wakeEvents().toTypedArray())
      own.finish()
      // The session looks for own turns while the prompt is quiet. It leaves this one: no prompt started after it.
      delay(300)
      assertEquals(listOf("t1-u", "t1-m1", "t2-u"), f.keys())
      agent.promptGate = null
      gate.complete(Unit)
      turn.join()
      f.awaitIdle()
      assertEquals("mark", own.endedBy)
      // The rows of the own turn are rows of turn 2, before the answer to the message: the order of the wire.
      assertEquals(listOf("t1-u", "t1-m1", "t2-u", "t2-tool-wake-1", "t2-m1", "t2-m2"), f.keys())
      assertEquals(listOf("started", "ended", "started"), f.answers())
      delay(100)
      assertEquals(6, f.items().size)
      assertFalse(f.session.busy)
    }
  }

  @Test
  fun `Codex on 3722759ce5c2 - an own turn that ended before the one that the prompt took over is written before it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.ownTakeOverMs = 200
      f.session.send("go")
      val agent = f.agent()
      val gate = CompletableDeferred<Unit>()
      agent.promptEntered = CompletableDeferred()
      agent.promptGate = gate
      val turn = launch { f.session.send("second") }
      withTimeout(10_000) { agent.promptEntered.await() }
      // The session finds the first own turn while it is open, and puts it aside.
      val first = agent.wake()
      first.send(AgentEvent.MessageChunk("A"))
      delay(300)
      // The first turn ends. A second one opens, and the prompt takes it over before the session looks again.
      first.finish()
      val second = agent.wake()
      second.send(AgentEvent.MessageChunk("B"))
      agent.promptGate = null
      gate.complete(Unit)
      turn.join()
      f.awaitIdle()
      assertEquals("mark", first.endedBy)
      assertEquals("prompt", second.endedBy)
      // Both are rows of turn 2, in the order of the wire, before the answer to the message.
      assertEquals(listOf("started", "AB", "started"), f.answers())
      assertEquals(listOf("t1-u", "t1-m1", "t2-u", "t2-m1", "t2-m2"), f.keys())
    }
  }

  @Test
  fun `Codex on 9eb7799a4bad - an own turn that a prompt took over is read to its end when the turn is cut off`() = withTempHome {
    agentTest { background ->
      // The prompt `second` gives no event.
      val f = fixture(background) { text ->
        if (text == "second") listOf(AgentEvent.TurnEnded("end_turn")) else listOf(AgentEvent.MessageChunk("started"), AgentEvent.TurnEnded("end_turn"))
      }
      f.session.ownTakeOverMs = 10
      f.session.send("go")
      val agent = f.agent()
      val gate = CompletableDeferred<Unit>()
      agent.promptEntered = CompletableDeferred()
      agent.promptGate = gate
      agent.beforeLast = { CompletableDeferred<Unit>().await() }
      // The events of the own turn stop after the first one, until the test lets them go on.
      val reading = CompletableDeferred<Unit>()
      val hold = CompletableDeferred<Unit>()
      agent.taken = { own ->
        object : OwnTurn by own {
          override val events: Flow<AgentEvent> = flow {
            own.events.collect {
              emit(it)
              if (reading.complete(Unit)) hold.await()
            }
          }
        }
      }
      val turn = launch { f.session.send("second") }
      withTimeout(10_000) { agent.promptEntered.await() }
      val own = agent.wake()
      own.send(AgentEvent.MessageChunk("a"), AgentEvent.ToolCallStarted("x", "Read", "read"), AgentEvent.MessageChunk("b"))
      agent.promptGate = null
      gate.complete(Unit)
      withTimeout(10_000) { reading.await() }
      assertEquals("prompt", own.endedBy)
      // The caller of the turn goes away while the session reads the own turn.
      turn.cancel()
      delay(50)
      hold.complete(Unit)
      turn.join()
      f.awaitIdle()
      // The same reader wrote the rest: the rows are of turn 2, each once, and the call is closed.
      assertEquals(listOf("t1-u", "t1-m1", "t2-u", "t2-m1", "t2-tool-x", "t2-m2"), f.keys())
      assertEquals(listOf("started", "a", "b"), f.answers())
      assertEquals(ToolStatus.FAILED, (f.items()[4] as TranscriptItem.ToolCall).status)
      delay(100)
      assertEquals(6, f.items().size)
      assertFalse(f.session.busy)
    }
  }

  @Test
  fun `each own turn of 200 that open when the worker lets go is run once, and no message is lost`() = withTempHome {
    agentTest { background ->
      // A scratch folder: no turn takes a snapshot, so each round is short.
      val f = fixture(background, folder = Files.createDirectories(j3.J3Paths.scratch().resolve("rounds")).toString())
      val rounds = 200
      repeat(rounds) { round ->
        val turn = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.send("m$round") }
        // The agent opens its turn at the end of the turn of the prompt: a different moment in each round.
        // A spin wait, with a time limit of its own: a time limit of a coroutine does not end a loop that does not suspend.
        val limit = System.nanoTime() + 10_000_000_000
        while (f.agentOrNull()?.prompts?.size != round + 1 || f.thread().state != ThreadState.IDLE) {
          check(System.nanoTime() < limit) { "round $round: the turn of the prompt did not end" }
          Thread.onSpinWait()
        }
        repeat((round % 16) * 200) { Thread.onSpinWait() }
        val own = f.agent().wake()
        own.send(AgentEvent.MessageChunk("r$round"))
        own.finish()
        turn.join()
        f.await("the own turn of round $round") { f.answers().count { it == "r$round" } == 1 && !f.session.busy }
      }
      f.awaitIdle()
      val answers = f.answers()
      for (round in 0 until rounds) assertEquals(1, answers.count { it == "r$round" }, "round $round")
      assertEquals(rounds, answers.count { it == "started" })
      assertEquals((0 until rounds).map { "m$it" }, f.agent().prompts.toList())
      assertEquals((0 until rounds).map { "m$it" }, f.users().map { it.text })
      // Each own turn was taken: none waits in the connection.
      assertNull(f.agent().takeOwnTurn())
      assertTrue(f.agent().woken.all { it.endedBy != null })
      assertEquals(f.keys().size, f.keys().toSet().size)
    }
  }

  @Test
  fun `the deletion of a thread stops its own turn and takes no later one`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("at work"))
      f.await("the words of the own turn") { "t1-o1-m1" in f.keys() }
      // A second own turn waits in the connection.
      val later = f.agent().wake()
      later.send(AgentEvent.MessageChunk("later"))
      f.agent().onCancel = { own.finish(AgentEvent.TurnEnded("cancelled"), by = "stop") }
      assertTrue(f.session.retire(waitMs = 10_000))
      assertFalse(f.session.busy)
      assertEquals(1, f.agent().cancels.get())
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-m1", "t1-o1-n1"), f.keys())
      // An own turn that opens now starts no worker.
      f.agent().wake().send(AgentEvent.MessageChunk("too late"))
      delay(150)
      assertFalse(f.session.busy)
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-m1", "t1-o1-n1"), f.keys())
      assertNull(later.endedBy)
    }
  }

  @Test
  fun `the outcome of an own turn reads only the notices of its own part`() = withTempHome { home ->
    agentTest { background ->
      // The turn of the prompt has an error notice: a rule of the project refused its command. It ends well.
      val folder = project(home, """{"never": ["git stash*"]}""")
      val f = fixture(background, folder = folder.toString()) { commandAsk("stash-1", "r-stash", "git stash list") + AgentEvent.TurnEnded("end_turn") }
      f.session.send("go")
      assertTrue(f.notices().any { it.isError })
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
      // An own turn that ends well is done.
      val first = f.agent().wake()
      first.send(AgentEvent.MessageChunk("ended"))
      first.finish()
      f.await("the first own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
      assertNull(f.thread().problem)
      // An own turn that ends for a reason of the agent, with no error of its own, has not failed.
      val second = f.agent().wake()
      second.send(AgentEvent.MessageChunk("cut"))
      second.finish(AgentEvent.TurnEnded("max_tokens"))
      f.await("the second own turn") { "t1-o2-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
      assertNull(f.thread().problem)
    }
  }

  @Test
  fun `an own turn that fails makes the thread failed with its problem, and the connection is dropped`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val agent = f.agent()
      val own = agent.wake()
      own.send(AgentEvent.MessageChunk("at work"))
      own.finish(AgentEvent.Failed("x"), by = "closed")
      f.await("the notice of the failure") { "t1-o1-n1" in f.keys() }
      f.awaitIdle()
      assertEquals(TranscriptItem.Notice("t1-o1-n1", "x", isError = true), f.items().last())
      assertEquals(TurnOutcome.FAILED, f.thread().outcome)
      assertEquals("x", f.thread().problem)
      assertFalse(f.session.connected)
      assertTrue(agent.closed)
    }
  }

  @Test
  fun `an own turn whose events stop with no end makes the thread failed, and says that the agent stopped`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val agent = f.agent()
      val own = agent.wake()
      own.send(wakeEvents().first())
      f.await("the call of the own turn") { "t1-o1-tool-wake-1" in f.keys() }
      own.cut()
      f.awaitIdle()
      assertEquals(TurnOutcome.FAILED, f.thread().outcome)
      assertEquals("The agent stopped.", f.thread().problem)
      // No notice is written for it. The call that was open is closed.
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-tool-wake-1"), f.keys())
      assertEquals(ToolStatus.FAILED, (f.items().last() as TranscriptItem.ToolCall).status)
      assertFalse(f.session.connected)
      assertTrue(agent.closed)
    }
  }

  @Test
  fun `the time of an own turn is added to the time of its turn`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      // The turn of the prompt took 7 seconds.
      f.store.append(f.id, f.users().single().copy(seconds = 7))
      val woke = System.currentTimeMillis()
      val own = f.agent().wake(startedAt = woke - 5_000)
      own.send(AgentEvent.MessageChunk("ended"))
      own.finish()
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      // 7 seconds, and the time from the start of the own turn to its end. The end is not after this moment.
      val seconds = f.users().single().seconds!!
      val most = 7 + (System.currentTimeMillis() - (woke - 5_000)) / 1000
      assertTrue(seconds in 12..most, "seconds $seconds, at most $most")
      // The message keeps its place.
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-m1"), f.keys())
    }
  }

  @Test
  fun `a settled thread stays settled through an own turn, and the items are kept`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      f.store.update(f.id) { it.copy(state = ThreadState.SETTLED) }
      val own = f.agent().wake()
      own.send(wakeEvents().first())
      f.await("the call of the own turn") { "t1-o1-tool-wake-1" in f.keys() }
      assertEquals(ThreadState.SETTLED, f.thread().state)
      own.send(*wakeEvents().drop(1).toTypedArray())
      own.finish()
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(ThreadState.SETTLED, f.thread().state)
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-tool-wake-1", "t1-o1-m1"), f.keys())
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }

  @Test
  fun `Codex on 5e8cae53a7db - an own turn that is open when a prompt is read does not hold the prompt, and runs after it`() = withTempHome {
    agentTest { background ->
      lateinit var f: Fixture
      lateinit var own: WakingAgent.Woken
      // The connection gives an open own turn while the session still reads the events of the prompt `second`.
      f = fixture(background) { text ->
        if (text == "second") own = f.agent().wakeNow().also { it.send(AgentEvent.MessageChunk("woke")) }
        listOf(AgentEvent.MessageChunk("answer to $text"), AgentEvent.TurnEnded("end_turn"))
      }
      f.session.send("first")
      val turn = launch { f.session.send("second") }
      // The prompt is read to its end. Then the worker runs the own turn, as a part of that turn.
      f.await("the words of the own turn") { "t2-o1-m1" in f.keys() }
      assertEquals(listOf("t1-u", "t1-m1", "t2-u", "t2-m1", "t2-o1-m1"), f.keys())
      assertEquals(listOf("answer to first", "answer to second", "woke"), f.answers())
      assertNull(own.endedBy)
      assertEquals(ThreadState.WORKING, f.thread().state)
      own.send(AgentEvent.MessageChunk(", and ended"))
      own.finish()
      turn.join()
      f.awaitIdle()
      assertEquals(listOf("answer to first", "answer to second", "woke, and ended"), f.answers())
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }

  @Test
  fun `Codex on 5e8cae53a7db - an own turn that a prompt took over is kept when the prompt ends with no event`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, folder = project(home).toString()) { text ->
        if (text == "second") emptyList() else listOf(AgentEvent.MessageChunk("started"), AgentEvent.TurnEnded("end_turn"))
      }
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
      f.session.send("go")
      val agent = f.agent()
      val gate = CompletableDeferred<Unit>()
      agent.promptEntered = CompletableDeferred()
      agent.promptGate = gate
      val turn = launch { f.session.send("second") }
      withTimeout(10_000) { agent.promptEntered.await() }
      val own = agent.wake()
      own.send(AgentEvent.MessageChunk("woke"))
      own.send(*commandAsk().toTypedArray())
      agent.promptGate = null
      gate.complete(Unit)
      turn.join()
      f.awaitIdle()
      assertEquals("prompt", own.endedBy)
      // The work of the own turn is in the turn of the message. Its request is shown as dismissed, not lost.
      assertEquals(listOf("t1-u", "t1-m1", "t2-u", "t2-m1", "t2-tool-wake-1", "perm-r1"), f.keys())
      assertEquals("woke", (f.items()[3] as TranscriptItem.AgentMessage).text)
      val card = f.permissions().single()
      assertTrue(card.resolved && !card.automatic)
      assertNull(card.chosenId)
      assertEquals(emptyList<Pair<String, String?>>(), agent.permissionAnswers.toList())
      assertEquals(listOf("r1"), agent.cancelledRequests.toList())
      // The prompt had no end: the turn failed, as before this part.
      assertEquals(TurnOutcome.FAILED, f.thread().outcome)
      assertEquals("The agent stopped without an answer.", f.thread().problem)
    }
  }

  @Test
  fun `Codex on 073590839bb9 - an own turn that was put aside is kept when the prompt then fails`() = withTempHome {
    agentTest { background ->
      lateinit var f: Fixture
      // The connection gives an own turn that has ended while the session still reads the prompt. Then the prompt fails.
      f = fixture(background) { text ->
        if (text == "second") {
          f.agent().wakeNow().also { it.send(AgentEvent.MessageChunk("woke")); it.finish() }
          listOf(AgentEvent.MessageChunk("answer to second"), AgentEvent.Failed("The agent broke."))
        }
        else listOf(AgentEvent.MessageChunk("answer to $text"), AgentEvent.TurnEnded("end_turn"))
      }
      f.session.send("first")
      val agent = f.agent()
      f.session.send("second")
      f.awaitIdle()
      // The failure let the connection go. The work of the own turn is still written, after the rows of the prompt.
      assertTrue(agent.closed)
      assertEquals(listOf("t1-u", "t1-m1", "t2-u", "t2-m1", "t2-n1", "t2-o1-m1"), f.keys())
      assertEquals("woke", (f.items().last() as TranscriptItem.AgentMessage).text)
      assertFalse(f.session.busy)
    }
  }

  @Test
  fun `Codex on 073590839bb9 - an own turn that waits when its worker is cut off is run by a new worker`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("go")
      val agent = f.agent()
      agent.promptEntered = CompletableDeferred()
      agent.promptGate = CompletableDeferred()
      val turn = launch { f.session.send("second") }
      withTimeout(10_000) { agent.promptEntered.await() }
      // The agent opens a turn by itself while the worker is busy. Then the caller of the turn goes away.
      val own = agent.wake()
      own.send(AgentEvent.MessageChunk("woke"))
      delay(50)
      agent.promptGate = null
      turn.cancel()
      turn.join()
      // No prompt started, so the own turn is still open. A new worker reads it.
      f.await("the words of the own turn") { "t2-o1-m1" in f.keys() }
      assertNull(own.endedBy)
      assertEquals(ThreadState.WORKING, f.thread().state)
      own.finish()
      f.awaitIdle()
      assertEquals(listOf("go"), agent.prompts.toList())
      assertEquals("woke", (f.items().last() as TranscriptItem.AgentMessage).text)
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }
  // --- the record of Claude ends an own turn ---------------------------------------------------------------------------

  /** A config folder of Claude. With [record], the session `s-1` has a record in it. Gives the folder and the file of the record. */
  private fun config(home: Path, record: Boolean = true): Pair<Path, Path> {
    val config = home.resolve("claude-config")
    val file = Files.createDirectories(config.resolve("projects").resolve("-a-project")).resolve("s-1.jsonl")
    if (record) Files.writeString(file, "{\"type\":\"user\"}\n")
    return config to file
  }

  /** The line of the record that tells the end of a turn at the time [at]. Only the fields that j3 reads. */
  private fun summary(at: Long) = """{"type":"system","subtype":"stop_hook_summary","timestamp":"${java.time.Instant.ofEpochMilli(at)}"}""" + "\n"

  private fun add(file: Path, text: String) {
    Files.writeString(file, text, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)
  }

  @Test
  fun `the record of Claude ends an own turn that has no end event, and an earlier summary ends nothing`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, agentId = "claude", config = config)
      f.session.recordPollMs = 20
      f.session.send("go")
      val start = System.currentTimeMillis()
      // The summary of the turn of the prompt is in the record. It is before the start of the own turn.
      add(record, summary(start - 1_000))
      val own = f.agent().wake(startedAt = start)
      own.send(*wakeEvents().toTypedArray())
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      delay(200)
      assertNull(own.endedBy)
      assertEquals(ThreadState.WORKING, f.thread().state)
      assertTrue(f.session.followerJob()?.isActive == true)
      add(record, summary(start + 50))
      f.awaitIdle()
      assertEquals("record", own.endedBy)
      assertEquals(ThreadState.IDLE, f.thread().state)
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
      // The follower ends with the own turn: no task runs.
      f.await("the follower is over") { f.session.followerJob()?.isActive != true }
    }
  }

  @Test
  fun `the record ends only the own turn that is open`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, agentId = "claude", config = config)
      f.session.recordPollMs = 20
      f.session.send("go")
      val start = System.currentTimeMillis()
      val first = f.agent().wake(startedAt = start)
      first.send(AgentEvent.MessageChunk("one"))
      f.await("the first own turn") { "t1-o1-m1" in f.keys() }
      add(record, summary(start + 10))
      f.awaitIdle()
      assertEquals("record", first.endedBy)
      // The second own turn starts later than that summary. A new summary ends it.
      val second = f.agent().wake(startedAt = start + 5_000)
      second.send(AgentEvent.MessageChunk("two"))
      f.await("the second own turn") { "t1-o2-m1" in f.keys() }
      delay(200)
      assertNull(second.endedBy)
      add(record, summary(start + 5_000))
      f.awaitIdle()
      assertEquals("record", second.endedBy)
    }
  }

  @Test
  fun `with no record file an own turn ends by the end of the agent, and the follower is over after it`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home, record = false)
      val f = fixture(background, agentId = "claude", config = config)
      f.session.recordPollMs = 20
      f.session.send("go")
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("ended"))
      f.await("the follower of the own turn") { f.session.followerJob()?.isActive == true }
      delay(100)
      assertNull(own.endedBy)
      own.finish()
      f.awaitIdle()
      assertEquals("mark", own.endedBy)
      f.await("the follower is over") { f.session.followerJob()?.isActive != true }
    }
  }

  @Test
  fun `a close of the session during an own turn cancels the follower`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, agentId = "claude", config = config)
      f.session.recordPollMs = 20
      f.session.send("go")
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("at work"))
      f.await("the follower of the own turn") { f.session.followerJob()?.isActive == true }
      val job = f.session.followerJob()!!
      f.session.close()
      // The follower is over. The close cancels it, or it ends by itself when the own turn is closed first.
      withTimeout(10_000) { job.join() }
      f.awaitIdle()
      assertEquals("closed", own.endedBy)
      assertNull(f.session.followerJob())
    }
  }


  @Test
  fun `the record is not looked for when the agent is not Claude, and the own turn ends by the end of the agent`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, agentId = "scripted", config = config)
      f.session.recordPollMs = 20
      f.session.send("go")
      val start = System.currentTimeMillis()
      val own = f.agent().wake(startedAt = start)
      own.send(AgentEvent.MessageChunk("at work"))
      f.await("the words of the own turn") { "t1-o1-m1" in f.keys() }
      add(record, summary(start + 50))
      delay(250)
      assertNull(f.session.followerJob())
      assertNull(own.endedBy)
      assertEquals(ThreadState.WORKING, f.thread().state)
      own.finish(by = "quiet")
      f.awaitIdle()
      assertEquals("quiet", own.endedBy)
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }
  @Test
  fun `after a restart of j3 a new session leaves the rows of an own turn as they are, and its first turn is turn 2`() = withTempHome {
    agentTest { background ->
      // j3 closed while the thread worked in an own turn. j3 stops the agents when it closes.
      val first = ThreadStore()
      val id = first.create("/tmp", "scripted", null, "New thread").id
      val call = TranscriptItem.ToolCall("t1-o1-tool-x", "Terminal", "execute", ToolStatus.RUNNING, command = WAKE_COMMAND)
      val words = TranscriptItem.AgentMessage("t1-o1-m1", "ended")
      for (item in listOf(TranscriptItem.UserMessage("t1-u", "go"), TranscriptItem.AgentMessage("t1-m1", "started"), call, words)) first.append(id, item)
      first.flush(id)
      first.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 5, outcome = null) }
      val store = ThreadStore()
      assertEquals(ThreadState.IDLE, store.get(id)!!.state)
      assertEquals(TurnOutcome.FAILED, store.get(id)!!.outcome)
      val made = CopyOnWriteArrayList<WakingAgent>()
      val session = ThreadSession(id, store, AgentDefinition("scripted", "Scripted") { WakingAgent().also { made += it } }, background, claudeConfig = { Path.of("/nonexistent-j3-test-config") })
      session.swept.join()
      delay(100)
      // No worker starts by itself, and nothing is written.
      assertFalse(session.busy)
      assertEquals(ThreadState.IDLE, store.get(id)!!.state)
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-tool-x", "t1-o1-m1"), store.transcript(id).map { it.key })
      session.send("again")
      // `t2-n1` says that the agent started anew, as after each restart.
      assertEquals(listOf("t1-u", "t1-m1", "t1-o1-tool-x", "t1-o1-m1", "t2-u", "t2-n1", "t2-m1"), store.transcript(id).map { it.key })
      assertEquals(call, store.transcript(id)[2])
      assertEquals(words, store.transcript(id)[3])
      assertEquals(2, turnOf(store.transcript(id)))
      assertEquals(TurnOutcome.DONE, store.get(id)!!.outcome)
      // An own turn of the new session is a part of turn 2.
      val own = made.single().wake()
      own.send(AgentEvent.MessageChunk("woke"))
      own.finish()
      withTimeout(10_000) { while ("t2-o1-m1" !in store.transcript(id).map { it.key } || session.busy) delay(5) }
    }
  }

  // --- the notice of the command stands before the work of the own turn ------------------------------------------------

  private val task = "bii5195wh"

  /** A turn that starts the trial's task in the session `s-1`, with its output in the project folder of [config]. */
  private fun taskTurn(): List<AgentEvent> {
    val start = j3.threads.BackgroundStart(task, "/private/tmp/claude-501/-a-project/s-1/tasks/$task.output")
    return trialEvents(start = start, output = j3.threads.TRIAL_OUTPUT.replace(j3.threads.TRIAL_PATH, start.outputPath)) + AgentEvent.MessageChunk("started") + AgentEvent.TurnEnded("end_turn")
  }

  @Test
  fun `the notice of the command that ended stands before the first row of the own turn that it caused`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, agentId = "claude", config = config) { taskTurn() }
      // The next read of the record by the clock is a minute away.
      f.session.recordPollMs = 60_000
      f.session.send("go")
      assertEquals(setOf(task), f.session.followedTasks)
      f.await("the follower") { f.session.followerJob()?.isActive == true }
      delay(200)
      // Claude writes the line of the end, and wakes the agent a moment later.
      add(record, "$RECORDED_END\n")
      val own = f.agent().wake()
      own.send(*wakeEvents().toTypedArray())
      own.finish()
      // The session is idle also before the worker took the own turn. The answer shows that the turn was read.
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      val keys = f.keys()
      val notice = f.items().indexOfFirst { it is TranscriptItem.CommandEnded }
      assertTrue(notice >= 0, "$keys")
      assertTrue(notice < keys.indexOf("t1-o1-tool-wake-1"), "$keys")
      assertEquals(1, f.items().count { it is TranscriptItem.CommandEnded })
      assertEquals(emptySet<String>(), f.session.followedTasks)
    }
  }

  @Test
  fun `an own turn does not wait longer than its limit for a read of the record`() = withTempHome { home ->
    agentTest { background ->
      val (folder, _) = config(home)
      val slow = java.util.concurrent.atomic.AtomicBoolean(false)
      val store = ThreadStore()
      val id = store.create("/tmp", "claude", null, "New thread").id
      val made = CopyOnWriteArrayList<WakingAgent>()
      val agent = AgentDefinition("claude", "Scripted") { WakingAgent(false) { taskTurn() }.also { made += it } }
      // The folder of Claude's files answers after 3 s: a read of the record takes that long.
      val session = ThreadSession(id, store, agent, background, claudeConfig = { if (slow.get()) Thread.sleep(3_000); folder })
      val f = Fixture(store, id, session, made)
      session.recordPollMs = 60_000
      session.ownNoticeWaitMs = 100
      session.send("go")
      f.await("the follower") { session.followerJob()?.isActive == true }
      delay(200)
      slow.set(true)
      val at = System.nanoTime()
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("woke"))
      f.await("the words of the own turn") { "t1-o1-m1" in f.keys() }
      val waited = (System.nanoTime() - at) / 1_000_000
      assertTrue(waited < 2_000, "waited $waited ms")
      own.finish()
      f.awaitIdle()
      slow.set(false)
    }
  }

  @Test
  fun `an own turn with no background task waits for no read of the record`() = withTempHome { home ->
    agentTest { background ->
      val (folder, _) = config(home)
      val slow = java.util.concurrent.atomic.AtomicBoolean(false)
      val store = ThreadStore()
      val id = store.create("/tmp", "claude", null, "New thread").id
      val made = CopyOnWriteArrayList<WakingAgent>()
      val agent = AgentDefinition("claude", "Scripted") { WakingAgent().also { made += it } }
      val session = ThreadSession(id, store, agent, background, claudeConfig = { if (slow.get()) Thread.sleep(3_000); folder })
      val f = Fixture(store, id, session, made)
      session.recordPollMs = 60_000
      session.ownNoticeWaitMs = 60_000
      session.send("go")
      // The first own turn starts the follower. The follower then sleeps for a minute, and is still there.
      val first = f.agent().wake()
      first.send(AgentEvent.MessageChunk("one"))
      f.await("the follower") { session.followerJob()?.isActive == true }
      // The follower has read once while the own turn was open: it sleeps now. A follower that had not read yet
      // would find no own turn after the end below, and end at once.
      withTimeout(5_000) { session.followerRound() }
      first.finish()
      f.awaitIdle()
      assertTrue(session.followerJob()?.isActive == true)
      // A read of the record now takes 3 s. The second own turn does not ask for one.
      slow.set(true)
      val at = System.nanoTime()
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("woke"))
      f.await("the words of the own turn") { "t1-o2-m1" in f.keys() }
      val waited = (System.nanoTime() - at) / 1_000_000
      assertTrue(waited < 2_000, "waited $waited ms")
      own.finish()
      f.awaitIdle()
      slow.set(false)
    }
  }

  @Test
  fun `the session says how its last own turn ended, and its quiet time can be set for the connection that it opens`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", j3.agents.AgentDefinitions.replay.id, null, "New thread").id
      val session = ThreadSession(id, store, j3.agents.AgentDefinitions.replay, background)
      val f = Fixture(store, id, session, emptyList())
      assertNull(session.ownEndedBy)
      // Replay sends no mark and has no record: only the quiet rule ends its own turn. By the rule of 45 s the test waits too long.
      session.ownQuietMs = 300
      session.send("wake-quiet")
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      f.await("the end of the own turn") { session.ownEndedBy != null }
      assertEquals("quiet", session.ownEndedBy)
      f.awaitIdle()
      assertEquals(j3.threads.TurnOutcome.DONE, f.thread().outcome)
    }
  }

  @Test
  fun `Codex on 994c6a44e631 - an own turn waits also for a follower that still starts`() = withTempHome { home ->
    agentTest { background ->
      val (folder, record) = config(home)
      val slow = java.util.concurrent.atomic.AtomicBoolean(true)
      val store = ThreadStore()
      val id = store.create("/tmp", "claude", null, "New thread").id
      val made = CopyOnWriteArrayList<WakingAgent>()
      val agent = AgentDefinition("claude", "Scripted") { WakingAgent(false) { taskTurn() }.also { made += it } }
      // The folder of Claude's files answers after 400 ms: the start of the follower takes that long.
      val session = ThreadSession(id, store, agent, background, claudeConfig = { if (slow.get()) Thread.sleep(400); folder })
      val f = Fixture(store, id, session, made)
      session.recordPollMs = 60_000
      session.send("go")
      assertEquals(setOf(task), session.followedTasks)
      // The follower is not there yet. The command ends, and the agent wakes at once.
      assertNull(session.followerJob())
      add(record, "$RECORDED_END\n")
      val own = f.agent().wake()
      slow.set(false)
      own.send(*wakeEvents().toTypedArray())
      own.finish()
      // The session is idle also before the worker took the own turn. The answer shows that the turn was read.
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      val keys = f.keys()
      val notice = f.items().indexOfFirst { it is TranscriptItem.CommandEnded }
      assertTrue(notice >= 0, "$keys")
      assertTrue(notice < keys.indexOf("t1-o1-tool-wake-1"), "$keys")
    }
  }

  // --- the count of the running background subagents, and done once (part 34, Task 17) --------------------------------

  /** The subagent of the trial of 2026-12-10, started in the session `s-1` of [WakingAgent], with a record in `-a-project`. */
  private val agentStart = j3.threads.BackgroundStart(
    j3.threads.TRIAL_AGENT, "/private/tmp/claude-501/-a-project/s-1/tasks/${j3.threads.TRIAL_AGENT}.output", j3.threads.BackgroundKind.SUBAGENT,
  )

  private val startedTurn = subagentEvents(start = agentStart) + AgentEvent.MessageChunk("started") + AgentEvent.TurnEnded("end_turn")

  /** The line of Claude's record that tells the end of that subagent, with only the fields that are read. */
  private val agentEnd =
    """{"type":"queue-operation","operation":"enqueue","timestamp":"2026-12-10T10:30:05.000Z","sessionId":"s","content":"<task-notification>\n<task-id>${j3.threads.TRIAL_AGENT}</task-id>\n<status>completed</status>\n<summary>Agent \"Wait and say ok\" finished</summary>\n</task-notification>"}""" + "\n"

  /** What the user is told about the thread, and each state that the thread list showed, in order: a look at each change of the store. */
  private class Told(scope: CoroutineScope, private val f: Fixture) {
    private val tracker = j3.attention.AttentionTracker(f.store.list())
    private val events = CopyOnWriteArrayList<j3.attention.AttentionKind>()
    val shown = CopyOnWriteArrayList<j3.ui.ThreadStatus>()
    private val order = Any()

    init {
      scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { f.store.changes.collect { look() } }
    }

    private fun look() = synchronized(order) {
      f.store.get(f.id)?.let { shown += j3.ui.threadStatus(it) }
      events += tracker.changed(f.store.list(), { emptyList() }).map { it.kind }
    }

    fun all(): List<j3.attention.AttentionKind> {
      look()
      return events.toList()
    }
  }

  /** A thread that the user looked at before its first turn, whose turn 1 started the subagent of the trial. Gives the record too. */
  private suspend fun withAgent(scope: CoroutineScope, home: Path, waitMs: Long = 100, turn: (String) -> List<AgentEvent> = { startedTurn }): Triple<Fixture, Path, Told> {
    val (config, record) = config(home)
    val f = fixture(scope, config = config, turn = turn)
    f.session.recordPollMs = 20
    f.session.agentsDoneWaitMs = waitMs
    f.store.markRead(f.id, at = 1)
    val told = Told(scope, f)
    f.session.send("go")
    assertEquals(1, f.thread().backgroundAgents)
    assertEquals(setOf(j3.threads.TRIAL_AGENT), f.session.followedTasks)
    return Triple(f, record, told)
  }

  @Test
  fun `the end of a subagent that wakes the agent keeps the thread working until the own turn is over, and done is said once`() = withTempHome { home ->
    agentTest { background ->
      val (f, record, told) = withAgent(background, home)
      assertEquals(emptyList<Any>(), told.all())
      val from = told.shown.size
      add(record, agentEnd)
      delay(30)
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("ended"))
      own.finish()
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      f.await("no count") { f.thread().backgroundAgents == 0 }
      val after = f.thread()
      delay(300)
      // #79: the count follows the end of the subagent at once, and the own turn works. The last write says done.
      val looks = told.shown.drop(from)
      assertEquals(j3.ui.ThreadStatus.DONE_UNREAD, looks.last())
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), told.all())
      assertEquals(after.finishedAt, f.thread().finishedAt)
      assertEquals(ThreadState.IDLE, f.thread().state)
    }
  }

  @Test
  fun `an own turn that is still open when the wait is over says done once, at its end`() = withTempHome { home ->
    agentTest { background ->
      val (f, record, told) = withAgent(background, home)
      add(record, agentEnd)
      delay(30)
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("ended"))
      f.await("the answer of the own turn") { "t1-o1-m1" in f.keys() }
      // The wait is over while the own turn runs: the count goes, and the thread works on by its stored state.
      f.await("no count") { f.thread().backgroundAgents == 0 }
      assertEquals(ThreadState.WORKING, f.thread().state)
      delay(200)
      assertEquals(emptyList<Any>(), told.all())
      own.finish()
      f.awaitIdle()
      delay(300)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), told.all())
    }
  }

  @Test
  fun `an own turn that fails in the wait after the last end is told once as a failure`() = withTempHome { home ->
    agentTest { background ->
      val (f, record, told) = withAgent(background, home, waitMs = 600)
      add(record, agentEnd)
      f.await("the end of the subagent") { f.items().filterIsInstance<TranscriptItem.Background>().single().state == "finished" }
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("at work"))
      own.finish(AgentEvent.Failed("x"), by = "closed")
      f.await("the failure") { f.thread().outcome == TurnOutcome.FAILED }
      f.awaitIdle()
      f.await("no count") { f.thread().backgroundAgents == 0 }
      delay(300)
      assertEquals(listOf(j3.attention.AttentionKind.FAILED), told.all())
    }
  }

  @Test
  fun `a subagent that an own turn started carries the thread after that turn`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config = config)
      f.session.agentsDoneWaitMs = 100
      f.store.markRead(f.id, at = 1)
      f.session.send("go")
      val told = Told(background, f)
      assertEquals(0, f.thread().backgroundAgents)
      val own = f.agent().wake()
      own.send(*subagentEvents(start = agentStart).toTypedArray())
      f.await("the count") { f.thread().backgroundAgents == 1 }
      own.finish()
      f.awaitIdle()
      delay(300)
      val item = f.items().filterIsInstance<TranscriptItem.Background>().single()
      assertEquals("bg-t1-o1-tool-$AGENT_CALL", item.key)
      assertEquals("running", item.state)
      assertEquals(1, f.thread().backgroundAgents)
      assertEquals(ThreadState.IDLE, f.thread().state)
      assertEquals(j3.ui.ThreadStatus.WORKING, j3.ui.threadStatus(f.thread()))
      // The end of the own turn tells nothing: the subagent runs.
      assertEquals(emptyList<Any>(), told.all())
    }
  }

  @Test
  fun `a message of the user in the wait after the last end takes the count, and only the end of its turn says done`() = withTempHome { home ->
    agentTest { background ->
      val (f, record, told) = withAgent(background, home, waitMs = 300) { text ->
        if (text == "go") startedTurn else listOf(AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      }
      // #79: the reply's end is turnFinishedAt while the subagent lives; finishedAt is not written.
      val turnEnd = f.thread().turnFinishedAt
      var inside: j3.threads.J3Thread? = null
      f.agent().beforeLast = {
        // The wait is over while the turn of the user runs.
        f.await("no count") { f.thread().backgroundAgents == 0 }
        delay(100)
        inside = f.thread()
      }
      add(record, agentEnd)
      f.await("the end of the subagent") { f.items().filterIsInstance<TranscriptItem.Background>().single().state == "finished" }
      f.session.send("more")
      assertEquals(ThreadState.WORKING, inside!!.state)
      assertEquals(null, inside!!.finishedAt)
      assertTrue(f.thread().finishedAt!! > turnEnd!!)
      delay(400)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), told.all())
    }
  }

  @Test
  fun `Codex on a1d85597428d - the wait of an earlier end does not say done for a subagent that started after it`() = withTempHome { home ->
    agentTest { background ->
      val second = j3.threads.BackgroundStart("agentB2", agentStart.outputPath.replace(j3.threads.TRIAL_AGENT, "agentB2"), j3.threads.BackgroundKind.SUBAGENT)
      val (f, record, told) = withAgent(background, home, waitMs = 600) { text ->
        if (text == "go") startedTurn
        else subagentEvents("call-b", second, "Second") + AgentEvent.MessageChunk("started again") + AgentEvent.TurnEnded("end_turn")
      }
      fun states() = f.items().filterIsInstance<TranscriptItem.Background>().map { it.state }
      add(record, agentEnd)
      f.await("the end of the first subagent") { states() == listOf("finished") }
      val firstEnd = System.nanoTime()
      // A turn of the user starts a second subagent inside the wait, and that subagent ends later.
      f.session.send("more")
      assertEquals(1, f.thread().backgroundAgents)
      delay(300)
      add(record, agentEnd.replace(j3.threads.TRIAL_AGENT, "agentB2"))
      f.await("the end of the second subagent") { states() == listOf("finished", "finished") }
      // The wait of the first end is over, the wait of the second is not: nothing is told. The count followed the
      // end at once (#79).
      delay(750 - (System.nanoTime() - firstEnd) / 1_000_000)
      assertEquals(0, f.thread().backgroundAgents)
      assertEquals(emptyList<Any>(), told.all())
      // The wait of the second end says done, once.
      f.await("done is told") { told.all().isNotEmpty() }
      delay(300)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), told.all())
    }
  }

  @Test
  fun `a subagent that ended with its session writes no time - a thread that was read stays read, and an end of a turn that nobody saw is unread`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, told) = withAgent(background, home)
      // The end of the turn was held back while the subagent ran. Nobody looked at the thread since.
      assertFalse(j3.ui.isUnread(f.thread(), inFront = false))
      f.session.close()
      assertEquals(0, f.thread().backgroundAgents)
      assertTrue(j3.ui.isUnread(f.thread(), inFront = false))
      assertEquals(emptyList<Any>(), told.all())
      // The user looked at the thread after the end of the turn: the end of the session does not make it unread.
      val (g, _, _) = withAgent(background, home.resolve("second").also { Files.createDirectories(it) })
      delay(5)
      g.store.markRead(g.id)
      g.session.close()
      assertEquals(0, g.thread().backgroundAgents)
      assertFalse(j3.ui.isUnread(g.thread(), inFront = false))
    }
  }

  // --- the steps of a background subagent are written under its row (part 34, Task 19) ----------------------------------

  private val launcherKey = "t1-tool-$AGENT_CALL"
  private val stepKey = "t1-tool-$STEP_CALL"
  private fun Fixture.step(key: String = stepKey) = items().firstOrNull { it.key == key } as? TranscriptItem.ToolCall
  private fun Fixture.calls() = items().filterIsInstance<TranscriptItem.ToolCall>().map { it.key }

  @Test
  fun `a step that comes with no turn open is written under the row of its subagent, and opens no own turn`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, told) = withAgent(background, home)
      for (event in stepEvents()) f.agent().steps.trySend(event)
      f.await("the end of the step") { f.step()?.status == ToolStatus.DONE }
      val step = f.step()!!
      assertEquals(launcherKey, step.parent)
      assertEquals(listOf("sleep 12", "sleep 12", "Bash"), listOf(step.title, step.command, step.toolName))
      assertEquals(false, step.interrupted)
      assertEquals(listOf(launcherKey, stepKey), f.calls())
      // No turn ran for it.
      delay(100)
      assertEquals(ThreadState.IDLE, f.thread().state)
      assertFalse(f.session.busy)
      assertEquals(1, j3.threads.nextOwnPart(f.items(), 1))
      assertEquals(1, f.thread().backgroundAgents)
      assertEquals(emptyList<Any>(), told.all())
      assertEquals(emptyList<Any>(), f.agent().woken.toList())
    }
  }

  @Test
  fun `a step that starts in the turn of the prompt and ends with no turn is one row, and the end of the turn does not interrupt it`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, _) = withAgent(background, home) {
        subagentEvents(start = agentStart) + stepEvents().first() + AgentEvent.MessageChunk("started") + AgentEvent.TurnEnded("end_turn")
      }
      val open = f.step()!!
      assertEquals(ToolStatus.PENDING, open.status)
      assertEquals(false, open.interrupted)
      assertNull(open.endedAt)
      assertEquals(launcherKey, open.parent)
      f.agent().steps.trySend(stepEvents().last())
      f.await("the end of the step") { f.step()?.status == ToolStatus.DONE }
      assertEquals(listOf(launcherKey, stepKey), f.calls())
      val step = f.step()!!
      assertEquals(listOf("sleep 12", "sleep 12"), listOf(step.title, step.command))
      assertEquals(open.startedAt, step.startedAt)
      assertEquals(false, step.interrupted)
    }
  }

  @Test
  fun `a step that comes in the next turn of the user has the key of the turn that started its subagent`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, _) = withAgent(background, home) { text ->
        if (text == "go") startedTurn else stepEvents() + AgentEvent.MessageChunk("ok") + AgentEvent.TurnEnded("end_turn")
      }
      f.session.send("more")
      assertEquals(listOf(launcherKey, stepKey), f.calls())
      assertEquals(launcherKey, f.step()!!.parent)
      assertEquals(ToolStatus.DONE, f.step()!!.status)
      assertEquals(listOf("t1-u", launcherKey, "bg-$launcherKey", "t1-m1", "t2-u", stepKey, "t2-m1"), f.keys())
    }
  }

  @Test
  fun `a step that comes in an own turn has the key of the turn that started its subagent, and the words have the key of the own turn`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, _) = withAgent(background, home)
      val own = f.agent().wake()
      own.send(*stepEvents().toTypedArray(), AgentEvent.MessageChunk("ended"))
      own.finish()
      f.await("the words of the own turn") { "t1-o1-m1" in f.keys() }
      f.awaitIdle()
      assertEquals(listOf(launcherKey, stepKey), f.calls())
      assertEquals(ToolStatus.DONE, f.step()!!.status)
      assertEquals(listOf("t1-u", launcherKey, "bg-$launcherKey", "t1-m1", stepKey, "t1-o1-m1"), f.keys())
    }
  }

  @Test
  fun `a late step of a subagent that an own turn started has the key of that own turn`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config = config)
      f.session.send("go")
      val own = f.agent().wake()
      own.send(*subagentEvents(start = agentStart).toTypedArray())
      own.finish()
      f.await("the count") { f.thread().backgroundAgents == 1 }
      f.awaitIdle()
      for (event in stepEvents()) f.agent().steps.trySend(event)
      f.await("the end of the step") { f.step("t1-o1-tool-$STEP_CALL")?.status == ToolStatus.DONE }
      assertEquals("t1-o1-tool-$AGENT_CALL", f.step("t1-o1-tool-$STEP_CALL")!!.parent)
      assertEquals(listOf("t1-o1-tool-$AGENT_CALL", "t1-o1-tool-$STEP_CALL"), f.calls())
    }
  }

  @Test
  fun `a step of a subagent that does not run in the background is a call of its turn, as before`() = withTempHome {
    agentTest { background ->
      val f = fixture(background) { text ->
        if (text == "go") listOf(AgentEvent.MessageChunk("started"), AgentEvent.TurnEnded("end_turn"))
        else listOf(
          AgentEvent.ToolCallStarted("fg-1", "Task", "think", toolName = "Agent"),
          AgentEvent.ToolCallStarted("fg-step", "sleep 1", "execute", toolName = "Bash", parent = "fg-1", command = "sleep 1"),
          AgentEvent.TurnEnded("end_turn"),
        )
      }
      f.session.send("go")
      f.session.send("more")
      val step = f.step("t2-tool-fg-step")!!
      assertEquals("t2-tool-fg-1", step.parent)
      // The turn closed its open calls.
      assertEquals(ToolStatus.FAILED to true, step.status to step.interrupted)
      // A step on the channel of the connection whose subagent the session does not follow writes nothing.
      f.agent().steps.trySend(stepEvents().first())
      delay(150)
      assertEquals(listOf("t2-tool-fg-1", "t2-tool-fg-step"), f.calls())
    }
  }

  @Test
  fun `the end of a subagent closes its open step as interrupted, tells the connection, and an end of that step that is read later counts`() = withTempHome { home ->
    agentTest { background ->
      val (f, record, _) = withAgent(background, home)
      f.agent().steps.trySend(stepEvents().first())
      f.await("the step") { f.step() != null }
      add(record, agentEnd)
      f.await("the end of the subagent") { f.items().filterIsInstance<TranscriptItem.Background>().single().state == "finished" }
      f.await("the end of the step") { f.step()?.status == ToolStatus.FAILED }
      assertEquals(true, f.step()!!.interrupted)
      f.await("the word to the connection") { f.agent().agentsEnded.toList() == listOf(AGENT_CALL) }
      // Codex, final review: the agent sent these before the end of the subagent, and the session reads them after it.
      f.agent().stepsRead(stepEvents().last(), *stepEvents("c2").toTypedArray(), stepEvents("c3").first())
      assertEquals(ToolStatus.DONE to false, f.step()!!.let { it.status to it.interrupted })
      assertEquals(listOf(launcherKey, stepKey, "t1-tool-c2", "t1-tool-c3"), f.calls())
      assertEquals(ToolStatus.DONE to false, f.step("t1-tool-c2")!!.let { it.status to it.interrupted })
      // A step whose own end does not come does not stay open.
      assertEquals(ToolStatus.FAILED to true, f.step("t1-tool-c3")!!.let { it.status to it.interrupted })
    }
  }

  @Test
  fun `the report of a subagent that comes with no turn open ends the subagent`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, told) = withAgent(background, home)
      // A report for a task that the session does not follow ends nothing.
      f.agent().steps.trySend(AgentEvent.BackgroundReported("unknown"))
      f.agent().steps.trySend(AgentEvent.BackgroundReported(j3.threads.TRIAL_AGENT))
      f.await("the end of the subagent") { f.items().filterIsInstance<TranscriptItem.Background>().single().state == "finished" }
      f.await("no count") { f.thread().backgroundAgents == 0 }
      assertEquals(1, f.items().count { it is TranscriptItem.CommandEnded })
      // The count is written in the step of the end (#79), before the task leaves the followed ones.
      f.await("unfollowed") { f.session.followedTasks.isEmpty() }
      delay(300)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), told.all())
      assertTrue(j3.ui.threadStatus(f.thread()) != j3.ui.ThreadStatus.WORKING)
    }
  }

  @Test
  fun `a close of the session ends the listener for steps, and a new connection gets a new one`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, _) = withAgent(background, home)
      val listener = f.session.agentStepsListener()!!
      assertTrue(listener.isActive)
      f.session.close()
      assertFalse(listener.isActive)
      assertNull(f.session.agentStepsListener())
      // The steps of the subagent that ended with its session are closed, and the connection was told before it closed.
      assertEquals("gone", f.items().filterIsInstance<TranscriptItem.Background>().single().state)
      f.session.send("more")
      assertTrue(f.session.agentStepsListener()!!.isActive)
    }
  }

  @Test
  fun `a request of a step in an own turn names the row of the step`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, _) = withAgent(background, home)
      f.agent().steps.trySend(stepEvents().first())
      f.await("the step") { f.step() != null }
      val own = f.agent().wake()
      own.send(AgentEvent.PermissionAsked("r1", STEP_CALL, "sleep 12", listOf(PermissionChoice("allow", "Allow", allows = true, once = true)), toolKind = "execute", command = "sleep 12"))
      f.await("the request") { f.items().any { it is TranscriptItem.Permission } }
      val request = f.items().filterIsInstance<TranscriptItem.Permission>().single()
      assertEquals(stepKey, request.toolCallKey)
      own.finish()
      f.awaitIdle()
    }
  }

  @Test
  fun `a step that comes first in a turn of the user does not show that the agent has the message`() = withTempHome { home ->
    agentTest { background ->
      var before: List<String>? = null
      lateinit var f: Fixture
      val made = withAgent(background, home) { text ->
        if (text == "go") startedTurn else listOf(stepEvents().first(), AgentEvent.TurnEnded("end_turn"))
      }
      f = made.first
      // The thread continues another one. j3 says so in the thread when the agent shows that it has the message.
      val other = f.store.create("/tmp", "scripted", null, "Other").id
      f.store.append(other, TranscriptItem.UserMessage("t1-u", "before"))
      f.store.append(other, TranscriptItem.AgentMessage("t1-m1", "an answer"))
      f.store.flush(other)
      f.store.update(f.id) { it.copy(continues = other, continuesTitle = "Other") }
      f.agent().beforeLast = { before = f.notices().map { it.text } }
      f.session.send("more")
      assertTrue(f.step() != null)
      val said = continuedNotice("Other")
      assertFalse(said in before!!, "$before")
      // The end of the turn shows it.
      assertTrue(said in f.notices().map { it.text }, "${f.notices()}")
    }
  }

  @Test
  fun `Codex on 842d39080fd5 - a step that the turn wrote before its subagent was known is not closed by the end of that turn`() = withTempHome { home ->
    agentTest { background ->
      // The step comes before the call says that it runs in the background: the reducer of the turn writes its row.
      val launch = subagentEvents(start = agentStart)
      val (f, _, _) = withAgent(background, home) { text ->
        if (text == "go") listOf(launch.first(), stepEvents().first()) + launch.drop(1) + AgentEvent.MessageChunk("started") + AgentEvent.TurnEnded("end_turn")
        else listOf(AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      }
      // The subagent runs: its step is open after the turn.
      assertEquals(ToolStatus.PENDING to false, f.step()!!.let { it.status to it.interrupted })
      f.agent().steps.trySend(stepEvents().last())
      f.await("the end of the step") { f.step()?.status == ToolStatus.DONE }
      f.session.send("more")
      assertEquals(ToolStatus.DONE to false, f.step()!!.let { it.status to it.interrupted })
      assertEquals(listOf(launcherKey, stepKey), f.calls())
    }
  }

  @Test
  fun `Codex on 842d39080fd5 - a step that ended in the turn that wrote its start before the subagent was known keeps its end`() = withTempHome { home ->
    agentTest { background ->
      val launch = subagentEvents(start = agentStart)
      val (f, _, _) = withAgent(background, home) {
        listOf(launch.first(), stepEvents().first()) + launch.drop(1) + stepEvents().drop(1) + AgentEvent.MessageChunk("started") + AgentEvent.TurnEnded("end_turn")
      }
      val step = f.step()!!
      assertEquals(ToolStatus.DONE to false, step.status to step.interrupted)
      assertTrue(step.output!!.contains("Bash completed"), step.output)
      assertEquals(listOf(launcherKey, stepKey), f.calls())
    }
  }

  @Test
  fun `Codex on 842d39080fd5 - a step that the listener reads before the turn has read the start of its subagent is kept, and written then`() = withTempHome { home ->
    agentTest { background ->
      lateinit var f: Fixture
      val (config, _) = config(home)
      f = fixture(background, config = config) { text ->
        if (text == "go") {
          // The connection has the start of the subagent, and gives its steps, while the session has not read the start yet.
          f.agent().stepsRead(*stepEvents().toTypedArray())
          startedTurn
        }
        else listOf(AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      }
      f.session.send("go")
      f.await("the end of the step") { f.step()?.status == ToolStatus.DONE }
      assertEquals(launcherKey, f.step()!!.parent)
      assertEquals(listOf(launcherKey, stepKey), f.calls())
      // A step of a subagent that has its end is not kept for later.
      f.session.close()
      f.session.send("more")
      f.agent().steps.trySend(stepEvents("late-1").first())
      delay(150)
      assertEquals(listOf(launcherKey, stepKey), f.calls())
    }
  }

  @Test
  fun `Codex on 842d39080fd5 - a request of a step that the turn reads before the listener has written the step names the row of the step`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, _) = withAgent(background, home)
      val own = f.agent().wake()
      // The connection says whose step the call is, then asks. The start of the step is still on its way.
      own.send(
        AgentEvent.ToolCallUpdated(STEP_CALL, null, null, null, null, toolName = "Bash", parent = AGENT_CALL),
        AgentEvent.PermissionAsked("r1", STEP_CALL, "sleep 12", listOf(PermissionChoice("allow", "Allow", allows = true, once = true)), toolKind = "execute", command = "sleep 12"),
      )
      f.await("the request") { f.items().any { it is TranscriptItem.Permission } }
      assertEquals(stepKey, f.items().filterIsInstance<TranscriptItem.Permission>().single().toolCallKey)
      f.agent().steps.trySend(stepEvents().first())
      f.await("the title of the step") { f.step()?.title == "sleep 12" }
      assertEquals(listOf(launcherKey, stepKey), f.calls())
      assertEquals(launcherKey, f.step()!!.parent)
      own.finish()
      f.awaitIdle()
    }
  }

  @Test
  fun `Codex on 89822e644305 - a report that the listener reads before the turn has read the start of the subagent ends that subagent`() = withTempHome { home ->
    agentTest { background ->
      lateinit var f: Fixture
      val (config, _) = config(home)
      f = fixture(background, config = config) {
        f.agent().stepsRead(AgentEvent.BackgroundReported(j3.threads.TRIAL_AGENT))
        startedTurn
      }
      f.session.agentsDoneWaitMs = 100
      f.store.markRead(f.id, at = 1)
      val told = Told(background, f)
      f.session.send("go")
      assertEquals(listOf("finished"), f.items().filterIsInstance<TranscriptItem.Background>().map { it.state })
      assertEquals(1, f.items().count { it is TranscriptItem.CommandEnded })
      assertEquals(0, f.thread().backgroundAgents)
      assertEquals(emptySet<String>(), f.session.followedTasks)
      delay(300)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), told.all())
    }
  }

  @Test
  fun `Codex on 89822e644305 - an event of a step that is read after a later event of the same step does not take its end or its output back`() = withTempHome { home ->
    agentTest { background ->
      lateinit var f: Fixture
      val (config, record) = config(home)
      val (start, _, end) = stepEvents()
      (start as AgentEvent.ToolCallStarted).wire = 11
      (end as AgentEvent.ToolCallUpdated).wire = 13
      val middle = AgentEvent.ToolCallUpdated(STEP_CALL, ToolStatus.RUNNING, null, "part", null, parent = AGENT_CALL).apply { wire = 12 }
      f = fixture(background, config = config) {
        // The end of the step came after the result of the prompt. The session still reads the events of the prompt.
        f.agent().stepsRead(end)
        subagentEvents(start = agentStart) + start + middle + AgentEvent.MessageChunk("started") + AgentEvent.TurnEnded("end_turn")
      }
      f.session.recordPollMs = 20
      f.session.send("go")
      val step = f.step()!!
      assertEquals(listOf(ToolStatus.DONE, false, "sleep 12", "sleep 12"), listOf(step.status, step.interrupted, step.title, step.command))
      assertTrue(step.output!!.contains("Bash completed"), step.output)
      // The end of the subagent has no open step to close.
      add(record, agentEnd)
      f.await("the end of the subagent") { f.items().filterIsInstance<TranscriptItem.Background>().single().state == "finished" }
      assertEquals(step, f.step())
      assertEquals(listOf(launcherKey, stepKey), f.calls())
    }
  }

  @Test
  fun `Codex on 7d4493385cb6 - the end of a step and the report of its subagent that are read before the turn leave the step done`() = withTempHome { home ->
    agentTest { background ->
      lateinit var f: Fixture
      val (config, _) = config(home)
      val (start, _, end) = stepEvents()
      (start as AgentEvent.ToolCallStarted).wire = 11
      (end as AgentEvent.ToolCallUpdated).wire = 13
      val middle = AgentEvent.ToolCallUpdated(STEP_CALL, ToolStatus.RUNNING, null, "part", null, parent = AGENT_CALL).apply { wire = 12 }
      f = fixture(background, config = config) { text ->
        if (text == "go") {
          f.agent().stepsRead(end, AgentEvent.BackgroundReported(j3.threads.TRIAL_AGENT))
          subagentEvents(start = agentStart) + start + middle + AgentEvent.MessageChunk("started") + AgentEvent.TurnEnded("end_turn")
        }
        else listOf(AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      }
      f.session.send("go")
      fun said() = f.step()!!.let { listOf(it.status, it.interrupted, it.title) } + f.step()!!.output!!.contains("Bash completed")
      assertEquals(listOf(ToolStatus.DONE, false, "sleep 12", true), said())
      assertEquals(listOf("finished"), f.items().filterIsInstance<TranscriptItem.Background>().map { it.state })
      assertEquals(0, f.thread().backgroundAgents)
      f.session.send("more")
      assertEquals(listOf(ToolStatus.DONE, false, "sleep 12", true), said())
      assertEquals(listOf(launcherKey, stepKey), f.calls())
    }
  }

  @Test
  fun `Codex on 7d4493385cb6 - a step whose subagent ended while the turn still had its end to read gets that end`() = withTempHome { home ->
    agentTest { background ->
      lateinit var f: Fixture
      val (config, _) = config(home)
      val (start, _, end) = stepEvents()
      f = fixture(background, config = config) {
        subagentEvents(start = agentStart) + start + AgentEvent.BackgroundReported(j3.threads.TRIAL_AGENT) + end +
        AgentEvent.MessageChunk("started") + AgentEvent.TurnEnded("end_turn")
      }
      f.session.send("go")
      val step = f.step()!!
      assertEquals(listOf(ToolStatus.DONE, false, "sleep 12", launcherKey), listOf(step.status, step.interrupted, step.title, step.parent))
      assertEquals(listOf(launcherKey, stepKey), f.calls())
      assertEquals(0, f.thread().backgroundAgents)
    }
  }

  @Test
  fun `Codex on 856d1715ad5e - steps of a subagent of an earlier turn that are first read after its end stand under its row, and none stays open`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, _) = withAgent(background, home) { text ->
        if (text == "go") startedTurn
        else listOf(AgentEvent.BackgroundReported(j3.threads.TRIAL_AGENT)) + stepEvents("c1") + stepEvents("c2").first() + AgentEvent.MessageChunk("ok") + AgentEvent.TurnEnded("end_turn")
      }
      f.session.send("more")
      assertEquals(listOf(launcherKey, "t1-tool-c1", "t1-tool-c2"), f.calls())
      assertEquals(ToolStatus.DONE to false, f.step("t1-tool-c1")!!.let { it.status to it.interrupted })
      assertEquals(ToolStatus.FAILED to true, f.step("t1-tool-c2")!!.let { it.status to it.interrupted })
      assertEquals(launcherKey, f.step("t1-tool-c2")!!.parent)
    }
  }

  @Test
  fun `Codex, final review - an end that two readers tell in the same moment says done once, and not never`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, told) = withAgent(background, home)
      f.session.backgroundEnded(j3.threads.TRIAL_AGENT, j3.threads.BackgroundState.FINISHED, null, System.currentTimeMillis())
      f.session.backgroundEnded(j3.threads.TRIAL_AGENT, j3.threads.BackgroundState.FINISHED, null, System.currentTimeMillis())
      f.await("no count") { f.thread().backgroundAgents == 0 }
      delay(300)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), told.all())
      assertEquals(1, f.items().count { it is TranscriptItem.CommandEnded })
      assertEquals(j3.ui.ThreadStatus.DONE_UNREAD, j3.ui.threadStatus(f.thread()))
    }
  }

  @Test
  fun `a subagent that named no output file is ended by the record too, and the thread does not stay working`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config = config, agentId = j3.agents.AgentDefinitions.claude.id) {
        subagentEvents(start = agentStart.copy(outputPath = "")) + AgentEvent.MessageChunk("started") + AgentEvent.TurnEnded("end_turn")
      }
      f.session.recordPollMs = 20
      f.session.agentsDoneWaitMs = 100
      f.store.markRead(f.id, at = 1)
      val told = Told(background, f)
      f.session.send("go")
      assertEquals(j3.ui.ThreadStatus.WORKING, j3.ui.threadStatus(f.thread()))
      add(record, agentEnd)
      f.await("no count") { f.thread().backgroundAgents == 0 }
      // The count follows the end at once (#79); the end time is written after the wait.
      f.await("done") { j3.ui.threadStatus(f.thread()) == j3.ui.ThreadStatus.DONE_UNREAD }
      delay(150)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), told.all())
    }
  }

  @Test
  fun `Codex on c342e6788aee - a step that waited through a turn after the end of its subagent keeps its end, and a step of a subagent that was started again is work of its turn`() = withTempHome { home ->
    agentTest { background ->
      val (f, record, _) = withAgent(background, home) { text ->
        if (text == "go") startedTurn else listOf(AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      }
      f.agent().lastWire = 20
      f.agent().steps.trySend(stepEvents().first())
      f.await("the step") { f.step() != null }
      add(record, agentEnd)
      f.await("the end of the subagent") { f.agent().agentsEnded.isNotEmpty() }
      // A whole turn is read before the end of the step that waited.
      f.session.send("more")
      f.agent().stepsRead(stepEvents().last(), *stepEvents("c2").toTypedArray())
      assertEquals(ToolStatus.DONE to false, f.step()!!.let { it.status to it.interrupted })
      assertEquals(ToolStatus.DONE to false, f.step("t1-tool-c2")!!.let { it.status to it.interrupted })
      // The agent started the subagent again: the connection opens an own turn for its new step.
      val own = f.agent().wake()
      own.send((stepEvents("c3").first() as AgentEvent.ToolCallStarted).also { it.wire = 21 })
      f.await("the new step") { f.step("t2-o1-tool-c3") != null }
      assertEquals(ToolStatus.PENDING to false, f.step("t2-o1-tool-c3")!!.let { it.status to it.interrupted })
      own.finish()
      f.awaitIdle()
    }
  }
}
