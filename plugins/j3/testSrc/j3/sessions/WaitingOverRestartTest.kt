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
      // After a restart the conversation stands in front of the words.
      if (text.endsWith("hold")) go.await()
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
  fun `the user's messages of the run before are safe from every write that comes before they are back in the box`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    before.session.submit(Message("mine"))
    before.session.receiveFromThread(sender("a"), "words of a", onDropped = {})
    before.quit()
    val after = Run(scope, id)
    HeldSteers.shared.expect(listOf(id))
    // The messages of other threads are taken up first, and a new one of the user waits, too.
    after.session.takeUpWaiting({}) { null }
    until("it went") { after.agent.prompts.any { "words of a" in it } && !after.session.busy }
    after.session.submit(Message("hold"))
    until("the turn runs") { after.agent.prompts.any { it.endsWith("hold") } }
    after.session.submit(Message("new"))
    until("the new one is kept") { after.files().first.let { Files.exists(it) && "new" in Files.readString(it) } }
    assertTrue(HeldSteers.shared.restore(after.store, id, Drafts(), ReviewComments(), ThreadQuotes(), after.session.heldOnDiskIds()))
    assertEquals("mine", after.box())
    // What waits in this run stays kept, and what is back in the box is not kept twice.
    Files.readString(after.files().first).let { assertTrue("new" in it && "mine" !in it, it) }
    after.agent.go.complete(Unit)
    until("nothing is kept") { !Files.exists(after.files().first) }
  }

  @Test
  fun `a close in the middle of a write waits for it, and the message is kept`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    val writes = java.util.concurrent.CountDownLatch(1)
    val goOn = java.util.concurrent.CountDownLatch(1)
    before.session.betweenWrites = {
      writes.countDown()
      goOn.await(10, java.util.concurrent.TimeUnit.SECONDS)
    }
    before.session.submit(Message("mine"))
    until("the write runs") { writes.count == 0L }
    val close = Thread { before.session.close() }.also { it.start() }
    delay(200)
    goOn.countDown()
    until("the close is over") { !close.isAlive }
    before.quit()
    assertEquals("mine", Run(scope, id).started().box())
  }

  /** Stops each write on another thread than this one until [goOn], and says in [stands] that one came. */
  private class Late(session: ThreadSession) {
    val goOn = java.util.concurrent.CountDownLatch(1)
    @Volatile var stands = false
    init {
      val here = Thread.currentThread()
      session.beforeWrite = {
        if (Thread.currentThread() !== here) {
          stands = true
          goOn.await(10, java.util.concurrent.TimeUnit.SECONDS)
        }
      }
    }
  }

  @Test
  fun `a write that begins after the close leaves both files as the close wrote them`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    val late = Late(before.session)
    before.session.submit(Message("mine"))
    before.session.receiveFromThread(sender("a"), "words of a", onDropped = {})
    until("a write stands") { late.stands }
    before.session.close()
    val kept = before.files().toList().map { Files.readString(it) }
    late.goOn.countDown()
    before.quit()
    delay(300)
    assertEquals(kept, before.files().toList().map { if (Files.exists(it)) Files.readString(it) else "gone" })
    assertTrue("mine" in kept[0] && "words of a" in kept[1], "$kept")
  }

  @Test
  fun `a message that was removed is not on disk after a close, also when its write had not begun`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    val mine = before.session.submit(Message("mine"))!!.message.id
    val other = before.session.receiveFromThread(sender("a"), "words of a", onDropped = {})!!.id!!
    until("both are kept") { before.files().let { Files.exists(it.first) && Files.exists(it.second) } }
    delay(100)
    val late = Late(before.session)
    val removes = Thread { before.session.removeQueued(mine); before.session.removeQueued(other) }.also { it.start() }
    until("the write stands") { late.stands }
    before.session.close()
    // j3 is gone in this moment.
    assertFalse(Files.exists(before.files().first))
    late.goOn.countDown()
    until("it is over") { !removes.isAlive }
  }

  @Test
  fun `a message that the agent got is not on disk after a close, also when its write had not begun`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    before.session.submit(Message("mine"))
    until("it is kept") { Files.exists(before.files().first) }
    delay(100)
    val late = Late(before.session)
    before.agent.go.complete(Unit)
    until("the write stands") { late.stands }
    before.session.close()
    assertFalse(Files.exists(before.files().first))
    late.goOn.countDown()
  }

  @Test
  fun `a file that cannot be read at first is not written over, and its message comes back when it can`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    before.session.submit(Message("mine"))
    before.quit()
    val file = before.files().first
    val rights = Files.getPosixFilePermissions(file)
    Files.setPosixFilePermissions(file, emptySet())
    HeldSteers.shared.expect(listOf(id))
    val after = Run(scope, id).holding()
    after.session.submit(Message("new"))
    delay(300)
    assertFalse(HeldSteers.shared.restore(after.store, id, Drafts(), ReviewComments(), ThreadQuotes(), after.session.heldOnDiskIds()))
    Files.setPosixFilePermissions(file, rights)
    assertTrue("mine" in Files.readString(file))
    assertTrue(HeldSteers.shared.restore(after.store, id, Drafts(), ReviewComments(), ThreadQuotes(), after.session.heldOnDiskIds()))
    assertEquals("mine", after.box())
    // What could not be written then is written by the close.
    after.session.close()
    assertTrue("new" in Files.readString(file))
  }

  private suspend fun CoroutineScope.putsAside(scope: CoroutineScope, id: String, broken: ByteArray) {
    val before = Run(scope, id).holding()
    val file = before.files().first
    Files.write(file, broken)
    HeldSteers.shared.expect(listOf(id))
    before.session.submit(Message("new"))
    until("it is kept") { Files.exists(file) && "new" in String(Files.readAllBytes(file)) }
    assertEquals(broken.toList(), Files.readAllBytes(file.resolveSibling("held-steer.json.unread")).toList())
  }

  @Test
  fun `a file with no list in it is put aside, and does not stop the writes`() = withThread { scope, id -> putsAside(scope, id, "no list".toByteArray()) }

  @Test
  fun `a file that is no text is put aside too`() = withThread { scope, id -> putsAside(scope, id, byteArrayOf(0x5B, 0xC3.toByte(), 0x28)) }

  /** The disk refuses the file of other threads' messages only: it holds no list, and cannot be put aside. What it gives lets it go again. */
  private fun Run.refusesOthers(): () -> Unit {
    val file = files().second
    val aside = Files.createDirectories(file.resolveSibling("waiting-messages.json.unread").resolve("taken"))
    Files.writeString(file, "no list")
    return { Files.delete(aside); Files.delete(aside.parent) }
  }

  @Test
  fun `a message of another thread that the disk refused at first is written by the close`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    val takesAgain = before.refusesOthers()
    before.session.receiveFromThread(sender("a"), "words of a", onDropped = {})
    before.session.submit(Message("mine"))
    until("the user's is kept") { Files.exists(before.files().first) }
    delay(200)
    assertEquals("no list", Files.readString(before.files().second))
    takesAgain()
    before.session.close()
    assertTrue("words of a" in Files.readString(before.files().second))
  }

  @Test
  fun `a close ends when the disk goes on to refuse`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    before.refusesOthers()
    before.session.receiveFromThread(sender("a"), "words of a", onDropped = {})
    val close = Thread { before.session.close() }.also { it.start() }
    until("the close is over") { !close.isAlive }
  }

  @Test
  fun `a close ends when the thread is gone from the store and a change is not written`() = withThread { scope, id ->
    val before = Run(scope, id).holding()
    val other = before.session.receiveFromThread(sender("a"), "words of a", onDropped = {})!!.id!!
    before.session.stop()
    until("it stopped") { !before.session.busy }
    until("it is kept") { Files.exists(before.files().second) }
    val late = Late(before.session)
    val removes = Thread { before.session.removeQueued(other) }.also { it.start() }
    until("the write stands") { late.stands }
    before.session.beforeWrite = null
    before.store.delete(id)
    val close = Thread { before.session.close() }.also { it.start() }
    until("the close is over") { !close.isAlive }
    late.goOn.countDown()
    until("it is over") { !removes.isAlive }
    assertFalse(Files.exists(before.files().second))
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
