package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.SessionInfo
import j3.agents.SteerOutcome
import j3.agents.ToolStatus
import j3.agents.agentTest
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** A subagent that the agent waits for: its call stays open. */
internal val OPEN_SUBAGENT: List<AgentEvent> = listOf(
  AgentEvent.ToolCallStarted("sub-1", "Task", "think", toolName = "Agent"),
  AgentEvent.ToolCallUpdated("sub-1", ToolStatus.RUNNING, "Check the parser", null, null, toolName = "Agent"),
)

/**
 * An agent whose prompt `first` (or the command `/first`) gives [opening] and stays open, as Claude's adapter holds a prompt while a subagent
 * runs. A test sends more events with [say] and ends the turn with [end]. Each other prompt is answered at once.
 */
internal class HeldAgent(private val canSteer: Boolean, @Volatile var opening: List<AgentEvent>) : AgentConnection {
  private val more = Channel<AgentEvent>(Channel.UNLIMITED)
  val prompts = CopyOnWriteArrayList<String>()
  val steered = CopyOnWriteArrayList<String>()
  val cancels = AtomicInteger()

  /** What the agent answers to a steered message. */
  @Volatile var onSteer: suspend (String) -> SteerOutcome = { SteerOutcome.INJECTED }

  /** Tells the thread that the agent takes no more messages into a turn, as a connection does. */
  @Volatile var takesNoMore: () -> Unit = {}

  override fun steeringEnded(then: () -> Unit) { takesNoMore = then }

  fun say(vararg events: AgentEvent) {
    for (event in events) more.trySend(event)
  }

  fun end(reason: String = "end_turn") = say(AgentEvent.TurnEnded(reason))

  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s-1", emptyList(), null, canSteer = canSteer)
  override fun prompt(text: String): Flow<AgentEvent> = flow {
    prompts += text
    if (text != "first" && text != "/first") {
      emit(AgentEvent.MessageChunk("answer to $text"))
      emit(AgentEvent.TurnEnded("end_turn"))
      return@flow
    }
    for (event in opening) emit(event)
    while (true) {
      val event = more.receive()
      emit(event)
      if (event is AgentEvent.TurnEnded || event is AgentEvent.Failed) break
    }
  }

  override suspend fun steer(message: Message): SteerOutcome {
    steered += message.text
    return onSteer(message.text)
  }
  override suspend fun answerPermission(requestId: String, choiceId: String?) {}
  override suspend fun selectModel(modelId: String) {}
  override suspend fun selectEffort(effortId: String) {}
  override suspend fun selectMode(modeId: String) = true
  override suspend fun cancel() {
    cancels.incrementAndGet()
    end("cancelled")
  }
  override fun close() {
    more.close()
  }
}

