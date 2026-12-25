package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.review.ReviewComments
import j3.talk.ThreadFacts
import j3.threads.Scratch
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.ui.chat.Drafts
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** What waits in a thread when j3 is closed or cut off is not lost: the user's own messages go back into the box, those of other threads go out (#120). */
class WaitingOverRestartTest {
  /** Its turn "hold" stays open until [go]; every other one ends at once. */
  private class Agent : AgentConnection {
    val prompts = CopyOnWriteArrayList<String>()
    val go = CompletableDeferred<Unit>()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      prompts += text
      emit(AgentEvent.MessageChunk("on it"))
      if (text == "hold") go.await()
      emit(AgentEvent.TurnEnded("end_turn"))
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectMode(modeId: String): Boolean = true
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun cancel() { go.complete(Unit) }
    override fun close() { go.complete(Unit) }
  }

  /** One run of j3 over the threads on disk. */
  private class Run(val scope: CoroutineScope, val id: String) {
    val store = ThreadStore()
    val agent = Agent()
    val gone = CopyOnWriteArrayList<String>()
    val session = ThreadSession(id, store, AgentDefinition("fake", "Fake") { agent }, scope)

    /** What the start of j3 does for the thread. */
    fun started(): Run {
      HeldSteers.shared.restore(store, id, Drafts(), ReviewComments(), ThreadQuotes(), session.heldOnDiskIds())
      session.takeUpWaiting({ gone += it.fromTitle }) { null }
      return this
    }
    fun box() = Drafts().readDraft(id).text
  }

  private fun sender(id: String) = ThreadFacts(id, "Thread $id", "Fake", "", ThreadState.IDLE, null, false)

  private suspend fun until(what: String, condition: () -> Boolean) = try { withTimeout(15_000) { while (!condition()) delay(5) } }
  catch (_: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("not so in time: $what") }

  private fun withThread(test: suspend CoroutineScope.(CoroutineScope, String) -> Unit) = withTempHome {
    agentTest { background -> test(background, ThreadStore().let { store -> store.create(Scratch.newFolder(id = java.util.UUID.randomUUID().toString()).toString(), "fake", null, "New thread").id.also { store.flush(it) } }) }
  }

  private suspend fun Run.holding(): Run {
    session.submit(Message("hold"))
    until("the turn runs") { agent.prompts.size == 1 }
    return this
  }

  /** j3 is closed: its worker has ended and writes no more when the next run begins. */
  private suspend fun Run.quit() {
    session.close()
    until("the worker ended") { !session.busy }
    store.flushAll()
  }

  private fun Run.files() = store.notesFile(id).parent.let { it.resolve("held-steer.json") to it.resolve("waiting-messages.json") }

  @Test
  fun `the user's waiting messages are in the box after the start, in their order, and are not sent`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    for (text in listOf("one", "two")) before.session.submit(Message(text))
    before.quit()
    val after = Run(scope, id).started()
    assertEquals("one\n\ntwo", after.box())
    delay(200)
    assertEquals(emptyList<String>(), after.agent.prompts.toList())
    // Once: the next start finds nothing.
    assertFalse(Files.exists(after.files().first))
  }

  @Test
  fun `a message of another thread goes out after the start, once and with its id`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    val sent = before.session.receiveFromThread(sender("a"), "words of a", onDropped = {})!!
    before.quit()
    val after = Run(scope, id).started()
    until("it goes") { after.agent.prompts.size == 1 }
    assertTrue("words of a" in after.agent.prompts.single() && "Thread a" in after.agent.prompts.single(), after.agent.prompts.single())
    assertEquals(j3.talk.Standing.Started, after.session.standing(sent.id!!))
    assertEquals("", after.box())
    until("the file is gone") { !Files.exists(after.files().second) }
    after.quit()
    val third = Run(scope, id).started()
    delay(200)
    assertEquals(emptyList<String>(), third.agent.prompts.toList())
  }

  @Test
  fun `without a close the messages are on disk too, with the words that replaced the first ones`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    before.session.submit(Message("mine"))
    val sent = before.session.receiveFromThread(sender("a"), "first words", onDropped = {})!!
    until("both are kept") { before.files().let { Files.exists(it.first) && Files.exists(it.second) } }
    assertTrue(before.session.replaceWaiting(sent.id!!, "a", "second words"))
    // The run is cut off here: what is on disk now is all that the next one has.
    val kept = before.files().toList().associateWith { Files.readAllBytes(it) }
    before.quit()
    for ((file, bytes) in kept) Files.write(file, bytes)
    val after = Run(scope, id).started()
    until("it goes") { after.agent.prompts.size == 1 }
    assertTrue("second words" in after.agent.prompts.single() && "first words" !in after.agent.prompts.single(), after.agent.prompts.single())
    assertEquals("mine", after.box())
  }

  @Test
  fun `what the agent got, and what the user removed, does not come again`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    before.session.submit(Message("goes"))
    before.session.receiveFromThread(sender("a"), "goes too", onDropped = {})
    before.session.submit(Message("removed"))
    val other = before.session.receiveFromThread(sender("b"), "removed too", onDropped = {})!!
    assertTrue(before.session.removeQueued(before.session.queued.value.first { it.text == "removed" }.id))
    assertTrue(before.session.removeQueued(other.id!!))
    before.agent.go.complete(Unit)
    until("they went") { before.agent.prompts.any { "goes too" in it } && before.session.queued.value.isEmpty() && !before.session.busy }
    until("nothing is kept") { before.files().let { !Files.exists(it.first) && !Files.exists(it.second) } }
    before.quit()
    val after = Run(scope, id).started()
    delay(200)
    assertEquals("" to emptyList<String>(), after.box() to after.agent.prompts.toList())
  }

  @Test
  fun `a message that waits behind the user's Stop waits after the start too, until the user writes`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    val sent = before.session.receiveFromThread(sender("a"), "words of a", onDropped = {})!!
    before.session.stop()
    until("it stopped") { !before.session.busy }
    before.quit()
    val after = Run(scope, id).started()
    delay(200)
    assertEquals(emptyList<String>(), after.agent.prompts.toList())
    assertEquals(j3.talk.Standing.Held(true), after.session.standing(sent.id!!))
    after.session.submit(Message("go on"))
    until("both go") { after.agent.prompts.any { "words of a" in it } }
  }

  @Test
  fun `a settled thread takes none of them, and the sender is told`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    before.session.receiveFromThread(sender("a"), "words of a", onDropped = {})
    before.quit()
    ThreadStore().let { store -> store.update(id) { it.copy(state = ThreadState.SETTLED) }; store.flushAll() }
    val after = Run(scope, id).started()
    assertEquals(listOf("Thread a"), after.gone.toList())
    until("the file is gone") { !Files.exists(after.files().second) }
  }

  @Test
  fun `a message that comes before the old ones were taken up does not push them off the disk`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    before.session.receiveFromThread(sender("a"), "old", onDropped = {})
    before.quit()
    val after = Run(scope, id).holding()
    after.session.receiveFromThread(sender("b"), "new", onDropped = {})
    until("both are kept") { j3.threads.ThreadWaitingMessages.read(after.store, id).map { it.text } == listOf("old", "new") }
    after.quit()
  }
}
