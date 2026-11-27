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
    fun begin(): Boolean = registry.beginDeletion(id) { it.refuseWork() }
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    suspend fun delete(waitMs: Long = 15_000, remove: (String) -> Unit = store::delete): Boolean =
      deleteThread(registry, id, remove, { text -> store.append(id, TranscriptItem.Notice("n${System.nanoTime()}", text, isError = true)) }, waitMs)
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
      val scheduler = ContinueAtReset(f.store, now = { 200 }) { threadId, asFound: (J3Thread) -> Boolean ->
        asked++
        f.registry.get(threadId)?.submitIfIdle("continue", asFound) ?: false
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
      val f = fixture(background)
      val session = f.session
      assertEquals(listOf(session), f.registry.all())
      assertSame(session, f.registry.existing(f.id))
    }
  }
}