/** A turn that subagents hold open: what `Send now` does there (spec of part 39, section 1). */
class ThreadSessionHeldTurnTest {
  internal class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, private val made: List<HeldAgent>) {
    val agent: HeldAgent get() = made.last()
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text to it.steer }
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    fun waiting() = session.queued.value.map { it.text }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try {
        while (!condition()) delay(5)
      }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Waited too long for: $what. Users ${users()}, waiting ${waiting()}, notices ${notices()}", e)
      }
    }

    suspend fun awaitIdle() = await("the session is idle") { !session.busy && store.get(id)?.state == ThreadState.IDLE }
  }

  private val events = CopyOnWriteArrayList<String>()

  /** A session whose turn `first` runs and has read [opening]. */
  private suspend fun held(background: CoroutineScope, opening: List<AgentEvent> = OPEN_SUBAGENT, canSteer: Boolean = true, talk: j3.talk.TalkLink = j3.talk.TalkLink.NONE): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "held", null, "New thread").id
    val made = CopyOnWriteArrayList<HeldAgent>()
    val definition = AgentDefinition("held", "Held") { HeldAgent(canSteer, opening + AgentEvent.MessageChunk("I wait")).also { made += it } }
    val session = ThreadSession(id, store, definition, background, talk = talk, claudeConfig = { Path.of("/nonexistent-j3-test-config") })
    val f = Fixture(store, id, session, made)
    session.submit("first")
    f.await("the turn runs") { store.transcript(id).any { it is TranscriptItem.AgentMessage } }
    return f
  }

  /** A message that waits behind the turn, and writes what is called of it in [events]. */
  private fun Fixture.waits(text: String): String =
    session.submit(Message(text), onAccepted = { events += "accepted $text" }, onDropped = { events += "dropped $text" }, onWaiting = { events += "waiting $text" })!!.message.id

  @Test
  fun `send now while a subagent runs gives the message to the running turn and stops nothing`() = withTempHome {
    agentTest { background ->
      for (opening in listOf(OPEN_SUBAGENT, subagentEvents())) {
        events.clear()
        val f = held(background, opening)
        val id = f.waits("second")
        f.session.sendNow(id).join()
        assertEquals(listOf("second"), f.agent.steered.toList())
        assertEquals(0, f.agent.cancels.get())
        assertEquals(listOf("first" to false, "second" to true), f.users())
        assertEquals(emptyList<String>(), f.waiting())
        assertEquals(ThreadState.WORKING, f.store.get(f.id)?.state)
        assertEquals(listOf("accepted second"), events.toList())
        f.agent.end()
        f.awaitIdle()
        // The agent was prompted once: nothing went out a second time.
        assertEquals(listOf("first"), f.agent.prompts.toList())
        assertEquals(2, f.users().size)
        assertEquals(emptyList<String>(), f.notices())
      }
    }
  }

  @Test
  fun `a new turn stores the agent that got it, also a turn of another thread's message`() = withTempHome {
    agentTest { background ->
      val f = held(background)
      f.session.sendNow(f.waits("second")).join()
      // The turn takes no more: the thread's message goes with the next one, however fast it is offered.
      f.agent.onSteer = { SteerOutcome.NO_RUNNING_TURN }
      f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Tidy routes", "claude", "/tmp", ThreadState.IDLE, null, false), "Which file?", onDropped = {})
      f.agent.end()
      f.await("both are answered") { f.agent.prompts.size == 2 }
      f.awaitIdle()
      val stored = f.store.transcript(f.id).mapNotNull {
        when (it) {
          is TranscriptItem.UserMessage -> it.text to it.agentId
          is TranscriptItem.FromThread -> it.text to it.agentId
          else -> null
        }
      }
      assertEquals(listOf("first" to "held", "second" to "held", "Which file?" to "held"), stored)
    }
  }

  @Test
  fun `a message of another thread that went into the turn before it ended is in the thread once, and starts no turn`() = withTempHome {
    agentTest { background ->
      val f = held(background)
      f.session.sendNow(f.waits("second")).join()
      f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Tidy routes", "claude", "/tmp", ThreadState.IDLE, null, false), "Which file?", onDropped = {})
      f.await("the agent has both") { f.agent.steered.size == 2 }
      f.agent.end()
      f.awaitIdle()
      delay(200)
      assertEquals(listOf("first"), f.agent.prompts.toList())
      assertEquals(listOf("Which file?" to true), f.store.transcript(f.id).filterIsInstance<TranscriptItem.FromThread>().map { it.text to it.steer })
      assertEquals(emptyList<String>(), f.waiting())
    }
  }

  @Test
  fun `send now pressed twice while a subagent runs gives the message once`() = withTempHome {
    agentTest { background ->
      val f = held(background)
      val answer = CompletableDeferred<SteerOutcome>()
      f.agent.onSteer = { answer.await() }
      val id = f.waits("second")
      val one = f.session.sendNow(id)
      f.await("the agent is asked") { f.agent.steered.size == 1 }
      // It left the queue before the agent was asked.
      assertEquals(emptyList<String>(), f.waiting())
      val two = f.session.sendNow(id)
      two.join()
      answer.complete(SteerOutcome.INJECTED)
      one.join()
      assertEquals(listOf("second"), f.agent.steered.toList())
      assertEquals(listOf("first" to false, "second" to true), f.users())
      assertEquals(listOf("accepted second"), events.toList())
      assertEquals(0, f.agent.cancels.get())
    }
  }

  @Test
  fun `a message for a turn that just ended goes first, once, by the ordinary way`() = withTempHome {
    agentTest { background ->
      val f = held(background)
      // The turn ends while the agent is asked, and another message waits before this one.
      f.waits("third")
      val id = f.waits("second")
      f.agent.onSteer = {
        f.agent.end()
        f.await("the turn is over") { f.store.get(f.id)?.state == ThreadState.IDLE }
        SteerOutcome.NO_RUNNING_TURN
      }
      f.session.sendNow(id).join()
      f.await("both are answered") { f.agent.prompts.size == 2 }
      f.awaitIdle()
      assertEquals(listOf("first", "second\n\nthird"), f.agent.prompts.toList())
      assertEquals(listOf("first" to false, "second" to false, "third" to true), f.users())
      assertEquals(listOf("accepted second", "accepted third"), events.toList())
      assertEquals(0, f.agent.cancels.get())
      assertEquals(emptyList<String>(), f.notices())
    }
  }

  @Test
  fun `a message whose turn is over for the agent only waits first in the queue for the end of the turn`() = withTempHome {
    agentTest { background ->
      val f = held(background)
      f.waits("third")
      val id = f.waits("second")
      f.agent.onSteer = { SteerOutcome.NO_RUNNING_TURN }
      f.session.sendNow(id).join()
      assertEquals(listOf("second", "third"), f.waiting())
      assertEquals(listOf("first" to false), f.users())
      assertEquals(0, f.agent.cancels.get())
      f.agent.end()
      f.await("both are answered") { f.agent.prompts.size == 2 }
      f.awaitIdle()
      assertEquals(listOf("first", "second\n\nthird"), f.agent.prompts.toList())
      assertEquals(listOf("accepted second", "accepted third"), events.toList())
    }
  }

  @Test
  fun `a message that the agent may have is written with the warning and is not sent again`() = withTempHome {
    agentTest { background ->
      for (answer in listOf<suspend (String) -> SteerOutcome>({ SteerOutcome.UNKNOWN }, { error("the wire broke") }, { kotlinx.coroutines.awaitCancellation() })) {
        events.clear()
        val f = held(background)
        f.session.steerTimeoutMs = 200
        f.agent.onSteer = answer
        f.session.sendNow(f.waits("second")).join()
        assertEquals(listOf("first" to false, "second" to true), f.users())
        assertEquals(listOf("The agent did not say whether it took the message above. It was not sent again: send it again if the agent does not act on it."), f.notices())
        assertEquals(listOf("accepted second"), events.toList())
        f.agent.end()
        f.awaitIdle()
        assertEquals(listOf("first"), f.agent.prompts.toList())
        assertEquals(emptyList<String>(), f.waiting())
      }
    }
  }

  @Test
  fun `a message that cannot go into the turn waits first in the queue, stops nothing, and says so once`() = withTempHome {
    agentTest { background ->
      for (announced in listOf(false, true)) {
        events.clear()
        val f = held(background, canSteer = announced)
        f.agent.onSteer = { SteerOutcome.UNSUPPORTED }
        f.waits("third")
        val id = f.waits("second")
        f.session.sendNow(id).join()
        f.session.sendNow(id).join()
        assertEquals(listOf("second", "third"), f.waiting())
        assertEquals(0, f.agent.cancels.get())
        assertEquals(listOf("The message waits: sending it now would stop a running subagent. Press Stop to stop the turn."), f.notices())
        assertEquals(emptyList<String>(), events.toList())
        f.agent.end()
        f.await("both are answered") { f.agent.prompts.size == 2 }
        f.awaitIdle()
        assertEquals(listOf("first", "second\n\nthird"), f.agent.prompts.toList())
      }
    }
  }

  private val other = j3.talk.ThreadFacts("other", "Tidy routes", "claude", "/tmp", ThreadState.IDLE, null, false)

  /** A message of the agent of [other], or j3's note about it, that writes what is called of it in [events]. */
  private fun Fixture.fromOther(text: String, note: Boolean = false): String {
    assertEquals(true, session.deliverFromThread(other, text, onDropped = { events += "dropped $text" }, note = note, onAccepted = {
      events += "accepted $text" + if (rows().any { it.text == text }) "" else " before it was written"
    }))
    // Empty when the agent has it already: it can go before this is read.
    return session.queued.value.lastOrNull()?.id.orEmpty()
  }

  private fun Fixture.rows() = store.transcript(id).filterIsInstance<TranscriptItem.FromThread>()
  private fun told(text: String, note: Boolean = false) = if (note) j3.talk.wrapNote(text) else j3.talk.wrapForAgent(other, text, other.title)

  @Test
  fun `a message of another thread's agent is not given to the turn as the user's`() = withTempHome {
    agentTest { background ->
      for (note in listOf(false, true)) {
        events.clear()
        val f = held(background)
        f.session.sendNow(f.fromOther("Which file?", note)).join()
        f.await("the agent has it") { events.isNotEmpty() }
        assertEquals(emptyList<String>(), f.waiting())
        assertEquals(listOf(told("Which file?", note)), f.agent.steered.toList())
        assertEquals(listOf("first" to false), f.users())
        assertEquals(0, f.agent.cancels.get())
        assertEquals(emptyList<String>(), f.notices())
        assertEquals(listOf("accepted Which file?"), events.toList())
      }
    }
  }

  @Test
  fun `send now with no subagent stops the turn as before`() = withTempHome {
    agentTest { background ->
      val ended = OPEN_SUBAGENT + AgentEvent.ToolCallUpdated("sub-1", ToolStatus.DONE, null, "fine", null, toolName = "Agent")
      for (opening in listOf(emptyList(), ended)) {
        events.clear()
        val f = held(background, opening)
        f.session.sendNow(f.waits("second")).join()
        f.await("it is answered") { f.agent.prompts.size == 2 }
        f.awaitIdle()
        assertEquals(1, f.agent.cancels.get())
        assertEquals(emptyList<String>(), f.agent.steered.toList())
        assertEquals(listOf("first" to false, "second" to false), f.users())
        assertEquals(listOf("accepted second"), events.toList())
      }
    }
  }

  @Test
  fun `a stop while the agent is asked keeps the message that it did not take, and it waits for the user`() = withTempHome {
    agentTest { background ->
      val f = held(background)
      val id = f.waits("second")
      f.agent.onSteer = {
        f.session.stop()
        f.await("the turn is over") { f.store.get(f.id)?.state == ThreadState.IDLE }
        SteerOutcome.NO_RUNNING_TURN
      }
      f.session.sendNow(id).join()
      f.awaitIdle()
      delay(100)
      assertEquals(listOf("second"), f.waiting())
      assertEquals(listOf("first"), f.agent.prompts.toList())
      assertEquals(emptyList<String>(), events.toList())
      // The user sends it: once.
      f.session.sendNow(id).join()
      f.awaitIdle()
      assertEquals(listOf("first", "second"), f.agent.prompts.toList())
      assertEquals(listOf("accepted second"), events.toList())
    }
  }

  @Test
  fun `a session that is taken out of use while the agent is asked keeps the message and starts no turn`() = withTempHome {
    agentTest { background ->
      val f = held(background)
      val id = f.waits("second")
      val answer = CompletableDeferred<SteerOutcome>()
      f.agent.onSteer = { answer.await() }
      val sending = f.session.sendNow(id)
      f.await("the agent is asked") { f.agent.steered.size == 1 }
      // It does not wait for the answer.
      assertTrue(f.session.retire(5_000))
      answer.complete(SteerOutcome.NO_RUNNING_TURN)
      sending.join()
      assertEquals(listOf("second"), f.waiting())
      assertEquals(listOf("first"), f.agent.prompts.toList())
    }
  }

  @Test
  fun `the end of the turn, a stop and the agent's answer in the same moment send a message once or keep it`() = withTempHome {
    agentTest { background ->
      repeat(40) { round ->
        events.clear()
        val f = held(background)
        val id = f.waits("second")
        // What an agent with no turn says.
        val over = java.util.concurrent.atomic.AtomicBoolean()
        f.agent.onSteer = { if (over.get()) SteerOutcome.NO_RUNNING_TURN else SteerOutcome.INJECTED }
        val sending = f.session.sendNow(id)
        when (round % 3) {
          0 -> { over.set(true); f.agent.end() }
          1 -> { over.set(true); f.agent.say(AgentEvent.ToolCallUpdated("sub-1", ToolStatus.DONE, null, "fine", null, toolName = "Agent")); f.agent.end() }
          else -> { over.set(true); f.session.stop() }
        }
        sending.join()
        f.awaitIdle()
        delay(20)
        f.awaitIdle()
        val said = f.users().count { it.first == "second" }
        val kept = f.waiting().count { it == "second" }
        assertEquals(1, said + kept, "round $round: ${f.users()}, ${f.waiting()}")
        assertEquals(said, f.agent.prompts.count { it == "second" } + f.users().count { it == "second" to true }, "round $round")
        assertEquals(said, events.count { it == "accepted second" }, "round $round")
        assertTrue(events.none { it.startsWith("dropped") }, "round $round")
      }
    }
  }

  /** The turn is held for j3: the agent has been quiet for the time of the test. */
  private suspend fun heldAndQuiet(background: CoroutineScope, opening: List<AgentEvent> = OPEN_SUBAGENT, quietMs: Long = 50, canSteer: Boolean = true): Fixture =
    held(background, opening, canSteer).also {
      it.session.heldQuietMs = quietMs
      it.session.heldPollMs = 10
    }

  @Test
  fun `a message sent while only a subagent holds the turn goes to the agent at once`() = withTempHome {
    agentTest { background ->
      for (opening in listOf(OPEN_SUBAGENT, subagentEvents())) {
        events.clear()
        val f = heldAndQuiet(background, opening)
        delay(100)
        f.waits("second")
        f.await("the agent has it") { f.users().size == 2 }
        assertEquals(listOf("first" to false, "second" to true), f.users())
        assertEquals(listOf("accepted second"), events.toList())
        assertEquals(emptyList<String>(), f.waiting())
        assertEquals(0, f.agent.cancels.get())
        f.agent.end()
        f.awaitIdle()
        assertEquals(listOf("first"), f.agent.prompts.toList())
        assertEquals(listOf("second"), f.agent.steered.toList())
      }
    }
  }

  @Test
  fun `messages that wait go out in their order, once, when the turn comes to be held`() = withTempHome {
    agentTest { background ->
      val own = AgentEvent.ToolCallStarted("own-1", "make test", "execute", toolName = "Bash")
      val f = heldAndQuiet(background, OPEN_SUBAGENT + own)
      f.waits("second")
      f.waits("third")
      delay(200)
      // The agent has a call of its own open: both wait.
      assertEquals(listOf("second", "third"), f.waiting())
      f.agent.say(AgentEvent.ToolCallUpdated("own-1", ToolStatus.DONE, null, "ok", null))
      f.await("the agent has both") { f.users().size == 3 }
      assertEquals(listOf("second", "third"), f.agent.steered.toList())
      assertEquals(listOf("first" to false, "second" to true, "third" to true), f.users())
      f.agent.end()
      f.awaitIdle()
      assertEquals(listOf("first"), f.agent.prompts.toList())
      assertEquals(listOf("accepted second", "accepted third"), events.toList())
    }
  }

  @Test
  fun `a message waits as before when the turn is not held by a subagent only`() = withTempHome {
    agentTest { background ->
      class Case(val what: String, val opening: List<AgentEvent>, val quietMs: Long = 50, val canSteer: Boolean = true, val text: String = "second")
      val cases = listOf(
        Case("no subagent", emptyList()),
        Case("a call of the agent is open", OPEN_SUBAGENT + AgentEvent.ToolCallStarted("own-1", "make test", "execute", toolName = "Bash")),
        Case("a request waits for the user", OPEN_SUBAGENT + AgentEvent.PermissionAsked("r1", "sub-1", "Run it?", listOf(j3.agents.PermissionChoice("allow", "Allow", true)))),
        Case("a question waits for the user", OPEN_SUBAGENT + AgentEvent.QuestionAsked("q1", null, "Which one?", emptyList())),
        Case("the agent wrote just now", OPEN_SUBAGENT, quietMs = 60_000),
        Case("the agent takes no message into a turn", OPEN_SUBAGENT, canSteer = false),
        Case("a command of the agent's own, which must start a turn", OPEN_SUBAGENT, text = "/compact"),
      )
      for (case in cases) {
        val f = heldAndQuiet(background, case.opening, case.quietMs, case.canSteer)
        delay(80)
        f.waits(case.text)
        delay(200)
        assertEquals(listOf(case.text), f.waiting(), case.what)
        assertEquals(emptyList<String>(), f.agent.steered.toList(), case.what)
        assertEquals(emptyList<String>(), f.notices(), case.what)
      }
    }
  }

  @Test
  fun `the words of the agent start its quiet time again, and the steps of the subagent do not`() = withTempHome {
    agentTest { background ->
      val f = heldAndQuiet(background, quietMs = 400)
      f.waits("second")
      for (n in 1..6) {
        delay(100)
        f.agent.say(AgentEvent.MessageChunk("."))
      }
      assertEquals(listOf("second"), f.waiting())
      for (n in 1..20) {
        if (f.waiting().isEmpty()) break
        delay(50)
        f.agent.say(AgentEvent.ToolCallStarted("step-$n", "ls", "execute", toolName = "Bash", parent = "sub-1"), AgentEvent.ToolCallUpdated("step-$n", ToolStatus.DONE, null, "ok", null))
      }
      assertEquals(emptyList<String>(), f.waiting())
      f.await("the agent has it") { f.users().size == 2 }
    }
  }

  @Test
  fun `after a stop the messages that wait stay`() = withTempHome {
    agentTest { background ->
      val f = heldAndQuiet(background, quietMs = 60_000)
      f.waits("second")
      f.session.stop()
      f.session.heldQuietMs = 1
      f.awaitIdle()
      delay(100)
      assertEquals(listOf("second"), f.waiting())
      assertEquals(emptyList<String>(), f.agent.steered.toList())
      assertEquals(listOf("first"), f.agent.prompts.toList())
    }
  }

  @Test
  fun `a held reply takes a wrapped thread message before the next user message`() = withTempHome {
    agentTest { background ->
      // A subagent that the turn waits for, and one in the background that the session follows.
      for (opening in listOf(OPEN_SUBAGENT, subagentEvents())) {
        events.clear()
        val f = heldAndQuiet(background, opening)
        f.fromOther("Which file?")
        f.waits("second")
        f.await("both delivered while the child still runs") { f.users().size == 2 && f.waiting().isEmpty() }
        assertEquals(listOf(told("Which file?"), "second"), f.agent.steered.toList())
        assertEquals(listOf("first" to false, "second" to true), f.users())
        val row = f.rows().single()
        assertEquals(TranscriptItem.FromThread(row.key, "other", "Tidy routes", "claude", "Which file?", note = false, agentId = "held", steer = true), row)
        assertEquals(listOf("accepted Which file?", "accepted second"), events.toList())
        assertEquals(0, f.agent.cancels.get())
        f.agent.end()
        f.awaitIdle()
        assertEquals(listOf("first"), f.agent.prompts.toList())
        assertEquals(2, f.agent.steered.size)
        assertEquals(1, f.store.transcript(f.id).count { j3.ui.chat.startsTurn(it) }, "it is a part of the turn that it went into")
      }
    }
  }

  @Test
  fun `one message of a thread alone and a note alone go by themselves, also before the quiet time`() = withTempHome {
    agentTest { background ->
      for (note in listOf(false, true)) for (quiet in listOf(50L, 60_000L)) {
        events.clear()
        val f = heldAndQuiet(background, quietMs = quiet)
        f.fromOther("It has ended.", note)
        f.await("it is delivered") { events.isNotEmpty() }
        assertEquals(emptyList<String>(), f.waiting())
        assertEquals(listOf(told("It has ended.", note)), f.agent.steered.toList())
        assertEquals(note, f.rows().single().note)
        assertEquals(listOf("first" to false), f.users())
        assertEquals(listOf("accepted It has ended."), events.toList())
        f.agent.end()
        f.awaitIdle()
        assertEquals(listOf("first"), f.agent.prompts.toList())
        assertEquals(1, f.rows().size)
        assertEquals(1, events.size)
      }
    }
  }

  @Test
  fun `the real end of a turn sends the next message, also while a subagent goes on and the agent takes none into a turn`() = withTempHome {
    agentTest { background ->
      val f = heldAndQuiet(background, subagentEvents(), canSteer = false)
      f.fromOther("Which file?")
      f.waits("second")
      delay(150)
      assertEquals(listOf("Which file?", "second"), f.waiting())
      assertEquals(emptyList<String>(), f.agent.steered.toList())
      f.agent.end()
      f.await("both have their turn") { f.agent.prompts.size == 2 }
      f.awaitIdle()
      assertEquals(listOf("first", told("Which file?") + "\n\nsecond"), f.agent.prompts.toList())
      assertEquals(false, f.rows().single().steer)
      assertEquals(listOf("accepted Which file?", "accepted second"), events.toList())
    }
  }

  @Test
  fun `a message of a thread waits for a request and a question, and for no quiet time, no subagent and no call of the agent`() = withTempHome {
    agentTest { background ->
      class Case(val what: String, val opening: List<AgentEvent>, val quietMs: Long = 50, val text: String = "Which file?", val goes: Boolean = true)
      for (case in listOf(
        Case("no subagent", emptyList()),
        Case("a request waits for the user", OPEN_SUBAGENT + AgentEvent.PermissionAsked("r1", "sub-1", "Run it?", listOf(j3.agents.PermissionChoice("allow", "Allow", true))), goes = false),
        Case("a question waits for the user", OPEN_SUBAGENT + AgentEvent.QuestionAsked("q1", null, "Which one?", emptyList()), goes = false),
        Case("a call of the agent is open", OPEN_SUBAGENT + AgentEvent.ToolCallStarted("own-1", "make test", "execute", toolName = "Bash")),
        Case("the agent wrote just now", OPEN_SUBAGENT, quietMs = 60_000),
        Case("words that read as a command", OPEN_SUBAGENT, text = " \n/compact"),
      )) {
        events.clear()
        val f = heldAndQuiet(background, case.opening, case.quietMs)
        delay(80)
        f.fromOther(case.text)
        // A command in the words of a thread stands in j3's frame: it is none of the agent's own.
        if (case.goes) {
          f.await("it is delivered, ${case.what}") { events.isNotEmpty() }
          assertEquals(listOf(told(case.text)), f.agent.steered.toList(), case.what)
          assertEquals(emptyList<String>(), f.waiting(), case.what)
          continue
        }
        delay(150)
        assertEquals(listOf(case.text), f.waiting(), case.what)
        assertEquals(emptyList<String>(), f.agent.steered.toList(), case.what)
        assertEquals(emptyList<String>(), events.toList(), case.what)
        assertTrue(f.store.transcript(f.id).none { (it is TranscriptItem.Permission && it.resolved) || (it is TranscriptItem.Question && it.resolved) }, case.what)
      }
    }
  }

  @Test
  fun `a stop or a question of the agent before the claim keeps the message, once, at the head`() = withTempHome {
    agentTest { background ->
      val question = AgentEvent.QuestionAsked("q1", null, "Which one?", emptyList())
      for (what in listOf("stop", "question")) {
        events.clear()
        val f = held(background)
        f.session.heldPollMs = 10
        f.session.heldStep = {
          if (it == ThreadSession.HeldStep.TAKEN) {
            f.session.heldStep = null
            f.session.heldQuietMs = 60_000
            if (what == "stop") f.session.stop()
            else {
              f.agent.say(question)
              f.await("the event is read") { f.store.transcript(f.id).any { item -> item is TranscriptItem.Question } }
            }
          }
        }
        val id = f.fromOther("Which file?")
        f.waits("second")
        f.session.heldQuietMs = 50
        f.await("the turn was looked at") { f.session.heldStep == null }
        delay(150)
        assertEquals(listOf("Which file?", "second"), f.waiting(), "$what")
        assertEquals(id, f.session.queued.value.first().id)
        assertEquals(emptyList<String>(), f.agent.steered.toList(), "$what")
        assertEquals(emptyList<TranscriptItem.FromThread>(), f.rows(), "$what")
        assertEquals(emptyList<String>(), events.toList(), "$what")
      }
    }
  }

  @Test
  fun `a thread message that the agent may have is written with the warning, told once, and not sent again, and none goes beside it`() = withTempHome {
    agentTest { background ->
      val f = heldAndQuiet(background)
      val answer = CompletableDeferred<SteerOutcome>()
      f.agent.onSteer = { if (f.agent.steered.size == 1) answer.await() else SteerOutcome.INJECTED }
      f.fromOther("Which file?")
      f.waits("second")
      f.await("the agent is asked") { f.agent.steered.size == 1 }
      delay(150)
      assertEquals(1, f.agent.steered.size, "the next waits for the answer")
      assertEquals(emptyList<String>(), events.toList())
      answer.complete(SteerOutcome.UNKNOWN)
      f.await("the next goes") { f.waiting().isEmpty() && f.users().size == 2 }
      assertEquals(1, f.rows().size)
      assertEquals(listOf("The agent did not say whether it took the message above. j3 did not send it again."), f.notices())
      assertEquals(listOf("accepted Which file?", "accepted second"), events.toList())
      f.agent.end()
      f.awaitIdle()
      assertEquals(listOf("first"), f.agent.prompts.toList())
    }
  }

  @Test
  fun `Codex on 2124353e84ff - a message that comes back after its thread was deleted is told to its sender, once`() = withTempHome {
    agentTest { background ->
      val f = heldAndQuiet(background)
      val answer = CompletableDeferred<SteerOutcome>()
      f.agent.onSteer = { answer.await() }
      f.fromOther("Which file?")
      f.await("the agent is asked") { f.agent.steered.size == 1 }
      assertTrue(f.session.retire(5_000))
      f.session.dropMessagesOfThreads()
      assertEquals(emptyList<String>(), events.toList())
      answer.complete(SteerOutcome.NO_RUNNING_TURN)
      f.await("its sender is told") { events.isNotEmpty() }
      delay(50)
      assertEquals(listOf("dropped Which file?"), events.toList())
      assertEquals(emptyList<String>(), f.waiting())
    }
  }

  @Test
  fun `once the agent takes no more messages into a turn they wait for its end, and nobody asks it again`() = withTempHome {
    agentTest { background ->
      events.clear()
      val f = heldAndQuiet(background)
      f.agent.onSteer = {
        f.agent.takesNoMore()
        SteerOutcome.NO_RUNNING_TURN
      }
      assertEquals(true, f.session.canSteer.value)
      f.fromOther("Which file?")
      f.await("the agent is asked") { f.agent.steered.isNotEmpty() }
      f.await("the thread knows") { !f.session.canSteer.value }
      f.fromOther("And which line?")
      delay(150)
      assertEquals(1, f.agent.steered.size)
      assertEquals(listOf("Which file?", "And which line?"), f.waiting())
      f.agent.end()
      f.await("they have their turn") { f.agent.prompts.size == 2 }
      f.awaitIdle()
      assertEquals(1, f.agent.steered.size)
      assertEquals(listOf("accepted Which file?", "accepted And which line?"), events.toList())
    }
  }

  @Test
  fun `Codex on 2124353e84ff - a message that comes back from a turn says so to its sender`() = withTempHome {
    agentTest { background ->
      val f = heldAndQuiet(background)
      f.agent.onSteer = { SteerOutcome.UNSUPPORTED }
      val held = AtomicInteger()
      f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Tidy routes", "claude", "/tmp", ThreadState.IDLE, null, false), "Which file?", onDropped = {}, onHeld = { held.incrementAndGet() })
      f.await("it is back") { f.agent.steered.size == 1 && f.waiting().size == 1 }
      f.await("its sender knows") { held.get() == 1 }
      f.agent.end()
      f.awaitIdle()
      assertEquals(1, held.get())
    }
  }

  @Test
  fun `a thread message that the agent refused goes once at the end of the turn, with one acknowledgement`() = withTempHome {
    agentTest { background ->
      for (answer in listOf(SteerOutcome.NO_RUNNING_TURN, SteerOutcome.UNSUPPORTED)) {
        events.clear()
        val f = heldAndQuiet(background)
        f.agent.onSteer = { answer }
        f.fromOther("Which file?")
        f.waits("second")
        f.await("the agent is asked") { f.agent.steered.isNotEmpty() }
        delay(150)
        assertEquals(1, f.agent.steered.size)
        assertEquals(listOf("Which file?", "second"), f.waiting())
        f.agent.end()
        f.await("both have their turn") { f.agent.prompts.size == 2 }
        f.awaitIdle()
        assertEquals(listOf("first", told("Which file?") + "\n\nsecond"), f.agent.prompts.toList())
        assertEquals(1, f.rows().size)
        assertEquals(listOf("accepted Which file?", "accepted second"), events.toList())
      }
    }
  }

  @Test
  fun `a message that the agent did not take is asked once, and goes at the end of the turn`() = withTempHome {
    agentTest { background ->
      for (answer in listOf(SteerOutcome.NO_RUNNING_TURN, SteerOutcome.UNSUPPORTED)) {
        events.clear()
        val f = heldAndQuiet(background)
        f.agent.onSteer = { answer }
        f.waits("second")
        f.waits("third")
        f.await("the agent is asked") { f.agent.steered.isNotEmpty() }
        delay(200)
        assertEquals(listOf("second"), f.agent.steered.toList())
        assertEquals(listOf("second", "third"), f.waiting())
        // Nobody pressed Send now: nothing is said about it.
        assertEquals(emptyList<String>(), f.notices())
        f.agent.end()
        f.await("both are answered") { f.agent.prompts.size == 2 }
        f.awaitIdle()
        assertEquals(listOf("first", "second\n\nthird"), f.agent.prompts.toList())
        assertEquals(listOf("accepted second", "accepted third"), events.toList())
      }
    }
  }

  @Test
  fun `the queue says that the agent takes no message before the end of the turn, only while subagents hold it and nothing else does`() = withTempHome {
    agentTest { background ->
      // An agent that takes none into a turn, and one that answers that it cannot.
      for (canSteer in listOf(false, true)) {
        val f = held(background, canSteer = canSteer)
        f.agent.onSteer = { SteerOutcome.UNSUPPORTED }
        fun hold() = f.session.queue.value.hold
        f.session.heldPollMs = 5
        f.waits("second")
        f.waits("third")
        // The agent spoke a moment ago: nobody knows yet that only the subagent holds the turn.
        delay(50)
        assertEquals(null, hold().takeIf { it == QueueHold.AGENT_TAKES_NONE })
        f.session.heldQuietMs = 0
        f.await("it is said") { hold() == QueueHold.AGENT_TAKES_NONE }
        assertEquals(listOf("second", "third"), f.session.queue.value.messages.map { it.text })
        assertEquals(if (canSteer) listOf("second") else emptyList(), f.agent.steered.toList())
        // A word of the agent: the turn is not held by the subagent alone.
        f.session.heldQuietMs = 60_000
        f.agent.say(AgentEvent.MessageChunk(" and work"))
        f.await("it is taken back") { hold() != QueueHold.AGENT_TAKES_NONE }
        f.session.heldQuietMs = 0
        f.await("it is said again") { hold() == QueueHold.AGENT_TAKES_NONE }
        // A Stop is the better reason.
        f.session.stop()
        f.await("the stop holds them") { hold() != QueueHold.AGENT_TAKES_NONE }
        f.awaitIdle()
        delay(30)
        assertTrue(hold() != QueueHold.AGENT_TAKES_NONE)
        assertEquals(listOf("second", "third"), f.waiting())
      }
    }
  }

  @Test
  fun `the end of the turn sends what the agent did not take, once and in order, with its subagent still there, and the reason is gone`() = withTempHome {
    agentTest { background ->
      val f = held(background, canSteer = false)
      f.session.heldPollMs = 5
      f.session.heldQuietMs = 0
      f.waits("second")
      f.waits("third")
      f.await("it is said") { f.session.queue.value.hold == QueueHold.AGENT_TAKES_NONE }
      f.agent.end()
      f.await("all are answered") { f.agent.prompts.size == 2 }
      f.awaitIdle()
      assertEquals(listOf("first", "second\n\nthird"), f.agent.prompts.toList())
      assertEquals(QueueView(), f.session.queue.value)
    }
  }

  @Test
  fun `a message goes once when the subagent ends or the agent speaks in the moment it is given`() = withTempHome {
    agentTest { background ->
      repeat(30) { round ->
        events.clear()
        val f = heldAndQuiet(background, quietMs = 20)
        val over = java.util.concurrent.atomic.AtomicBoolean()
        f.agent.onSteer = { if (over.get()) SteerOutcome.NO_RUNNING_TURN else SteerOutcome.INJECTED }
        f.waits("second")
        delay(10L + round % 20)
        if (round % 2 == 0) {
          f.agent.say(AgentEvent.ToolCallUpdated("sub-1", ToolStatus.DONE, null, "fine", null, toolName = "Agent"), AgentEvent.MessageChunk("it ended"))
          over.set(true)
          f.agent.end()
        }
        else f.agent.say(AgentEvent.MessageChunk("a word"))
        f.await("the message went") { events.isNotEmpty() }
        over.set(true)
        f.agent.end()
        f.awaitIdle()
        assertEquals(1, f.users().count { it.first == "second" }, "round $round: ${f.users()}")
        assertEquals(1, f.agent.prompts.count { it == "second" } + f.users().count { it == "second" to true }, "round $round")
        assertEquals(listOf("accepted second"), events.toList(), "round $round")
      }
    }
  }

  @Test
  fun `the user's stop asks first while a subagent runs, and stops the turn only after a yes`() = withTempHome {
    agentTest { background ->
      val cases = listOf(OPEN_SUBAGENT to "This also stops 1 subagent: Check the parser.", subagentEvents() to "This also stops 1 subagent: Wait and say ok.",
                         OPEN_SUBAGENT + subagentEvents() to "This also stops 2 subagents.")
      for ((opening, question) in cases) {
        val f = held(background, opening)
        val asked = ArrayList<String>()
        f.session.stopAsUser { asked += it; false }
        assertEquals(listOf(question), asked)
        assertEquals(0, f.agent.cancels.get())
        assertEquals(ThreadState.WORKING, f.store.get(f.id)?.state)
        f.session.stopAsUser { asked += it; true }
        assertEquals(2, asked.size)
        f.awaitIdle()
        assertEquals(1, f.agent.cancels.get())
      }
    }
  }

  @Test
  fun `a Stop that the user confirmed holds the messages of other threads, and one for a turn that is over does not`() = withTempHome {
    agentTest { background ->
      fun Fixture.fromOther() = session.receiveFromThread(j3.talk.ThreadFacts("a", "Thread a", "Fake", "", ThreadState.IDLE, null, false), "words of a", onDropped = {})!!.id!!
      val f = held(background)
      f.session.stopAsUser { true }
      f.awaitIdle()
      val id = f.fromOther()
      delay(200)
      assertEquals(1, f.agent.prompts.size)
      assertEquals(j3.talk.Standing.Held(true), f.session.standing(id))

      val g = held(background)
      g.session.stopAsUser {
        g.agent.end()
        g.awaitIdle()
        true
      }
      assertEquals(false, g.store.get(g.id)?.userStopped)
      g.fromOther()
      g.await("it goes") { g.agent.prompts.size == 2 }
    }
  }

  private fun Fixture.received(text: String) =
    session.receiveFromThread(j3.talk.ThreadFacts("a", "Thread a", "Fake", "", ThreadState.IDLE, null, false), text, onDropped = {})!!.id!!

  @Test
  fun `the answer to a steer from before the Stop does not end the Stop, and a word after it does`() = withTempHome {
    agentTest { background ->
      for (outcome in listOf(SteerOutcome.INJECTED, SteerOutcome.UNKNOWN)) {
        val f = held(background)
        val answer = kotlinx.coroutines.CompletableDeferred<Unit>()
        f.agent.onSteer = { answer.await(); outcome }
        val steer = f.session.steer(Message("older"))
        f.await("the agent has it") { f.agent.steered.isNotEmpty() }
        f.session.stopAsUser { true }
        answer.complete(Unit)
        steer.join()
        f.awaitIdle()
        assertEquals(true, f.store.get(f.id)?.userStopped, "$outcome")
        val id = f.received("words of a")
        delay(200)
        assertEquals(1, f.agent.prompts.size, "$outcome")
        assertEquals(j3.talk.Standing.Held(true), f.session.standing(id))
        f.session.submit("younger")
        f.await("both go") { f.agent.prompts.any { "words of a" in it } }
        assertEquals(false, f.store.get(f.id)?.userStopped)
        f.awaitIdle()
      }
    }
  }

  @Test
  fun `a Stop that is taken back, as its turn ended, holds nothing - not in the queue, not on disk`() = withTempHome {
    agentTest { background ->
      var atStop: () -> Unit = {}
      val f = held(background, canSteer = false, talk = object : j3.talk.TalkLink { override fun stopped(threadId: String) = atStop() })
      f.received("words of a")
      fun onDisk() = j3.threads.ThreadWaitingMessages.read(f.store, f.id).map { it.held }
      // Between the note and the mark of the Stop the turn ends by itself, and the message is kept as held.
      atStop = {
        f.agent.end()
        val until = System.nanoTime() + 10_000_000_000
        while ((f.session.busy || onDisk() != listOf(true)) && System.nanoTime() < until) Thread.sleep(5)
        assertEquals(listOf(true), onDisk())
      }
      f.session.stopAsUser { true }
      f.await("it goes") { f.agent.prompts.any { "words of a" in it } }
      f.awaitIdle()
      assertEquals(false, f.store.get(f.id)?.userStopped)
      f.await("nothing is kept") { onDisk().isEmpty() }
    }
  }

  /** The disk takes no change of the thread's record while [body] runs, or until what it gets is called. */
  private suspend fun Fixture.diskRefuses(body: suspend (Fixture.() -> Unit) -> Unit) {
    val folder = store.notesFile(id).parent
    val rights = java.nio.file.Files.getPosixFilePermissions(folder)
    fun takesAgain() { java.nio.file.Files.setPosixFilePermissions(folder, rights) }
    java.nio.file.Files.setPosixFilePermissions(folder, java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"))
    try { body { takesAgain() } } finally { takesAgain() }
  }

  @Test
  fun `a Stop that the disk does not note stops the turn all the same, and a word of the user after it lets all go`() = withTempHome {
    agentTest { background ->
      var atStop: () -> Unit = {}
      val f = held(background, canSteer = false, talk = object : j3.talk.TalkLink { override fun stopped(threadId: String) = atStop() })
      f.diskRefuses { takesAgain ->
        atStop = { f.takesAgain() }
        f.session.stopAsUser { true }
      }
      f.awaitIdle()
      assertEquals(1, f.agent.cancels.get())
      assertEquals(true, f.store.get(f.id)?.userStopped)
      f.received("words of a")
      delay(200)
      assertEquals(1, f.agent.prompts.size)
      f.session.submit("younger")
      f.await("both go") { f.agent.prompts.any { "words of a" in it } }
      assertEquals(false, f.store.get(f.id)?.userStopped)
      f.awaitIdle()
    }
  }

  @Test
  fun `a Stop is taken back also when the disk does not note that`() = withTempHome {
    agentTest { background ->
      var atStop: () -> Unit = {}
      val f = held(background, canSteer = false, talk = object : j3.talk.TalkLink { override fun stopped(threadId: String) = atStop() })
      val folder = f.store.notesFile(f.id).parent
      val rights = java.nio.file.Files.getPosixFilePermissions(folder)
      atStop = {
        f.agent.end()
        val until = System.nanoTime() + 10_000_000_000
        while (f.session.busy && System.nanoTime() < until) Thread.sleep(5)
        java.nio.file.Files.setPosixFilePermissions(folder, java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"))
      }
      try { f.session.stopAsUser { true } }
      finally { java.nio.file.Files.setPosixFilePermissions(folder, rights) }
      assertEquals(0, f.agent.cancels.get())
      assertEquals(false, f.store.get(f.id)?.userStopped)
      f.received("words of a")
      f.await("it goes") { f.agent.prompts.any { "words of a" in it } }
      f.awaitIdle()
    }
  }

  @Test
  fun `a word of the user counts also when the disk does not note it`() = withTempHome {
    agentTest { background ->
      val f = held(background)
      f.store.note(f.id) { it.copy(autoContinueCount = 1) }
      f.diskRefuses {
        f.session.steer(Message("mine")).join()
        assertEquals(listOf("mine"), f.agent.steered.toList())
        f.await("it counts") { f.store.get(f.id)?.autoContinueCount == 0 }
      }
      f.agent.end()
      f.awaitIdle()
    }
  }

  @Test
  fun `the user's stop asks nothing with no subagent`() = withTempHome {
    agentTest { background ->
      val f = held(background, emptyList())
      f.session.stopAsUser { error("nothing is asked") }
      f.awaitIdle()
      assertEquals(1, f.agent.cancels.get())
      // With no turn it does nothing.
      f.session.stopAsUser { error("nothing is asked") }
    }
  }

  @Test
  fun `a yes stops the turn that still runs, also when its subagent ended, and never a later turn`() = withTempHome {
    agentTest { background ->
      val f = held(background)
      f.session.stopAsUser {
        f.agent.say(AgentEvent.ToolCallUpdated("sub-1", ToolStatus.DONE, null, "fine", null, toolName = "Agent"))
        f.await("the subagent is over") { f.store.transcript(f.id).any { it is TranscriptItem.ToolCall && it.status == ToolStatus.DONE } }
        // A second press while the question is open asks nothing more, and stops nothing.
        f.session.stopAsUser { error("asked twice") }
        assertEquals(0, f.agent.cancels.get())
        true
      }
      f.awaitIdle()
      assertEquals(1, f.agent.cancels.get())

      val g = held(background)
      g.session.stopAsUser {
        g.agent.end()
        g.awaitIdle()
        g.session.submit("first")
        g.await("the next turn runs") { g.agent.prompts.size == 2 && g.store.transcript(g.id).count { it is TranscriptItem.AgentMessage } == 2 }
        true
      }
      assertEquals(0, g.agent.cancels.get())
      assertEquals(ThreadState.WORKING, g.store.get(g.id)?.state)
      assertEquals(emptyList<String>(), g.notices())
    }
  }

  @Test
  fun `Codex on e10390e6366e - a stop after a message left the queue keeps the message from the agent`() = withTempHome {
    agentTest { background ->
      for (pressed in listOf(false, true)) {
        events.clear()
        val f = if (pressed) held(background) else heldAndQuiet(background)
        f.session.heldStep = { if (it == ThreadSession.HeldStep.TAKEN) f.session.stop() }
        val id = f.waits("second")
        if (pressed) f.session.sendNow(id).join()
        f.await("the turn is stopped") { f.agent.cancels.get() > 0 }
        f.awaitIdle()
        assertEquals(listOf("second"), f.waiting(), "pressed $pressed")
        assertEquals(emptyList<String>(), f.agent.steered.toList(), "pressed $pressed")
        assertEquals(listOf("first"), f.agent.prompts.toList())
        assertEquals(emptyList<String>(), events.toList())
      }
    }
  }

  @Test
  fun `Codex on e10390e6366e - a word or a question of the agent after the look keeps the message in the queue`() = withTempHome {
    agentTest { background ->
      val question = AgentEvent.QuestionAsked("q1", null, "Which one?", emptyList())
      for (event in listOf(AgentEvent.MessageChunk("one more word"), question)) {
        val f = held(background)
        f.session.heldPollMs = 10
        f.session.heldStep = {
          if (it == ThreadSession.HeldStep.JUDGED) {
            f.session.heldStep = null
            f.session.heldQuietMs = 60_000
            f.agent.say(event)
            f.await("the event is read") {
              f.store.transcript(f.id).any { item -> item is TranscriptItem.Question || (item is TranscriptItem.AgentMessage && "more" in item.text) }
            }
          }
        }
        delay(80)
        f.session.heldQuietMs = 50
        f.waits("second")
        f.await("the turn was looked at") { f.session.heldStep == null }
        delay(150)
        assertEquals(listOf("second"), f.waiting())
        assertEquals(emptyList<String>(), f.agent.steered.toList())
      }
    }
  }

  @Test
  fun `Codex on part 39 - send now that looked at one turn does not stop the subagent of the next`() = withTempHome {
    agentTest { background ->
      val f = held(background, emptyList())
      f.agent.opening = OPEN_SUBAGENT
      // A command goes alone: the other one still waits in its turn.
      f.waits("/first")
      val id = f.waits("second")
      f.session.heldStep = { step ->
        if (step == ThreadSession.HeldStep.LOOKED) {
          f.session.heldStep = null
          f.agent.end()
          f.await("the next turn has a subagent") { f.store.transcript(f.id).any { it is TranscriptItem.ToolCall && it.toolName == "Agent" && it.status == ToolStatus.RUNNING } }
        }
      }
      f.session.sendNow(id).join()
      assertEquals(0, f.agent.cancels.get())
      assertEquals(listOf("first" to false, "/first" to false, "second" to true), f.users())
    }
  }
}
