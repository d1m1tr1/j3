package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.SessionInfo
import j3.agents.SteerOutcome
import j3.agents.agentTest
import j3.talk.ThreadFacts
import j3.talk.waitRowWords
import j3.threads.AUTO_CONTINUE_LIMIT
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.Scratch
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.scheduleDurableMessage
import j3.threads.showsContinueStrip
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** One counter for a thread: so many turns in a row go without a word of the user, whatever woke it, and then `Continue` is offered (#120). */
class TurnsWithoutUserTest {
  /** Its turn "hold" stays open until [go]; every other one ends at once. */
  private class Agent(private val canSteer: Boolean) : AgentConnection {
    val prompts = CopyOnWriteArrayList<String>()
    val steered = CopyOnWriteArrayList<String>()
    val go = CompletableDeferred<Unit>()

    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null, canSteer = canSteer)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      prompts += text
      emit(AgentEvent.MessageChunk("on it"))
      if (text == "hold") go.await()
      emit(AgentEvent.TurnEnded("end_turn"))
    }
    override suspend fun steer(message: Message): SteerOutcome {
      steered += message.text
      return SteerOutcome.INJECTED
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() { go.complete(Unit) }
    override fun close() { go.complete(Unit) }
  }

  private class Fixture(val agent: Agent, val store: ThreadStore, val id: String, val session: ThreadSession) {
    val thread get() = store.get(id)!!
    fun count() = thread.autoContinueCount
    fun counted(turns: Int) { store.update(id) { it.copy(autoContinueCount = turns) } }
    fun fromThread(text: String) {
      assertTrue(session.deliverFromThread(ThreadFacts("other", "Tidy routes", "Codex", "/tmp", ThreadState.IDLE, null, false), text, onDropped = {}) != null)
    }
    fun ends(n: Int) { store.update(id) { scheduleDurableMessage(it, DurableMessage("wait-$n", "wait $n is over", DurableKind.AUTO_CONTINUATION, createdAt = n.toLong())).thread } }
    fun waiting() = session.queued.value.map { it.text }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Prompts ${agent.prompts}, waiting ${waiting()}, count ${count()}", e) }
    }
    suspend fun idle() = await("the session is idle") { !session.busy && thread.state == ThreadState.IDLE }
    suspend fun prompts(n: Int) { await("$n turns") { agent.prompts.size == n }; idle() }
  }

  private fun fixture(background: CoroutineScope, canSteer: Boolean = false): Fixture {
    val store = ThreadStore()
    val id = store.create(Scratch.newFolder(id = UUID.randomUUID().toString()).toString(), "counts", null, "Counts").id
    val agent = Agent(canSteer)
    return Fixture(agent, store, id, ThreadSession(id, store, AgentDefinition("counts", "Counter") { agent }, background, claudeConfig = { Path.of("/nonexistent-j3-test-config") }))
  }

  private fun run(canSteer: Boolean = false, body: suspend Fixture.() -> Unit) = withTempHome {
    agentTest { background -> fixture(background, canSteer).let { it.session.heldPollMs = 5; it.body() } }
  }

  @Test
  fun `a turn that another thread or j3 starts counts, one of the user begins anew, and the one after the last waits for Continue`() = run {
    assertEquals(10, AUTO_CONTINUE_LIMIT)
    fromThread("one"); prompts(1)
    assertEquals(1, count())
    ends(1); session.drainDurableMessages(); prompts(2)
    assertEquals(2, count())
    session.submit("mine"); prompts(3)
    assertEquals(0, count())
    counted(9)
    fromThread("the tenth"); prompts(4)
    assertEquals(10, count())
    assertFalse(showsContinueStrip(thread), "nothing waits")
    fromThread("held"); fromThread("held too")
    delay(150)
    assertEquals(4 to listOf("held", "held too"), agent.prompts.size to waiting())
    assertTrue(showsContinueStrip(thread))
    assertEquals("Message of another thread · press Continue", waitRowWords(thread))
    assertTrue(session.continueFromHold())
    prompts(5)
    assertTrue("> held\n" in agent.prompts[4] && "> held too" in agent.prompts[4], agent.prompts[4])
    assertEquals(1, count())
    assertFalse(showsContinueStrip(thread))
  }

  @Test
  fun `a turn of several messages counts once, and one with a word of the user not at all`() = run {
    session.submit("hold")
    await("it runs") { agent.prompts.size == 1 }
    for (n in 1..3) fromThread("m$n")
    agent.go.complete(Unit)
    prompts(2)
    assertEquals(1, count())
  }

  @Test
  fun `with the last turn over, what waited behind it waits for Continue`() = run {
    counted(9)
    session.submit("hold")
    await("it runs") { agent.prompts.size == 1 }
    counted(10)
    fromThread("one")
    agent.go.complete(Unit)
    prompts(1)
    await("Continue is offered") { showsContinueStrip(thread) }
    assertEquals(listOf("one"), waiting())
  }

  @Test
  fun `a word of the user lets the held go on after it`() = run {
    counted(10)
    fromThread("held")
    assertTrue(showsContinueStrip(thread))
    session.submit("mine")
    prompts(2)
    assertEquals("mine", agent.prompts[0])
    assertTrue("> held" in agent.prompts[1])
    assertEquals(1, count())
    assertFalse(showsContinueStrip(thread))
  }

  @Test
  fun `Send now is the user's word for a held message, and a held one that is removed offers no Continue`() = run {
    counted(10)
    fromThread("held")
    session.sendNow(session.queued.value.single().id).join()
    prompts(1)
    assertFalse(showsContinueStrip(thread))
    counted(10)
    fromThread("held again")
    assertTrue(showsContinueStrip(thread))
    session.removeQueued(session.queued.value.single().id)
    assertFalse(showsContinueStrip(thread))
  }

  @Test
  fun `Continue lets go what j3 has to tell and the messages of threads`() = run {
    counted(10)
    ends(1)
    fromThread("held")
    session.drainDurableMessages()
    delay(100)
    assertEquals(0, agent.prompts.size)
    assertTrue(session.continueFromHold())
    await("both went") { agent.prompts.any { "wait 1 is over" in it } && agent.prompts.any { "> held" in it } }
    idle()
    assertFalse(showsContinueStrip(thread))
    assertEquals(emptyList<String>(), waiting())
  }

  @Test
  fun `what ends while the thread works goes in one turn, and each only once`() = run {
    session.submit("hold")
    await("it runs") { agent.prompts.size == 1 }
    for (n in 1..5) ends(n)
    session.drainDurableMessages()
    agent.go.complete(Unit)
    prompts(2)
    for (n in 1..5) assertEquals(1, Regex("wait $n is over").findAll(agent.prompts[1]).count(), agent.prompts[1])
    assertEquals(1, count())
  }

  @Test
  fun `what goes into a running turn starts none and is not counted`() = run(canSteer = true) {
    session.submit("hold")
    await("it runs") { store.transcript(id).any { it is TranscriptItem.AgentMessage } }
    fromThread("one")
    ends(1); session.drainDurableMessages()
    await("both are in") { agent.steered.size == 2 }
    agent.go.complete(Unit)
    idle()
    assertEquals(0, count())
  }

  @Test
  fun `a turn that the agent starts by itself counts`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp")
      try {
        f.session.send("go")
        assertEquals(0, f.store.get(f.id)!!.autoContinueCount)
        val own = f.agent().wake()
        own.send(AgentEvent.MessageChunk("by itself"))
        own.finish()
        f.await("it is counted") { f.store.get(f.id)!!.autoContinueCount == 1 }
      }
      finally { f.session.close() }
    }
  }
}
