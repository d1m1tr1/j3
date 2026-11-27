package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.PermissionChoice
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.attention.AttentionKind
import j3.attention.AttentionTracker
import j3.attention.openAsk
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** What a thread waits on, as the session records it for whoever tells the user. */
class ThreadSessionWaitingOnTest {
  private val choices = listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))

  /** Asks twice without waiting for the first answer, or asks only once its turn was cancelled. */
  private inner class Asker(val afterCancel: Boolean) : AgentConnection {
    val cancelled = CompletableDeferred<Unit>()
    val askedLate = CompletableDeferred<Unit>()
    private val over = CompletableDeferred<Unit>()
    val answers = CopyOnWriteArrayList<String>()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      emit(AgentEvent.ToolCallStarted("t1", "make test", "execute"))
      if (afterCancel) {
        cancelled.await()
        emit(AgentEvent.PermissionAsked("r1", "t1", "Run it?", choices))
        askedLate.complete(Unit)
        over.await()
        emit(AgentEvent.TurnEnded("cancelled"))
      }
      else {
        emit(AgentEvent.PermissionAsked("r1", "t1", "Run it?", choices))
        emit(AgentEvent.ToolCallStarted("t2", "make lint", "execute"))
        emit(AgentEvent.PermissionAsked("r2", "t2", "Run that too?", choices))
        over.await()
        emit(AgentEvent.TurnEnded("end_turn"))
      }
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {
      answers += "$requestId:$choiceId"
      if (answers.size == 2) over.complete(Unit)
    }
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() {
      cancelled.complete(Unit)
      if (afterCancel) askedLate.await()
      over.complete(Unit)
    }
    override fun close() { over.complete(Unit) }
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun thread() = store.get(id)!!
    fun permissions() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>()
  }

  private fun fixture(background: CoroutineScope, connection: AgentConnection): Fixture {
    val store = ThreadStore()
    val agent = AgentDefinition("asker", "Asker") { connection }
    val id = store.create("/tmp", agent.id, null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, agent, background))
  }

  /** Every version of the thread, as whoever watches the store sees them. */
  private fun CoroutineScope.versions(f: Fixture, seen: MutableList<J3Thread>) = launch {
    f.store.changes.collect { f.store.get(f.id)?.let { now -> if (seen.lastOrNull() != now) seen += now } }
  }

  @Test
  fun `two approvals back to back are two things to tell, and an answer to the newer one is none`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, Asker(afterCancel = false))
      val tracker = AttentionTracker(listOf(f.thread()))
      fun look() = tracker.changed(listOf(f.thread()), { openAsk(it, f.store.transcript(f.id)) }).map { it.kind }
      val turn = launch { f.session.send("go") }
      withTimeout(10_000) { while (f.permissions().size < 2 || f.thread().waitingOn != f.permissions().last().key) delay(10) }
      val (first, second) = f.permissions()
      assertEquals(ThreadState.WAITING, f.thread().state)
      assertEquals(second.key, f.thread().waitingOn)
      // Whoever looked after the first request and looks again now is told about the second.
      val afterFirst = f.thread().copy(waitingOn = first.key)
      assertEquals(listOf(AttentionKind.APPROVAL), j3.attention.attentionEvents(afterFirst, f.thread()).map { it.kind })
      assertEquals(listOf(AttentionKind.APPROVAL), tracker.changed(listOf(afterFirst), { j3.attention.OpenAsk(first.key, null) }).map { it.kind })
      assertEquals(listOf(AttentionKind.APPROVAL), look())
      f.session.answer(second.key, "allow")
      // The first is open still: the thread waits, on nothing new.
      assertEquals(ThreadState.WAITING to null, f.thread().let { it.state to it.waitingOn })
      assertEquals(emptyList<AttentionKind>(), look())
      f.session.answer(first.key, "allow")
      turn.join()
      assertEquals(ThreadState.IDLE to null, f.thread().let { it.state to it.waitingOn })
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }

  @Test
  fun `the thread says which request it waits on, and stops saying so when it goes on`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, j3.agents.AgentDefinitions.replay.connect(background))
      val seen = CopyOnWriteArrayList<J3Thread>()
      val watching = versions(f, seen)
      val turn = launch { f.session.send("two-asks") }
      repeat(2) {
        val open = withTimeout(10_000) {
          while (f.thread().state != ThreadState.WAITING) delay(10)
          f.permissions().single { !it.resolved }
        }
        assertEquals(open.key, f.thread().waitingOn)
        f.session.answer(open.key, "allow")
        assertNull(f.thread().waitingOn)
      }
      turn.join()
      watching.cancel()
      assertNull(f.thread().waitingOn)
      assertTrue(seen.none { it.state != ThreadState.WAITING && it.waitingOn != null }, "a thread that does not wait waits on nothing")
    }
  }

  @Test
  fun `an approval asked for after Stop was pressed is dismissed and the thread never waits on it`() = withTempHome {
    agentTest { background ->
      val connection = Asker(afterCancel = true)
      val f = fixture(background, connection)
      val seen = CopyOnWriteArrayList<J3Thread>()
      val tracker = AttentionTracker(listOf(f.thread()))
      val told = CopyOnWriteArrayList<AttentionKind>()
      val watching = launch {
        f.store.changes.collect {
          f.store.get(f.id)?.let { now ->
            seen += now
            told += tracker.changed(listOf(now), { openAsk(it, f.store.transcript(f.id)) }).map { it.kind }
          }
        }
      }
      val turn = launch { f.session.send("go") }
      withTimeout(10_000) { while (f.thread().state != ThreadState.WORKING || f.store.transcript(f.id).none { it is TranscriptItem.ToolCall }) delay(10) }
      f.session.stop()
      turn.join()
      delay(100)
      watching.cancel()
      val shown = f.permissions().single()
      assertEquals(listOf(true, null, false), listOf(shown.resolved, shown.chosenId, shown.automatic))
      assertTrue(seen.none { it.state == ThreadState.WAITING }, seen.map { it.state }.toString())
      assertEquals(emptyList<AttentionKind>(), told.toList())
      assertEquals(emptyList<String>(), connection.answers.toList())
      assertEquals(TurnOutcome.STOPPED, f.thread().outcome)
    }
  }
}
