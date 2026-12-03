package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.usage.ContinueAtReset
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class ThreadDeletionTest {
  /** An agent whose turn goes on until it is cancelled or closed. [closing] runs when it is closed. */
  private class Endless(val closing: () -> Unit = {}, val cancelHangs: Boolean = false) : AgentConnection {
    val prompted = CompletableDeferred<Unit>()
    val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val over = CompletableDeferred<Unit>()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      prompts += text
      prompted.complete(Unit)
      over.await()
      emit(AgentEvent.TurnEnded("cancelled"))
    }
    override suspend fun deliverPermission(requestId: String, choiceId: String?) = false
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() {
      if (cancelHangs) CompletableDeferred<Unit>().await()
      over.complete(Unit)
    }
    override fun close() {
      closing()
      over.complete(Unit)
    }
  }

  private class Fixture(val store: ThreadStore, val id: String, val registry: SessionRegistry<ThreadSession>, val connection: Endless) {
    val session: ThreadSession get() = registry.get(id)!!
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text }
    /** The first step of a deletion, as the app takes it: on the caller's thread, in one step for the flag and the session. */
    private var token: Any? = null
    fun begin(): Boolean {
      token = registry.beginDeletion(id) { it.refuseWork() } ?: return false
      return true
    }
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    suspend fun delete(waitMs: Long = 15_000, remove: (String) -> Unit = store::delete): Boolean =
      deleteThread(registry, id, token!!, remove, { text -> store.append(id, TranscriptItem.Notice("n${System.nanoTime()}", text, isError = true)) }, waitMs)
  }

  /** Ends what a test left running, so nothing writes to the test's folder while it is removed. */
  private suspend fun settle(session: ThreadSession) {
    session.cancelTimeoutMs = 200
    withTimeout(10_000) {
      session.stop()
      while (session.busy) delay(10)
    }
  }

  private fun fixture(background: CoroutineScope, connection: Endless = Endless()): Fixture {
    val agent = AgentDefinition("endless", "Endless") { connection }
    val store = ThreadStore()
    val id = store.create("/repo", agent.id, null, "New thread").id
    return Fixture(store, id, SessionRegistry { ThreadSession(it, store, agent, background) }, connection)
  }

  @Test
  fun `a thread that is being deleted gives out no session, and its session takes no message`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val session = f.session
      assertTrue(f.begin())
      // Asked twice: the second one does nothing.
      assertFalse(f.begin())
      assertTrue(f.registry.isDeleting(f.id))
      assertNull(f.registry.get(f.id))
      // From the first step on, before anything of the deletion has run: whoever holds the session gets nothing in.
      var dropped = 0
      assertNull(session.submit("after the delete", onDropped = { dropped++ }))
      assertEquals(1, dropped)
      assertFalse(session.submitIfIdle("continue"))
      delay(200)
      assertEquals(emptyList<String>(), f.users())
      assertEquals(emptyList<String>(), f.connection.prompts)
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
    }
  }

  @Test
  fun `a continue at reset that comes due during the deletion sends nothing`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.store.update(f.id) { it.copy(outcome = TurnOutcome.LIMITED, limitedUntil = 100) }
      f.store.setContinueAt(f.id, 100)
      var asked = 0
      val scheduler = ContinueAtReset(f.store, now = { 200 }) { threadId, asFound: (J3Thread) -> Boolean, dropped ->
        asked++
        f.registry.get(threadId)?.submitIfIdle("continue", asFound, dropped) ?: false
      }
      // The scheduler holds the session from before the deletion, or asks for it after: neither sends.
      val held = f.session
      assertTrue(f.begin())
      assertFalse(held.submitIfIdle("continue"))
      scheduler.tick()
      delay(200)
      assertEquals(1, asked)
      assertEquals(emptyList<String>(), f.users())
      assertEquals(emptyList<String>(), f.connection.prompts)
    }
  }

  @Test
  fun `stop twice and delete while the agent starts leave nothing running`() = withTempHome {
    agentTest { background ->
      val connection = SlowStart()
      val agent = AgentDefinition("slow", "Slow") { connection }
      val store = ThreadStore()
      val id = store.create("/repo", agent.id, null, "New thread").id
      val session = ThreadSession(id, store, agent, background)
      session.submit("go")
      withTimeout(10_000) { connection.started.await() }
      session.stop()
      session.stop()
      assertTrue(session.retire(2_000))
      // The deletion closes the session after the retire: the agent is not closed a second time.
      session.close()
      assertEquals(1, connection.closes.get())
      assertFalse(session.connected)
      assertEquals(emptyList<String>(), connection.prompts.toList())
    }
  }

  @Test
  fun `a deletion stops the running turn and waits for it before the thread is removed`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val session = f.session
      session.submit("go")
      withTimeout(10_000) { f.connection.prompted.await() }
      assertTrue(session.busy)
      var busyAtRemoval: Boolean? = null
      assertTrue(f.begin())
      val deleted = f.delete { id -> busyAtRemoval = session.busy; f.store.delete(id) }
      assertTrue(deleted)
      assertEquals(false, busyAtRemoval)
      assertNull(f.store.get(f.id))
      assertFalse(f.registry.isDeleting(f.id))
      // The session is gone with the thread: a new one is not the old one.
      assertNull(f.registry.existing(f.id))
    }
  }

  @Test
  fun `a deletion whose close fails leaves the thread as it was, in use and with a notice`() = withTempHome {
    agentTest { background ->
      var failing = true
      val f = fixture(background, Endless(closing = { if (failing) error("the agent does not let go") }))
      val session = f.session
      session.submit("go")
      withTimeout(10_000) { f.connection.prompted.await() }
      assertTrue(f.begin())
      assertFalse(f.delete())
      assertEquals(listOf("go"), f.users())
      assertFalse(f.registry.isDeleting(f.id))
      assertSame(session, f.registry.get(f.id))
      val notice = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().last()
      assertTrue(notice.text.startsWith("The thread was not deleted"), notice.text)
      // Usable: a message is taken again.
      failing = false
      assertTrue(session.submit("again") != null)
      // And a second try deletes it.
      assertTrue(f.begin())
      assertTrue(f.delete())
      assertNull(f.store.get(f.id))
    }
  }

  @Test
  fun `while a thread is being deleted nothing is steered into its turn and no waiting message is sent now`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val session = f.session
      session.submit("go")
      withTimeout(10_000) { f.connection.prompted.await() }
      val waiting = session.submit("later")!!.message
      assertTrue(f.begin())
      var dropped = 0
      withTimeout(10_000) { session.steer(j3.agents.Message("look here"), onDropped = { dropped++ }).join() }
      assertEquals(1, dropped)
      withTimeout(10_000) { session.sendNow(waiting.id).join() }
      assertTrue(f.delete())
      delay(200)
      // Only the first message ever reached the agent.
      assertEquals(listOf("go"), f.connection.prompts)
    }
  }

  @Test
  fun `a deletion whose turn does not stop in time gives up, and the thread is in use as it was`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, Endless(cancelHangs = true))
      val session = f.session
      session.cancelTimeoutMs = 20_000
      session.submit("go")
      withTimeout(10_000) { f.connection.prompted.await() }
      assertTrue(f.begin())
      val started = System.currentTimeMillis()
      assertFalse(f.delete(waitMs = 300))
      assertTrue(System.currentTimeMillis() - started < 5_000)
      assertFalse(f.registry.isDeleting(f.id))
      assertSame(session, f.registry.get(f.id))
      assertTrue(f.notices().last().startsWith("The thread was not deleted"), f.notices().toString())
      assertTrue(session.submit("again") != null)
      settle(session)
    }
  }

  @Test
  fun `a deletion whose records cannot be removed leaves the thread in use, with a notice`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val session = f.session
      assertTrue(f.begin())
      assertFalse(f.delete { error("the disk is full") })
      assertFalse(f.registry.isDeleting(f.id))
      assertTrue(f.store.get(f.id) != null)
      assertTrue(f.notices().last().startsWith("The thread was not deleted"), f.notices().toString())
      assertTrue(session.submit("again") != null)
      settle(session)
    }
  }

  @Test
  fun `a deletion that never gets to run lets go of the thread`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val session = f.session
      val over = CoroutineScope(kotlinx.coroutines.Job().also { it.cancel() })
      val job = launchDeletion(over, f.registry, f.id, f.store::delete) { }
      withTimeout(10_000) { job!!.join() }
      assertFalse(f.registry.isDeleting(f.id))
      assertTrue(f.store.get(f.id) != null)
      assertTrue(session.submit("again") != null)
      settle(session)
      // One that runs removes the thread, and a second request meanwhile is refused.
      val g = fixture(background)
      g.session
      val running = launchDeletion(background, g.registry, g.id, g.store::delete) { }
      withTimeout(10_000) { running!!.join() }
      assertNull(g.store.get(g.id))
    }
  }

  @Test
  fun `closing every session does not hide a session from a deletion`() = withTempHome {
    agentTest { background ->
      val closed = java.util.concurrent.atomic.AtomicInteger()
      val f = fixture(background, Endless(closing = { closed.incrementAndGet() }))
      val session = f.session
      session.submit("work")
      withTimeout(10_000) { f.connection.prompted.await() }
      assertTrue(f.begin())
      // The deletion is held where it removes the records, and every session is closed meanwhile, as when the app closes.
      val reached = kotlinx.coroutines.CompletableDeferred<Unit>()
      val go = kotlinx.coroutines.CompletableDeferred<Unit>()
      val deletion = background.async(Dispatchers.IO) {
        f.delete { id -> reached.complete(Unit); kotlinx.coroutines.runBlocking { go.await() }; f.store.delete(id) }
      }
      try {
        withTimeout(10_000) { reached.await() }
        closeEvery(f.registry)
        // The session is still the thread's: the deletion finds it, and nobody gets a second one behind its back.
        assertSame(session, f.registry.existing(f.id))
        assertNull(f.registry.get(f.id))
        assertTrue(f.registry.isDeleting(f.id))
      }
      finally {
        // Also when something above failed: the deletion is not left waiting.
        go.complete(Unit)
      }
      assertTrue(withTimeout(10_000) { deletion.await() })
      assertNull(f.store.get(f.id))
      assertNull(f.registry.existing(f.id))
      assertFalse(f.registry.isDeleting(f.id))
      assertTrue(closed.get() >= 1)
    }
  }

  @Test
  fun `the end of an older deletion does not let go of a thread that a newer deletion holds`() {
    val revived = ArrayList<String>()
    val registry = SessionRegistry { id -> "session of $id" }
    registry.get("A")
    val first = registry.beginDeletion("A")!!
    // The first deletion failed and let go. Its second ending, from the job's completion, comes late.
    assertTrue(registry.endDeletion("A", first, deleted = false) { revived += it })
    assertEquals(listOf("session of A"), revived)
    val second = registry.beginDeletion("A")!!
    assertNull(registry.beginDeletion("A"))
    assertFalse(registry.endDeletion("A", first, deleted = false) { revived += it })
    assertTrue(registry.isDeleting("A"))
    assertNull(registry.get("A"))
    assertEquals(listOf("session of A"), revived)
    // Nor does it forget the session when it says the thread was deleted.
    assertFalse(registry.endDeletion("A", first, deleted = true) { revived += it })
    assertEquals("session of A", registry.existing("A"))
    assertTrue(registry.endDeletion("A", second, deleted = true) { revived += it })
    assertFalse(registry.isDeleting("A"))
    assertNull(registry.existing("A"))
    assertEquals(listOf("session of A"), revived)
  }

  @Test
  fun `a deletion that failed and a late end of it do not reopen the thread for the next deletion`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val session = f.session
      val first = launchDeletion(background, f.registry, f.id, { error("the disk is full") }) { }!!
      // The deletion itself is over and has let go, and its job is not complete yet: the next deletion begins in between.
      withTimeout(10_000) { while (f.registry.isDeleting(f.id)) delay(1) }
      assertTrue(f.begin())
      withTimeout(10_000) { first.join() }
      delay(50)
      assertTrue(f.registry.isDeleting(f.id))
      assertNull(session.submit("not now"))
      assertTrue(f.delete())
      assertNull(f.store.get(f.id))
    }
  }
}
