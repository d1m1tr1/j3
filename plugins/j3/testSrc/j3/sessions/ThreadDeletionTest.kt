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
  private class Endless(val closing: () -> Unit = {}) : AgentConnection {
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
    override suspend fun cancel() { over.complete(Unit) }
    override fun close() {
      closing()
      over.complete(Unit)
    }
  }

  private class Fixture(val store: ThreadStore, val id: String, val registry: SessionRegistry<ThreadSession>, val connection: Endless) {
    val session: ThreadSession get() = registry.get(id)!!
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text }
    suspend fun delete(): Boolean = deleteThread(registry, id, store::delete) { text -> store.append(id, TranscriptItem.Notice("n", text, isError = true)) }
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
      assertTrue(f.registry.beginDeletion(f.id))
      // Asked twice: the second one does nothing.
      assertFalse(f.registry.beginDeletion(f.id))
      assertTrue(f.registry.isDeleting(f.id))
      assertNull(f.registry.get(f.id))
      session.retire()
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
      assertTrue(f.registry.beginDeletion(f.id))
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
      assertTrue(f.registry.beginDeletion(f.id))
      val deleted = deleteThread(f.registry, f.id, { id -> busyAtRemoval = session.busy; f.store.delete(id) }) { }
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
      assertTrue(f.registry.beginDeletion(f.id))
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
      assertTrue(f.registry.beginDeletion(f.id))
      assertTrue(f.delete())
      assertNull(f.store.get(f.id))
    }
  }

  @Test
  fun `a deletion that fails on the way still lets go of the thread`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session
      f.registry.beginDeletion(f.id)
      runCatching { deleteThread(f.registry, f.id, { error("disk") }) { } }
      assertFalse(f.registry.isDeleting(f.id))
    }
  }
}
