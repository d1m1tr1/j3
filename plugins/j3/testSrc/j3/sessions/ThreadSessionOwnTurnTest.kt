package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.OwnTurn
import j3.agents.SessionInfo
import j3.agents.SteerOutcome
import j3.agents.ToolStatus
import j3.agents.agentTest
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
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

internal const val WAKE_COMMAND = "echo woke > woke.txt"

/** The events of the trial of 2026-12-10 for the work of an own turn (`wake-auto.jsonl`, lines 30 to 37), as the connection gives them. */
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
      for (event in events) channel.trySend(event)
    }

    /** Ends the turn as the agent does: [last] is its last event. */
    fun finish(last: AgentEvent = AgentEvent.TurnEnded("end_turn"), by: String = "mark") {
      synchronized(this) {
        if (endedBy != null) return
        endedBy = by
      }
      channel.trySend(last)
      channel.close()
    }

    /** Ends the turn with no end event, as a connection that closed does. */
    fun cut() {
      synchronized(this) {
        if (endedBy != null) return
        endedBy = "closed"
      }
      channel.close()
    }

    override fun end(reason: String) = finish(by = reason)
  }

  private val signals = Channel<Unit>(Channel.UNLIMITED)
  private val waiting = ConcurrentLinkedQueue<Woken>()
  private val lock = Any()
  private var prompting = false
  private val late = ArrayList<Woken>()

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
    val now = synchronized(lock) { if (prompting) { late += own; false } else true }
    if (now) give(own)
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
      for (event in turn(text)) emit(event)
    }
    finally {
      val given = synchronized(lock) {
        prompting = false
        ArrayList(late).also { late.clear() }
      }
      for (own in given) give(own)
    }
  }

  override suspend fun steer(message: Message): SteerOutcome {
    steered += message.text
    return steerAnswer
  }

  override suspend fun answerPermission(requestId: String, choiceId: String?) {
    permissionAnswers += requestId to choiceId
  }

  override suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) {
    questionAnswers += requestId to answers
  }

  override suspend fun selectModel(modelId: String) {}
  override suspend fun selectEffort(effortId: String) {}
  override suspend fun selectMode(modeId: String) = true

  override suspend fun cancel() {
    cancels.incrementAndGet()
    onCancel()
  }

  override fun close() {
    closed = true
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
}
