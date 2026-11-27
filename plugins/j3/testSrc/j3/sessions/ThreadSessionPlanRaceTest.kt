package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.PermissionChoice
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** The thread's mode while a plan is accepted and something else happens in the same moment: a pick, a cancel, a Stop. */
class ThreadSessionPlanRaceTest {
  private val modes = mapOf(
    PermissionMode.PLAN to "plan", PermissionMode.SUPERVISED to "ask", PermissionMode.AUTO_ACCEPT_EDITS to "edits",
    PermissionMode.AUTO to "auto", PermissionMode.FULL_ACCESS to "bypass",
  )

  /**
   * Asks for a plan review and waits for its answer or a cancel. Records, in order, every answer it gets, every mode
   * it is put in, and the cancel.
   */
  private class Reviews(
    /** An answer on its way to the agent waits for this. */
    val holdDelivery: CompletableDeferred<Unit>? = null,
    /** False: every answer finds the agent's request gone. */
    val delivers: Boolean = true,
    /** A mode switch after the first one completes only when the plan was answered. */
    val switchWaitsForAnswer: Boolean = false,
  ) : AgentConnection {
    val told = CopyOnWriteArrayList<String>()
    val modes = CopyOnWriteArrayList<String>()
    val deliveryStarted = CompletableDeferred<Unit>()
    val switchWaiting = CompletableDeferred<Unit>()
    val answered = CompletableDeferred<Unit>()
    private val over = CompletableDeferred<Unit>()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      emit(AgentEvent.ToolCallStarted("p1", "Ready to code?", "switch_mode"))
      emit(AgentEvent.PermissionAsked("r1", "p1", "Ready to code?", listOf(
        PermissionChoice("accept-edits", "Yes, accept edits", allows = true, once = false),
        PermissionChoice("keep", "Keep planning", allows = false, once = true),
      ), toolKind = "switch_mode"))
      over.await()
      emit(AgentEvent.TurnEnded(if ("cancel" in told) "cancelled" else "end_turn"))
    }
    override suspend fun deliverPermission(requestId: String, choiceId: String?): Boolean {
      deliveryStarted.complete(Unit)
      holdDelivery?.await()
      if (!delivers) return false
      told += "answer:$choiceId"
      answered.complete(Unit)
      over.complete(Unit)
      return true
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String): Boolean {
      modes += modeId
      if (switchWaitsForAnswer && modes.size > 1) {
        switchWaiting.complete(Unit)
        answered.await()
      }
      return true
    }
    override suspend fun cancel() { told += "cancel"; over.complete(Unit) }
    override fun close() { answered.complete(Unit); over.complete(Unit) }
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val connection: Reviews) {
    fun mode() = store.get(id)!!.permissionMode
    fun card() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().single()
    suspend fun awaitOpen(): TranscriptItem.Permission = withTimeout(10_000) {
      var p: TranscriptItem.Permission?
      do { p = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().firstOrNull { !it.resolved }; if (p == null) delay(5) } while (p == null)
      p
    }
    suspend fun awaitMode(mode: PermissionMode) = withTimeout(10_000) { while (mode() != mode) delay(5) }
  }

  private fun fixture(background: CoroutineScope, mode: PermissionMode, connection: Reviews): Fixture {
    val agent = AgentDefinition("reviews", "Reviews", modeIds = modes, planOptionModes = mapOf("accept-edits" to PermissionMode.AUTO_ACCEPT_EDITS)) { connection }
    val store = ThreadStore()
    val id = store.create("/repo", agent.id, null, "New thread").id
    store.update(id) { it.copy(permissionMode = mode) }
    return Fixture(store, id, ThreadSession(id, store, agent, background), connection)
  }

  @Test
  fun `a stricter mode picked while the acceptance of a plan is failing stays - the mode from before the plan does not come back`() = withTempHome {
    agentTest { background ->
      val hold = CompletableDeferred<Unit>()
      val f = fixture(background, PermissionMode.FULL_ACCESS, Reviews(holdDelivery = hold, delivers = false))
      val turn = launch { f.session.send("go") }
      val open = f.awaitOpen()
      val accepting = launch(Dispatchers.Default) { f.session.answer(open.key, "accept-edits") }
      try {
        withTimeout(10_000) { f.connection.deliveryStarted.await() }
        assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode())
        val picking = launch(Dispatchers.Default) { f.session.selectPermissionMode(PermissionMode.SUPERVISED) }
        f.awaitMode(PermissionMode.SUPERVISED)
        hold.complete(Unit)
        withTimeout(10_000) { accepting.join(); picking.join() }
      }
      finally {
        hold.complete(Unit)
      }
      assertEquals(PermissionMode.SUPERVISED, f.mode())
      assertEquals("ask", f.connection.modes.last())
      assertEquals(listOf<Any?>(true, null), f.card().let { listOf(it.resolved, it.chosenId) })
      f.session.stop()
      withTimeout(10_000) { turn.join() }
      assertEquals(PermissionMode.SUPERVISED, f.mode())
    }
  }

  @Test
  fun `a stricter mode picked in the moment the acceptance of a plan fails is the mode of the thread and of the agent`() = withTempHome {
    agentTest { background ->
      repeat(40) { round ->
        val f = fixture(background, PermissionMode.FULL_ACCESS, Reviews(delivers = false))
        val turn = launch { f.session.send("go") }
        val open = f.awaitOpen()
        val accepting = launch(Dispatchers.Default) { f.session.answer(open.key, "accept-edits") }
        val picking = launch(Dispatchers.Default) { f.session.selectPermissionMode(PermissionMode.SUPERVISED) }
        withTimeout(10_000) { accepting.join(); picking.join() }
        assertEquals(PermissionMode.SUPERVISED, f.mode(), "round $round")
        assertEquals("ask", f.connection.modes.last(), "round $round: ${f.connection.modes}")
        f.session.stop()
        withTimeout(10_000) { turn.join() }
      }
    }
  }

  @Test
  fun `an acceptance cut off on its way to the agent leaves the thread in the mode it had`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.AUTO, Reviews(holdDelivery = CompletableDeferred()))
      f.session.selectPermissionMode(PermissionMode.PLAN)
      val turn = launch { f.session.send("go") }
      val open = f.awaitOpen()
      val accepting = launch(Dispatchers.Default) { f.session.answer(open.key, "accept-edits") }
      withTimeout(10_000) { f.connection.deliveryStarted.await() }
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode())
      withTimeout(10_000) { accepting.cancelAndJoin() }
      assertEquals(PermissionMode.PLAN to PermissionMode.AUTO, f.store.get(f.id)!!.let { it.permissionMode to it.modeBeforePlan })
      assertEquals(listOf<Any?>(true, null), f.card().let { listOf(it.resolved, it.chosenId) })
      f.session.stop()
      withTimeout(10_000) { turn.join() }
      assertEquals(PermissionMode.PLAN, f.mode())
      assertEquals("plan", f.connection.modes.last())
    }
  }

  @Test
  fun `an acceptance cut off after the user picked another mode leaves the mode the user picked`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.FULL_ACCESS, Reviews(holdDelivery = CompletableDeferred()))
      val turn = launch { f.session.send("go") }
      val open = f.awaitOpen()
      val accepting = launch(Dispatchers.Default) { f.session.answer(open.key, "accept-edits") }
      withTimeout(10_000) { f.connection.deliveryStarted.await() }
      val picking = launch(Dispatchers.Default) { f.session.selectPermissionMode(PermissionMode.SUPERVISED) }
      f.awaitMode(PermissionMode.SUPERVISED)
      withTimeout(10_000) { accepting.cancelAndJoin(); picking.join() }
      assertEquals(PermissionMode.SUPERVISED, f.mode())
      f.session.stop()
      withTimeout(10_000) { turn.join() }
    }
  }

  @Test
  fun `an agent that finishes a mode switch only when its plan is answered does not hang the answer`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.PLAN, Reviews(switchWaitsForAnswer = true))
      val turn = background.launch { f.session.send("go") }
      val open = f.awaitOpen()
      val picking = background.launch { f.session.selectPermissionMode(PermissionMode.FULL_ACCESS) }
      try {
        withTimeout(10_000) { f.connection.switchWaiting.await() }
        withTimeout(5_000) { f.session.answer(open.key, "accept-edits") }
        withTimeout(10_000) { picking.join(); turn.join() }
      }
      finally {
        // Whatever went wrong, the agent lets go, so nothing is left hanging behind the test.
        f.connection.close()
      }
      // The answer is the user's later word, and the agent ends up in the mode the thread shows.
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode())
      assertEquals(listOf("answer:accept-edits"), f.connection.told.toList())
      assertEquals("edits", f.connection.modes.last(), f.connection.modes.toString())
    }
  }

  @Test
  fun `Stop pressed while an acceptance waits to write the mode - nothing is delivered and the plan is shown as dismissed`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.PLAN, Reviews())
      val turn = launch { f.session.send("go") }
      val open = f.awaitOpen()
      // Somebody else is writing the mode: the acceptance passes its first look at Stop and then waits here.
      f.session.modeLock.lock()
      val accepting = launch(Dispatchers.Default) { f.session.answer(open.key, "accept-edits") }
      val stopping = launch(Dispatchers.Default) { delay(150); f.session.stop() }
      try {
        withTimeout(10_000) { while (!f.session.stopIsRequested) delay(5) }
      }
      finally {
        f.session.modeLock.unlock()
      }
      withTimeout(10_000) { accepting.join(); stopping.join(); turn.join() }
      assertEquals(listOf("cancel"), f.connection.told.toList())
      assertEquals(listOf<Any?>(true, null), f.card().let { listOf(it.resolved, it.chosenId) })
      assertEquals(PermissionMode.PLAN, f.mode())
    }
  }

  @Test
  fun `Stop and the acceptance of a plan in the same moment - accepted and delivered before the stop, or refused and the mode as it was`() = withTempHome {
    agentTest { background ->
      repeat(40) { round ->
        val f = fixture(background, PermissionMode.PLAN, Reviews())
        val turn = launch { f.session.send("go") }
        val open = f.awaitOpen()
        val accepting = launch(Dispatchers.Default) { f.session.answer(open.key, "accept-edits") }
        val stopping = launch(Dispatchers.Default) { f.session.stop() }
        withTimeout(10_000) { accepting.join(); stopping.join(); turn.join() }
        val told = f.connection.told.toList()
        val card = f.card()
        assertTrue(card.resolved, "round $round")
        if ("answer:accept-edits" in told) {
          assertEquals("accept-edits", card.chosenId, "round $round: $told")
          assertTrue("cancel" !in told || told.indexOf("answer:accept-edits") < told.indexOf("cancel"), "round $round: $told")
          assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.mode(), "round $round")
        }
        else {
          assertEquals(null, card.chosenId, "round $round: $told")
          assertEquals(PermissionMode.PLAN, f.mode(), "round $round")
        }
      }
    }
  }
}
