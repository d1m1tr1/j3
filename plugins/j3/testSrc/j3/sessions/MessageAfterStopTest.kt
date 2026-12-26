package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.talk.Standing
import j3.talk.ThreadFacts
import j3.threads.Scratch
import j3.threads.StartedBy
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** After the user's Stop a new message of another thread waits for the user. The thread that stopped the one it started can go on with it (#120). */
class MessageAfterStopTest {
  /** Its turn "hold" ends with a cancel, and not before [mayEnd]. */
  private class Agent : AgentConnection {
    val prompts = CopyOnWriteArrayList<String>()
    @Volatile var cancelled = CompletableDeferred<Unit>()
    val mayEnd = CompletableDeferred<Unit>()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      prompts += text
      emit(AgentEvent.MessageChunk("on it"))
      if (text == "hold") {
        cancelled.await()
        mayEnd.await()
        emit(AgentEvent.TurnEnded("cancelled"))
      }
      else emit(AgentEvent.TurnEnded("end_turn"))
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectMode(modeId: String): Boolean = true
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun cancel() { cancelled.complete(Unit) }
    override fun close() { cancelled.complete(Unit); mayEnd.complete(Unit) }
  }

  private class Fixture(val agent: Agent, val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun from(sender: String, text: String) = session.receiveFromThread(ThreadFacts(sender, "Thread $sender", "Fake", "", ThreadState.IDLE, null, false), text, onDropped = {})!!.id!!
    suspend fun until(what: String, condition: () -> Boolean) = try { withTimeout(10_000) { while (!condition()) delay(5) } }
    catch (_: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("not so in time: $what. ${agent.prompts}, ${session.queued.value.map { it.text }}") }
    suspend fun running() { session.submit(Message("hold")); until("it runs") { agent.prompts.size == 1 && session.canStopRunningTurn } }
    suspend fun idle() = until("idle") { !session.busy && store.get(id)?.state == ThreadState.IDLE }
    suspend fun nothingGoes(count: Int) { delay(200); assertEquals(count, agent.prompts.size, agent.prompts.toString()) }
  }

  private fun run(ends: Boolean = true, body: suspend Fixture.() -> Unit) = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create(Scratch.newFolder(id = java.util.UUID.randomUUID().toString()).toString(), "fake", null, "New thread").id
      store.update(id) { it.copy(startedBy = StartedBy("starter", "Starter")) }
      val agent = Agent().also { if (ends) it.mayEnd.complete(Unit) }
      Fixture(agent, store, id, ThreadSession(id, store, AgentDefinition("fake", "Fake") { agent }, background)).body()
    }
  }

  @Test
  fun `after the user's Stop a new message of a thread waits, also of the one that started it, and goes after the user's message`() = run {
    running()
    session.stop()
    idle()
    val one = from("a", "words of a")
    val two = from("starter", "words of the starter")
    nothingGoes(1)
    assertEquals(Standing.Held(true) to Standing.Held(true), session.standing(one) to session.standing(two))
    assertEquals(QueueHold.STOPPED, session.queueNow().hold)
    session.submit(Message("go on"))
    until("they go") { agent.prompts.any { "words of a" in it } && agent.prompts.any { "words of the starter" in it } }
    idle()
    from("a", "later")
    until("the next starts a turn again") { agent.prompts.any { "later" in it } }
  }

  @Test
  fun `the line over the queue names the Stop no more when the user went on`() = run {
    running()
    session.stop()
    idle()
    from("a", "words of a")
    assertEquals(QueueHold.STOPPED, session.queue.value.hold)
    agent.cancelled = CompletableDeferred()
    session.submit(Message("hold"))
    until("the agent has the user's message") { agent.prompts.size == 2 && store.get(id)?.userStopped == false }
    until("the line is the ordinary one") { session.queue.value.hold == QueueHold.AFTER_TURN }
    assertEquals(listOf("words of a"), session.queued.value.map { it.text })
  }

  @Test
  fun `Send now is the user's word for it`() = run {
    running()
    session.stop()
    idle()
    val one = from("a", "words of a")
    nothingGoes(1)
    session.sendNow(one).join()
    until("it goes") { agent.prompts.any { "words of a" in it } }
    idle()
    from("a", "later")
    until("the next starts a turn") { agent.prompts.any { "later" in it } }
  }

  @Test
  fun `a restart does not forget the Stop`() = run {
    running()
    session.stop()
    idle()
    session.close()
    store.flushAll()
    agentTest { background ->
      val agent = Agent()
      val again = ThreadStore()
      val after = Fixture(agent, again, id, ThreadSession(id, again, AgentDefinition("fake", "Fake") { agent }, background))
      val one = after.from("a", "words of a")
      after.nothingGoes(0)
      assertEquals(Standing.Held(true), after.session.standing(one))
    }
  }

  @Test
  fun `the thread that started and stopped it starts it again with a message`() = run {
    running()
    assertTrue(session.stopRunningTurn())
    idle()
    from("starter", "go on like this")
    until("it goes") { agent.prompts.any { "go on like this" in it } }
  }

  @Test
  fun `so it does while the stopped turn is not over yet, and what waited before goes after it`() = run(ends = false) {
    running()
    session.submit(Message("the user's own"))
    assertTrue(session.stopRunningTurn())
    val other = from("a", "words of a")
    val mine = from("starter", "go on like this")
    assertEquals(Standing.Held(true) to Standing.OnWay, session.standing(other) to session.standing(mine))
    agent.mayEnd.complete(Unit)
    until("all go") { agent.prompts.any { "words of a" in it } && agent.prompts.any { "the user's own" in it } }
    idle()
    assertTrue("go on like this" in agent.prompts[1], agent.prompts.toString())
    assertEquals(1, agent.prompts.count { "words of a" in it })
    assertEquals(emptyList<String>(), session.queued.value.map { it.text })
  }

  private fun Fixture.held(): Map<String, Boolean> = j3.threads.ThreadWaitingMessages.read(store, id).associate { it.text to it.held }

  @Test
  fun `the starter's message after its own Stop is not kept as held, and goes after a restart`() = run(ends = false) {
    running()
    assertTrue(session.stopRunningTurn())
    from("starter", "go on like this")
    until("it is kept") { held().isNotEmpty() }
    assertEquals(mapOf("go on like this" to false), held())
    session.close()
    until("the worker ended") { !session.busy }
    store.flushAll()
    agentTest { background ->
      val agent = Agent()
      val again = ThreadStore()
      val after = Fixture(agent, again, id, ThreadSession(id, again, AgentDefinition("fake", "Fake") { agent }, background))
      after.session.takeUpWaiting({}) { null }
      after.until("it goes") { agent.prompts.any { "go on like this" in it } }
    }
  }

  @Test
  fun `a Stop of the user keeps the starter's message as held`() = run(ends = false) {
    running()
    assertTrue(session.stopRunningTurn())
    from("starter", "go on like this")
    session.stop()
    until("it is kept as held") { held() == mapOf("go on like this" to true) }
  }

  @Test
  fun `a Stop of the user after that of the starter counts as the user's`() = run(ends = false) {
    running()
    assertTrue(session.stopRunningTurn())
    session.stop()
    from("starter", "go on like this")
    agent.mayEnd.complete(Unit)
    idle()
    nothingGoes(1)
  }
}
