package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.PermissionChoice
import j3.agents.SessionInfo
import j3.agents.SteerOutcome
import j3.agents.agentTest
import j3.talk.ThreadFacts
import j3.threads.Scratch
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Messages of other threads go into the running turn by themselves, with the limits of a message that the user steers (#109, #120). */
class ThreadMessageIntoTurnTest {
  /** Its turn "first" gives what the test says ([say]) and stays open until [end]; every other prompt ends at once. */
  private class Agent(private val canSteer: Boolean) : AgentConnection {
    private val more = Channel<AgentEvent>(Channel.UNLIMITED)
    val prompts = CopyOnWriteArrayList<String>()
    val steered = CopyOnWriteArrayList<String>()
    private val answers = CompletableDeferred<Unit>()

    fun say(event: AgentEvent) { more.trySend(event) }
    fun asks() = say(AgentEvent.PermissionAsked("req", "tc", "Run it?", listOf(PermissionChoice("allow", "Allow", true)), toolKind = "execute"))
    fun end(reason: String = "end_turn") = say(AgentEvent.TurnEnded(reason))

    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null, canSteer = canSteer)

    override fun prompt(text: String): Flow<AgentEvent> = flow {
      prompts += text
      if (text != "first") {
        emit(AgentEvent.TurnEnded("end_turn"))
        return@flow
      }
      while (true) {
        val event = more.receive()
        emit(event)
        if (event is AgentEvent.TurnEnded) break
        if (event is AgentEvent.PermissionAsked) answers.await()
      }
    }

    override suspend fun steer(message: Message): SteerOutcome {
      steered += message.text
      return SteerOutcome.INJECTED
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) { answers.complete(Unit) }
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() {
      answers.complete(Unit)
      end("cancelled")
    }
    override fun close() { answers.complete(Unit); more.close() }
  }

  private class Fixture(val agent: Agent, val store: ThreadStore, val id: String, val session: ThreadSession) {
    val told: MutableList<String> = CopyOnWriteArrayList()
    private val from = ThreadFacts("other", "Tidy routes", "Codex", "/tmp", ThreadState.IDLE, null, false)

    fun fromThread(text: String, note: Boolean = false) {
      assertEquals(true, session.deliverFromThread(from, text, onDropped = { told += "dropped $text" }, note = note, onAccepted = { told += "accepted $text" }))
    }

    fun words(text: String) = j3.talk.wrapForAgent(from, text, from.title)
    fun waiting() = session.queued.value.map { it.text }
    fun rows() = store.transcript(id).filterIsInstance<TranscriptItem.FromThread>()

    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Prompts ${agent.prompts}, steered ${agent.steered}, waiting ${waiting()}, told $told", e) }
    }

    suspend fun idle() = await("the session is idle") { !session.busy && store.get(id)?.state == ThreadState.IDLE }

    suspend fun approval(): TranscriptItem.Permission {
      agent.asks()
      await("the approval") { store.get(id)?.state == ThreadState.WAITING && open() != null }
      return open()!!
    }

    private fun open() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().firstOrNull { !it.resolved }
    suspend fun allow(asked: TranscriptItem.Permission) = session.answer(asked.key, "allow", session.revisionOf(asked.key))
  }

  /** A session whose turn "first" runs. With [spoke] the agent wrote its first words of it. */
  private suspend fun running(background: CoroutineScope, canSteer: Boolean = true, spoke: Boolean = true): Fixture {
    val store = ThreadStore()
    val id = store.create(Scratch.newFolder(id = UUID.randomUUID().toString()).toString(), "takes", null, "Runs").id
    val agent = Agent(canSteer)
    val f = Fixture(agent, store, id, ThreadSession(id, store, AgentDefinition("takes", "Taker") { agent }, background, claudeConfig = { Path.of("/nonexistent-j3-test-config") }))
    f.session.heldPollMs = 5
    f.session.submit("first")
    f.await("the turn runs") { agent.prompts.size == 1 }
    if (spoke) {
      agent.say(AgentEvent.MessageChunk("on it"))
      f.await("the first words") { store.transcript(id).any { it is TranscriptItem.AgentMessage } }
    }
    return f
  }

  @Test
  fun `messages and notes of other threads go into the running turn in their order, and the user's stays in the queue`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.session.submit("mine")
      f.fromThread("one")
      f.fromThread("two", note = true)
      f.await("both are with the agent") { f.told.size == 2 }
      assertEquals(listOf(f.words("one"), j3.talk.wrapNote("two")), f.agent.steered.toList())
      assertEquals(listOf("accepted one", "accepted two"), f.told.toList())
      assertEquals(listOf("one" to true, "two" to true), f.rows().map { it.text to it.steer })
      assertEquals(listOf("mine"), f.waiting())
      assertEquals(listOf("first"), f.agent.prompts.toList())
      f.agent.end()
      f.idle()
      assertEquals(listOf("first", "mine"), f.agent.prompts.toList())
    }
  }

  @Test
  fun `while an approval waits a message of a thread waits too, and goes into the same turn after the answer`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      val asked = f.approval()
      f.fromThread("one")
      delay(150)
      assertEquals(emptyList<String>() to listOf("one"), f.agent.steered.toList() to f.waiting())
      f.allow(asked)
      f.await("it is with the agent") { f.told.isNotEmpty() }
      assertEquals(listOf(f.words("one")), f.agent.steered.toList())
      assertEquals(listOf("first"), f.agent.prompts.toList())
    }
  }

  @Test
  fun `an approval that opens while the message is on its way keeps it back, and it still goes into this turn after the answer`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      var asked: TranscriptItem.Permission? = null
      f.session.heldStep = { step ->
        if (step == ThreadSession.HeldStep.TAKEN) {
          f.session.heldStep = null
          asked = f.approval()
        }
      }
      f.fromThread("one")
      f.await("it is back in the queue") { asked != null && f.waiting() == listOf("one") }
      delay(100)
      assertEquals(emptyList<String>(), f.agent.steered.toList())
      f.allow(asked!!)
      f.await("it is with the agent") { f.told.isNotEmpty() }
      assertEquals(listOf(f.words("one")), f.agent.steered.toList())
      assertEquals(listOf("first"), f.agent.prompts.toList())
    }
  }

  @Test
  fun `a turn in which the agent has not begun yet is given nothing, and the message goes once it has`() = withTempHome {
    agentTest { background ->
      val f = running(background, spoke = false)
      f.fromThread("one")
      delay(150)
      assertEquals(emptyList<String>(), f.agent.steered.toList())
      f.agent.say(AgentEvent.MessageChunk("on it"))
      f.await("it is with the agent") { f.told.isNotEmpty() }
      assertEquals(listOf(f.words("one")), f.agent.steered.toList())
    }
  }

  @Test
  fun `after a Stop nothing of a thread goes to the agent`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.approval()
      f.fromThread("one")
      f.session.stop()
      f.idle()
      delay(100)
      assertEquals(emptyList<String>() to listOf("first"), f.agent.steered.toList() to f.agent.prompts.toList())
      assertEquals(listOf("one"), f.waiting())
    }
  }

  @Test
  fun `an agent that takes none into a turn gets it when the turn ends`() = withTempHome {
    agentTest { background ->
      val f = running(background, canSteer = false)
      f.fromThread("one")
      delay(100)
      assertEquals(listOf("one"), f.waiting())
      f.agent.end()
      f.idle()
      assertEquals(emptyList<String>() to listOf("first", f.words("one")), f.agent.steered.toList() to f.agent.prompts.toList())
    }
  }

  @Test
  fun `a steered message that waits for the user's answer says so, and a message of a thread does not`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      val asked = f.approval()
      f.session.steer(Message("mine")).join()
      assertEquals(QueueHold.AFTER_ANSWER, f.session.queue.value.hold)
      f.allow(asked)
      f.await("it is with the agent") { f.waiting().isEmpty() && f.agent.steered.size == 1 }
      f.await("nothing is said") { f.session.queue.value == QueueView() }

      val other = running(background)
      other.approval()
      other.fromThread("one")
      assertEquals(QueueHold.AFTER_TURN, other.session.queue.value.hold)

      // One that takes none into a turn gets it only when the turn ends.
      val none = running(background, canSteer = false)
      none.approval()
      none.session.steer(Message("mine")).join()
      assertTrue(none.waiting() == listOf("mine"))
      assertEquals(QueueHold.AFTER_TURN, none.session.queue.value.hold)
    }
  }
}
