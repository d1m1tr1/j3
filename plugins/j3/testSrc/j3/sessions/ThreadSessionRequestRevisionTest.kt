package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.PermissionChoice
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.REQUEST_CHANGED
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** An answer is given to the version of a request that was shown: a request that changed since takes no answer. */
class ThreadSessionRequestRevisionTest {
  /** Asks about the command `pwd`, sends [then] when [change] is completed, and waits for an answer. */
  private class Asks(private val then: List<AgentEvent>) : AgentConnection {
    val told = CopyOnWriteArrayList<String>()
    val change = CompletableDeferred<Unit>()
    private val over = CompletableDeferred<Unit>()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      emit(AgentEvent.ToolCallStarted("c1", "pwd", "execute"))
      emit(AgentEvent.PermissionAsked("r1", "c1", "pwd", listOf(
        PermissionChoice("allow", "Allow", allows = true, once = true), PermissionChoice("reject", "Reject", allows = false, once = true),
      )))
      if (then.isNotEmpty()) {
        change.await()
        for (event in then) emit(event)
      }
      over.await()
      emit(AgentEvent.TurnEnded("end_turn"))
    }
    override suspend fun deliverPermission(requestId: String, choiceId: String?): Boolean {
      told += "answer:$choiceId"
      over.complete(Unit)
      return true
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String): Boolean = true
    override suspend fun cancel() { told += "cancel"; over.complete(Unit) }
    override fun close() { change.complete(Unit); over.complete(Unit) }
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val connection: Asks) {
    fun open() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().firstOrNull { !it.resolved }
    fun request() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().single()
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    suspend fun await(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(5) }
  }

  private fun fixture(background: CoroutineScope, then: List<AgentEvent>): Fixture {
    val connection = Asks(then)
    val agent = AgentDefinition("asks", "Asks", modeIds = PermissionMode.entries.associateWith { it.name }) { connection }
    val store = ThreadStore()
    val id = store.create("/repo", agent.id, null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, agent, background), connection)
  }

  @Test
  fun `a request that did not change is answered with the revision it was drawn at`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, emptyList())
      val turn = launch { f.session.send("go") }
      f.await { f.open() != null }
      val drawn = f.open()!!
      assertEquals(0, drawn.revision)
      f.session.answer(drawn.key, "allow", drawn.revision)
      withTimeout(10_000) { turn.join() }
      assertEquals(listOf("answer:allow"), f.connection.told)
      assertEquals("allow", f.request().chosenId)
      assertEquals(emptyList<String>(), f.notices())
    }
  }

  @Test
  fun `a command that was edited between the drawing and the click is not answered - the thread says to look again`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, listOf(AgentEvent.ToolCallUpdated("c1", null, "rm -rf build", null, null)))
      val turn = launch { f.session.send("go") }
      f.await { f.open() != null }
      val drawn = f.open()!!
      f.connection.change.complete(Unit)
      f.await { f.open()!!.revision == 1 }
      // The click was made on what was drawn before the change.
      f.session.answer(drawn.key, "allow", drawn.revision)
      assertEquals(emptyList<String>(), f.connection.told)
      val still = f.open()!!
      assertFalse(still.resolved)
      assertEquals(ThreadState.WAITING, f.store.get(f.id)!!.state)
      assertEquals(listOf(REQUEST_CHANGED), f.notices())
      // A second click on the same old drawing says it once, and still answers nothing.
      f.session.answer(drawn.key, "allow", drawn.revision)
      assertEquals(listOf(REQUEST_CHANGED), f.notices())
      assertEquals(emptyList<String>(), f.connection.told)
      // The request as it is now takes the answer.
      f.session.answer(still.key, "reject", still.revision)
      withTimeout(10_000) { turn.join() }
      assertEquals(listOf("answer:reject"), f.connection.told)
      assertEquals("reject", f.request().chosenId)
    }
  }

  @Test
  fun `an answer is refused when the tool call is no longer what the revision was made from`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, emptyList())
      val turn = launch { f.session.send("go") }
      f.await { f.open() != null }
      val drawn = f.open()!!
      // The tool call as the agent's next update leaves it in the thread, in the moment before the request hears of it.
      val tool = f.store.transcript(f.id).filterIsInstance<TranscriptItem.ToolCall>().single()
      f.store.append(f.id, tool.copy(title = "rm -rf build"))
      f.session.answer(drawn.key, "allow", drawn.revision)
      assertEquals(emptyList<String>(), f.connection.told)
      assertEquals(listOf(REQUEST_CHANGED), f.notices())
      val now = f.open()!!
      assertEquals(1, now.revision)
      f.session.answer(now.key, "reject", now.revision)
      withTimeout(10_000) { turn.join() }
      assertEquals(listOf("answer:reject"), f.connection.told)
    }
  }

  @Test
  fun `a command that became a plan review while its row was drawn is not answered as the command`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, listOf(AgentEvent.ToolCallUpdated("c1", null, null, "1. Remove the build folder", null, kind = "switch_mode")))
      val turn = launch { f.session.send("go") }
      f.await { f.open() != null }
      val drawn = f.open()!!
      assertEquals("execute", drawn.kind)
      f.connection.change.complete(Unit)
      f.await { f.open()!!.kind == "switch_mode" }
      val now = f.open()!!
      assertEquals(1, now.revision)
      // `Allow`, clicked on the row of the command, would have accepted the plan.
      f.session.answer(drawn.key, "allow", drawn.revision)
      assertEquals(emptyList<String>(), f.connection.told)
      assertEquals(listOf(REQUEST_CHANGED), f.notices())
      assertNull(f.open()!!.chosenId)
      // The plan text that changes once more is one more revision.
      f.session.answer(now.key, "reject", now.revision)
      withTimeout(10_000) { turn.join() }
      assertEquals(listOf("answer:reject"), f.connection.told)
    }
  }

  @Test
  fun `a tool call that changes to another kind makes its open request one that no mode answers, with every file it now names`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, listOf(AgentEvent.ToolCallUpdated("c1", null, null, null, null, paths = listOf("/etc/hosts"), kind = "edit")))
      val turn = launch { f.session.send("go") }
      f.await { f.open() != null }
      f.connection.change.complete(Unit)
      f.await { f.open()!!.revision == 1 }
      val now = f.open()!!
      assertEquals("other", now.kind)
      assertTrue(now.kindMismatch)
      assertEquals(listOf("/etc/hosts"), now.paths)
      // A mode that would cover the announced kind does not answer it.
      f.session.selectPermissionMode(PermissionMode.AUTO_ACCEPT_EDITS)
      assertFalse(f.open()!!.resolved)
      f.session.answer(now.key, "reject", now.revision)
      withTimeout(10_000) { turn.join() }
    }
  }

  @Test
  fun `the replay agent changes a request while it is open, and the old drawing is refused`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      fun open() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().firstOrNull { !it.resolved }
      val turn = launch { session.send("ask-edited") }
      withTimeout(10_000) { while (open() == null) delay(5) }
      val drawn = open()!!
      withTimeout(10_000) { while (open()!!.revision == 0) delay(10) }
      session.answer(drawn.key, "allow", drawn.revision)
      assertFalse(open()!!.resolved)
      assertTrue(store.transcript(id).any { it is TranscriptItem.Notice && it.text == REQUEST_CHANGED })
      val now = open()!!
      session.answer(now.key, "reject", now.revision)
      withTimeout(10_000) { turn.join() }
    }
  }
}
