package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.PermissionChoice
import j3.agents.QuestionField
import j3.agents.QuestionOption
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.permissions.PermissionMode
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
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

/** The time the rounds of the stop-and-answer test may take together, in nanoseconds. */
private const val ROUNDS_BUDGET_NANOS = 10_000_000_000L

class ThreadSessionQuestionTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun thread() = store.get(id)!!
    fun questions() = store.transcript(id).filterIsInstance<TranscriptItem.Question>()
    fun messages() = store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().map { it.text }
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    suspend fun awaitOpenQuestion(): TranscriptItem.Question = withTimeout(10_000) {
      var open: TranscriptItem.Question?
      do { open = questions().firstOrNull { !it.resolved }; if (open == null) delay(10) } while (open == null)
      // Shown and waited on: the state follows the item by a moment.
      while (thread().state != ThreadState.WAITING) delay(10)
      open
    }
    suspend fun awaitIdle() = withTimeout(10_000) { while (thread().state != ThreadState.IDLE || session.queued.value.isNotEmpty()) delay(10) }
    /** What Replay's side of the conversation was answered with. */
    suspend fun awaitOutcome(): String = withTimeout(10_000) {
      var outcome: String?
      do { outcome = thread().sessionId?.let { ReplayAgent.questionOutcomes[it] }; if (outcome == null) delay(10) } while (outcome == null)
      outcome
    }
  }

  private fun fixture(background: CoroutineScope, agent: AgentDefinition = AgentDefinitions.replay): Fixture {
    val store = ThreadStore()
    // A folder of j3's own: a thread there has no snapshots. A thread in "/tmp" snapshots every file of the machine's /tmp at each turn.
    val id = store.create(j3.threads.Scratch.newFolder(id = java.util.UUID.randomUUID().toString()).toString(), agent.id, null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, agent, background))
  }

  // --- with the Replay agent: through the protocol, end to end --------------------------------------------------------

  @Test
  fun `a question waits for the user and the agent gets exactly the answer`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("question") }
      val open = f.awaitOpenQuestion()
      assertEquals("Which date library should the new code use?", open.message)
      val field = open.fields.single()
      assertEquals("question_0", field.id)
      assertEquals(listOf("java.time.Instant", "kotlinx-datetime", "joda"), field.options.map { it.value })
      assertTrue(field.freeText && field.required && !field.multiple)
      assertEquals(ThreadState.WAITING, f.thread().state)
      assertTrue(f.thread().question, "the thread must count as a question, not as an approval")
      val answers = mapOf("question_0" to listOf("joda"))
      f.session.answerQuestion(open.key, answers)
      turn.join()
      val item = f.questions().single()
      assertTrue(item.resolved)
      assertFalse(item.dismissed)
      assertEquals(answers, item.answers)
      assertEquals("You answered: question_0 = joda", f.messages().last())
      assertEquals("accept", f.awaitOutcome())
      assertEquals(ThreadState.IDLE, f.thread().state)
      assertFalse(f.thread().question)
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
      // The answered question is on disk as it is in memory.
      assertEquals(listOf(item), ThreadStore().transcript(f.id).filterIsInstance<TranscriptItem.Question>())
    }
  }

  // --- Answer and build, Answer and keep planning ------------------------------------------------------------------------

  /** A thread that was in [before], went to Plan mode, and waits at the question of the scenario `plan-question`. */
  private suspend fun CoroutineScope.planning(f: Fixture, before: PermissionMode?): Pair<kotlinx.coroutines.Job, TranscriptItem.Question> {
    if (before != null) f.session.selectPermissionMode(before)
    f.session.selectPermissionMode(PermissionMode.PLAN)
    val turn = launch { f.session.send("plan-question") }
    return turn to f.awaitOpenQuestion()
  }
  private suspend fun Fixture.modeAtAnswer(): String = withTimeout(10_000) {
    var mode: String?
    do { mode = thread().sessionId?.let { ReplayAgent.questionModes[it] }; if (mode == null) delay(10) } while (mode == null)
    mode
  }

  @Test
  fun `Answer and build leaves Plan mode for the mode before, and the agent is in it before it has the answer`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val (turn, open) = planning(f, PermissionMode.AUTO_ACCEPT_EDITS)
      assertEquals(PermissionMode.PLAN to PermissionMode.AUTO_ACCEPT_EDITS, f.thread().permissionMode to f.thread().modeBeforePlan)
      // The scenario of the board: a step list of four, and three options with a second line each.
      // The agent's request arrives on its own way: the step list sent before it may be written a moment after the question.
      withTimeout(10_000) { while (f.store.transcript(f.id).none { it is TranscriptItem.Plan }) delay(10) }
      assertEquals(listOf(4), f.store.transcript(f.id).filterIsInstance<TranscriptItem.Plan>().map { it.entries.size })
      assertEquals(listOf("Simplest. The plan as written.", "Needs a size limit. Adds a step.", "The agent reads it itself."), open.fields.single().options.map { it.description })
      f.session.answerAndBuild(open.key, mapOf("question_0" to listOf("refuse")))
      turn.join()
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS to null, f.thread().permissionMode to f.thread().modeBeforePlan)
      // Replay's own mode for Accept edits, at the moment the answer reached it.
      assertEquals("edits", f.modeAtAnswer())
      assertEquals("You answered: question_0 = refuse", f.messages().last())
      assertTrue(f.questions().single().let { it.resolved && !it.dismissed })
    }
  }

  @Test
  fun `with no mode known from before, Answer and build goes to Supervised`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.PLAN, modeBeforePlan = null) }
      val turn = launch { f.session.send("plan-question") }
      val open = f.awaitOpenQuestion()
      f.session.answerAndBuild(open.key, mapOf("question_0" to listOf("mention")))
      turn.join()
      assertEquals(PermissionMode.SUPERVISED, f.thread().permissionMode)
      assertEquals("ask", f.modeAtAnswer())
    }
  }

  @Test
  fun `Answer, keep planning answers and leaves the mode as it is`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val (turn, open) = planning(f, PermissionMode.AUTO_ACCEPT_EDITS)
      f.session.answerQuestion(open.key, mapOf("question_0" to listOf("attach-all")))
      turn.join()
      assertEquals(PermissionMode.PLAN to PermissionMode.AUTO_ACCEPT_EDITS, f.thread().permissionMode to f.thread().modeBeforePlan)
      assertEquals("plan", f.modeAtAnswer())
      assertEquals("You answered: question_0 = attach-all", f.messages().last())
    }
  }

  @Test
  fun `Answer and build after Stop answers nothing`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val (turn, open) = planning(f, PermissionMode.AUTO_ACCEPT_EDITS)
      f.session.stop()
      f.session.answerAndBuild(open.key, mapOf("question_0" to listOf("refuse")))
      turn.join()
      val item = f.questions().single()
      assertNull(item.answers)
      assertTrue(f.messages().none { it.startsWith("You answered") })
    }
  }

  @Test
  fun `Answer and build does not answer when the agent did not take the mode`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val (turn, open) = planning(f, PermissionMode.AUTO_ACCEPT_EDITS)
      // The agent refuses every switch of its mode from here on.
      val probe = ReplayAgent.ModeProbe().also { it.refusal = "no such mode"; it.release.complete(Unit) }
      ReplayAgent.modeProbes[f.thread().sessionId!!] = probe
      try {
        f.session.answerAndBuild(open.key, mapOf("question_0" to listOf("refuse")))
        // The agent is where it was, in its plan mode: it was not given an answer to go on with, and it is told no mode again.
        assertEquals(listOf("edits"), probe.asked.toList())
        assertFalse(f.questions().single().resolved)
        assertTrue(f.messages().none { it.startsWith("You answered") })
        // The thread shows the mode the agent is really in, with the mode from before kept for the next try.
        assertEquals(PermissionMode.PLAN to PermissionMode.AUTO_ACCEPT_EDITS, f.thread().permissionMode to f.thread().modeBeforePlan)
        // The card of the question says so, in one line, and the conversation gets no notice of a mode that did not stay.
        assertEquals(BuildRefused(open.key, "The agent did not leave Plan mode; nothing was answered"), f.session.buildRefused.value)
        assertEquals(emptyList<String>(), f.notices().filter { "could not be switched" in it })
      }
      finally {
        ReplayAgent.modeProbes.remove(f.thread().sessionId!!)
      }
      // A second press, with an agent that takes the mode now, is a new try: the line goes, and the answer goes in the mode from before.
      f.session.answerAndBuild(open.key, mapOf("question_0" to listOf("refuse")))
      assertNull(f.session.buildRefused.value)
      assertFalse(f.session.answerQuestion(open.key, mapOf("question_0" to listOf("refuse"))))
      turn.join()
      assertEquals("edits", f.modeAtAnswer())
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS to null, f.thread().permissionMode to f.thread().modeBeforePlan)
    }
  }

  @Test
  fun `a question that Answer and build did not answer loses its line when it is answered to keep planning`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val (turn, open) = planning(f, null)
      val probe = ReplayAgent.ModeProbe().also { it.refusal = "no such mode"; it.release.complete(Unit) }
      ReplayAgent.modeProbes[f.thread().sessionId!!] = probe
      try {
        f.session.answerAndBuild(open.key, mapOf("question_0" to listOf("refuse")))
      }
      finally {
        ReplayAgent.modeProbes.remove(f.thread().sessionId!!)
      }
      assertEquals(open.key, f.session.buildRefused.value?.key)
      assertEquals(PermissionMode.PLAN to PermissionMode.SUPERVISED, f.thread().permissionMode to f.thread().modeBeforePlan)
      // The question still waits, and an answer that is given reaches the agent, in the plan mode it is in.
      assertTrue(f.session.answerQuestion(open.key, mapOf("question_0" to listOf("refuse"))))
      assertNull(f.session.buildRefused.value)
      turn.join()
      assertEquals("plan", f.modeAtAnswer())
    }
  }

  @Test
  fun `Answer and build goes on in the session when the tab that asked for it is closed after the switch began`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val (turn, open) = planning(f, PermissionMode.AUTO_ACCEPT_EDITS)
      val probe = ReplayAgent.ModeProbe()
      ReplayAgent.modeProbes[f.thread().sessionId!!] = probe
      val tab = CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
      try {
        // The press, as the tab makes it. The agent takes its time over the switch, and the tab is closed meanwhile.
        tab.launch { f.session.answerAndBuildInSession(open.key, mapOf("question_0" to listOf("refuse"))) }
        withTimeout(10_000) { probe.reached.await() }
        tab.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin()
        probe.release.complete(Unit)
        withTimeout(10_000) { turn.join() }
      }
      finally {
        probe.release.complete(Unit)
        ReplayAgent.modeProbes.remove(f.thread().sessionId!!)
        tab.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
      }
      // Both halves happened: the thread left Plan mode, and the agent got the answer in the mode from before.
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.thread().permissionMode)
      assertEquals("edits", f.modeAtAnswer())
      assertTrue(f.questions().single().let { it.resolved && !it.dismissed })
    }
  }

  @Test
  fun `a mode picked while Answer and build is under way waits for it - the answer goes in the mode of the build, then the pick holds`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val (turn, open) = planning(f, PermissionMode.AUTO_ACCEPT_EDITS)
      // The agent takes its time over the switch. Meanwhile the user goes back to Plan.
      val probe = ReplayAgent.ModeProbe()
      ReplayAgent.modeProbes[f.thread().sessionId!!] = probe
      val build = launch { f.session.answerAndBuild(open.key, mapOf("question_0" to listOf("refuse"))) }
      try {
        withTimeout(10_000) { probe.reached.await() }
        val back = launch { f.session.selectPermissionMode(PermissionMode.PLAN) }
        // The pick does not get between the switch and the answer: while the agent is asked, the thread shows the mode of the build.
        delay(300)
        assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.thread().permissionMode)
        assertFalse(f.questions().single().resolved)
        probe.release.complete(Unit)
        build.join()
        // The build is whole: the agent has its answer, given in the mode from before.
        assertTrue(f.questions().single().let { it.resolved && !it.dismissed })
        assertEquals("edits", f.modeAtAnswer())
        back.join()
      }
      finally {
        probe.release.complete(Unit)
        ReplayAgent.modeProbes.remove(f.thread().sessionId!!)
      }
      // Then the pick: the thread plans, as the user said last, and remembers the mode it came from.
      assertEquals(PermissionMode.PLAN to PermissionMode.AUTO_ACCEPT_EDITS, f.thread().permissionMode to f.thread().modeBeforePlan)
      assertEquals(listOf("edits", "plan"), probe.asked.toList())
      assertNull(f.session.buildRefused.value)
      turn.join()
    }
  }

  @Test
  fun `Answer and build in a thread that is not in Plan mode changes nothing and answers nothing`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("plan-question") }
      val open = f.awaitOpenQuestion()
      f.session.answerAndBuild(open.key, mapOf("question_0" to listOf("refuse")))
      assertEquals(PermissionMode.SUPERVISED, f.thread().permissionMode)
      assertFalse(f.questions().single().resolved)
      f.session.answerQuestion(open.key, mapOf("question_0" to listOf("refuse")))
      turn.join()
    }
  }

  @Test
  fun `a thread that starts to wait for a question is never seen waiting for an approval`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      // Every version of the thread, as whoever watches the store for changes sees it.
      val seen = CopyOnWriteArrayList<Pair<ThreadState, Boolean>>()
      background.launch(kotlinx.coroutines.Dispatchers.Unconfined) { f.store.changes.collect { f.store.get(f.id)?.let { thread -> seen += thread.state to thread.question } } }
      val turn = launch { f.session.send("question") }
      val open = f.awaitOpenQuestion()
      withTimeout(10_000) { while (!f.thread().question) delay(10) }
      f.session.answerQuestion(open.key, mapOf("question_0" to listOf("joda")))
      turn.join()
      assertEquals(ThreadState.WAITING to true, seen.first { it.first == ThreadState.WAITING }, "a question must not look like an approval first: $seen")
    }
  }

  @Test
  fun `an answer in the user's own words goes to the field the agent has for it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("question") }
      val open = f.awaitOpenQuestion()
      assertEquals("question_0_custom", open.fields.single().freeTextId)
      f.session.answerQuestion(open.key, mapOf("question_0_custom" to listOf("Joda, the old one")))
      turn.join()
      assertEquals("You answered: question_0_custom = Joda, the old one", f.messages().last())
    }
  }

  @Test
  fun `two questions are answered together, one with several choices`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("two-questions") }
      val open = f.awaitOpenQuestion()
      assertEquals(listOf("question_0" to false, "question_1" to true), open.fields.map { it.id to it.multiple })
      f.session.answerQuestion(open.key, mapOf("question_0" to listOf("joda"), "question_1" to listOf("jvm", "js")))
      turn.join()
      assertEquals("You answered: question_0 = joda; question_1 = jvm, js", f.messages().last())
    }
  }

  @Test
  fun `dismissing a question cancels it at the agent`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("question") }
      val open = f.awaitOpenQuestion()
      f.session.answerQuestion(open.key, null)
      turn.join()
      val item = f.questions().single()
      assertTrue(item.resolved && item.dismissed)
      assertNull(item.answers)
      assertEquals("cancel", f.awaitOutcome())
      assertEquals("No answer, so nothing was changed.", f.messages().last())
    }
  }

  @Test
  fun `stop with an open question dismisses it and the agent is not answered`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("question") }
      f.awaitOpenQuestion()
      f.session.stop()
      turn.join()
      val item = f.questions().single()
      assertTrue(item.resolved && item.dismissed)
      assertNull(item.answers)
      // The agent's turn is torn down by the cancel, so it may never see the outcome; it must not see an answer.
      delay(200)
      assertTrue(ReplayAgent.questionOutcomes[f.thread().sessionId] in setOf(null, "cancel"))
      assertTrue(f.messages().none { it.startsWith("You answered") })
      assertEquals(ThreadState.IDLE, f.thread().state)
      assertFalse(f.thread().question)
      assertEquals(TurnOutcome.STOPPED, f.thread().outcome)
    }
  }

  @Test
  fun `a notice from the connection is written as a quiet line and the turn goes on`() = withTempHome {
    agentTest { background ->
      val connection = Asks(after = {
        emit(AgentEvent.Notice("Declined."))
        emit(AgentEvent.MessageChunk("Going on."))
        emit(AgentEvent.TurnEnded("end_turn"))
      })
      val f = asking(background, connection)
      f.session.send("ask")
      val notice = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().single()
      assertEquals("Declined." to false, notice.text to notice.isError)
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }

  // --- with an agent that records what it is told ---------------------------------------------------------------------

  private val fields = listOf(QuestionField("q", "Which?", options = listOf(QuestionOption("a", "A"), QuestionOption("b", "B")), required = true))

  /**
   * Asks a question, then does [after]. Records everything it is answered: a null answer is a cancel.
   * [cancelled] completes when the session cancels the turn or closes the connection.
   */
  private inner class Asks(
    val withPermission: Boolean = false,
    val autoAnswerSeconds: Long? = null,
    val after: suspend FlowCollector<AgentEvent>.(cancelled: CompletableDeferred<Unit>) -> Unit = { cancelled ->
      cancelled.await()
      emit(AgentEvent.TurnEnded("cancelled"))
    },
    /** The modes of its own that it does not take. */
    val refuses: Set<String> = emptySet(),
    /** When given: a switch of its mode waits here, after [modeReached]. */
    val modeGate: CompletableDeferred<Unit>? = null,
  ) : AgentConnection {
    val modeReached = CompletableDeferred<Unit>()
    /** What it was told, in order: `mode:x`, `question`, `permission:choice`. */
    val order = CopyOnWriteArrayList<String>()
    val answered = CopyOnWriteArrayList<Pair<String, Map<String, List<String>>?>>()
    val permissions = CopyOnWriteArrayList<Pair<String, String?>>()
    val cancelled = CompletableDeferred<Unit>()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      if (text == "ask") {
        if (withPermission) {
          emit(AgentEvent.ToolCallStarted("t1", "Run make", "execute"))
          emit(AgentEvent.PermissionAsked("r1", "t1", "Run it?", listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))))
        }
        emit(AgentEvent.QuestionAsked("q1", null, "Which one?", fields, autoAnswerSeconds))
        after(cancelled)
      }
      else {
        emit(AgentEvent.MessageChunk("answer to $text"))
        emit(AgentEvent.TurnEnded("end_turn"))
      }
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) { permissions += requestId to choiceId; order += "permission:$choiceId" }
    override suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) { answered += requestId to answers; order += "question" }
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String): Boolean {
      // Not on the way into its plan mode, at the start of the thread.
      if (modeId != "plan") {
        modeReached.complete(Unit)
        modeGate?.await()
      }
      order += "mode:$modeId"
      return modeId !in refuses
    }
    override suspend fun cancel() { cancelled.complete(Unit) }
    override fun close() { cancelled.complete(Unit) }
  }

  /** A thread of [connection], which has modes of its own, that plans, came from Full access, and waits with a request to run a command and a question both open. */
  private suspend fun CoroutineScope.planningWithARequest(background: CoroutineScope, connection: Asks): Triple<Fixture, kotlinx.coroutines.Job, TranscriptItem.Question> {
    val modes = mapOf(PermissionMode.PLAN to "plan", PermissionMode.SUPERVISED to "ask", PermissionMode.FULL_ACCESS to "full")
    val f = fixture(background, AgentDefinition("asks", "Asks", modeIds = modes) { connection })
    f.store.update(f.id) { it.copy(permissionMode = PermissionMode.PLAN, modeBeforePlan = PermissionMode.FULL_ACCESS) }
    val turn = launch { f.session.send("ask") }
    val open = f.awaitOpenQuestion()
    return Triple(f, turn, open)
  }

  @Test
  fun `a mode the agent refused for Answer and build approves nothing that waits`() = withTempHome {
    agentTest { background ->
      val connection = Asks(withPermission = true, refuses = setOf("full"))
      val (f, turn, open) = planningWithARequest(background, connection)
      f.session.answerAndBuild(open.key, mapOf("q" to listOf("a")))
      // The agent plans still: the request to run a command waits for the user, as it did, and the question is open.
      assertEquals(emptyList<Pair<String, String?>>(), connection.permissions.toList())
      assertEquals(emptyList<Pair<String, Map<String, List<String>>?>>(), connection.answered.toList())
      assertEquals(PermissionMode.PLAN to PermissionMode.FULL_ACCESS, f.thread().permissionMode to f.thread().modeBeforePlan)
      assertEquals(open.key, f.session.buildRefused.value?.key)
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `Answer and build gives the answer first, and only then lets the new mode decide what else waits`() = withTempHome {
    agentTest { background ->
      val connection = Asks(withPermission = true)
      val (f, turn, open) = planningWithARequest(background, connection)
      f.session.answerAndBuild(open.key, mapOf("q" to listOf("a")))
      withTimeout(10_000) { while (connection.permissions.isEmpty()) delay(10) }
      assertEquals(listOf("mode:full", "question", "permission:allow"), connection.order.filter { it != "mode:plan" })
      assertEquals(PermissionMode.FULL_ACCESS, f.thread().permissionMode)
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `an answer to keep planning that is pressed while Answer and build is under way waits, and finds the question answered`() = withTempHome {
    agentTest { background ->
      val gate = CompletableDeferred<Unit>()
      val connection = Asks(modeGate = gate)
      val (f, turn, open) = planningWithARequest(background, connection)
      val build = launch { f.session.answerAndBuild(open.key, mapOf("q" to listOf("a"))) }
      withTimeout(10_000) { connection.modeReached.await() }
      val other = kotlinx.coroutines.CompletableDeferred<Boolean>()
      launch { other.complete(f.session.answerQuestion(open.key, mapOf("q" to listOf("b")))) }
      // The thread shows the mode of the build already: no answer goes to an agent that plans still.
      delay(300)
      assertEquals(emptyList<Pair<String, Map<String, List<String>>?>>(), connection.answered.toList())
      gate.complete(Unit)
      build.join()
      assertFalse(withTimeout(10_000) { other.await() })
      assertEquals(listOf<Pair<String, Map<String, List<String>>?>>("q1" to mapOf("q" to listOf("a"))), connection.answered.toList())
      assertEquals(PermissionMode.FULL_ACCESS, f.thread().permissionMode)
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `Answer and build that is cut off while the agent is told the mode leaves the thread planning`() = withTempHome {
    agentTest { background ->
      val connection = Asks(modeGate = CompletableDeferred())
      val (f, turn, open) = planningWithARequest(background, connection)
      val build = launch { f.session.answerAndBuild(open.key, mapOf("q" to listOf("a"))) }
      withTimeout(10_000) { connection.modeReached.await() }
      assertEquals(PermissionMode.FULL_ACCESS, f.thread().permissionMode)
      build.cancelAndJoin()
      // Not left in a mode that no answer went with.
      assertEquals(PermissionMode.PLAN to PermissionMode.FULL_ACCESS, f.thread().permissionMode to f.thread().modeBeforePlan)
      assertEquals(emptyList<Pair<String, Map<String, List<String>>?>>(), connection.answered.toList())
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `a mode the agent wrote itself while Answer and build waited for it stands - the build that failed takes back only its own writing`() = withTempHome {
    agentTest { background ->
      val gate = CompletableDeferred<Unit>()
      val says = CompletableDeferred<Unit>()
      // Asked to leave its plan mode, the agent says that it plans, and only then answers that it took the other mode.
      val connection = Asks(modeGate = gate, after = { cancelled ->
        says.await()
        emit(AgentEvent.ModeChanged("plan"))
        cancelled.await()
        emit(AgentEvent.TurnEnded("cancelled"))
      })
      val (f, turn, open) = planningWithARequest(background, connection)
      val build = launch { f.session.answerAndBuild(open.key, mapOf("q" to listOf("a"))) }
      withTimeout(10_000) { connection.modeReached.await() }
      assertEquals(PermissionMode.FULL_ACCESS, f.thread().permissionMode)
      says.complete(Unit)
      // The thread follows the agent into planning: that writing is the agent's, made after the build's.
      withTimeout(10_000) { while (f.thread().permissionMode != PermissionMode.PLAN) delay(10) }
      val toldBefore = connection.order.toList()
      gate.complete(Unit)
      build.join()
      // The build did not answer: the thread shows another mode than the one it wrote.
      assertEquals(emptyList<Pair<String, Map<String, List<String>>?>>(), connection.answered.toList())
      assertEquals(open.key, f.session.buildRefused.value?.key)
      // And it took nothing back: the mode is the one the agent wrote, with what that writing kept as the mode from before.
      assertEquals(PermissionMode.PLAN to PermissionMode.FULL_ACCESS, f.thread().permissionMode to f.thread().modeBeforePlan)
      // The agent, which took the mode of the build after it said it plans, is told once the mode the thread shows.
      // A build that took the writing for its own would write the mode again, and tell it a second time.
      assertEquals(toldBefore + "mode:full" + "mode:plan", connection.order.toList())
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `a question that was closed while Answer and build waited gets no line that it was not answered`() = withTempHome {
    agentTest { background ->
      val gate = CompletableDeferred<Unit>()
      val connection = Asks(modeGate = gate)
      val (f, turn, open) = planningWithARequest(background, connection)
      val build = launch { f.session.answerAndBuild(open.key, mapOf("q" to listOf("a"))) }
      withTimeout(10_000) { connection.modeReached.await() }
      // Stop closes the question while the agent is still asked for the mode.
      f.session.stop()
      withTimeout(10_000) { while (!f.questions().single().resolved) delay(10) }
      gate.complete(Unit)
      build.join()
      turn.join()
      // Nothing was answered, the thread plans again, and the card that is gone is given no line.
      assertEquals(listOf<Pair<String, Map<String, List<String>>?>>("q1" to null), connection.answered.toList())
      assertTrue(f.questions().single().dismissed)
      assertEquals(PermissionMode.PLAN to PermissionMode.FULL_ACCESS, f.thread().permissionMode to f.thread().modeBeforePlan)
      assertNull(f.session.buildRefused.value)
    }
  }

  @Test
  fun `an agent that never says whether it took the mode does not hold the question for ever`() = withTempHome {
    agentTest { background ->
      val connection = Asks(modeGate = CompletableDeferred())
      val (f, turn, open) = planningWithARequest(background, connection)
      f.session.buildSwitchWaitMs = 300
      withTimeout(10_000) { f.session.answerAndBuild(open.key, mapOf("q" to listOf("a"))) }
      // As for a mode it refused: the thread plans, the question is open and says so, and it can be answered or dismissed.
      assertEquals(PermissionMode.PLAN to PermissionMode.FULL_ACCESS, f.thread().permissionMode to f.thread().modeBeforePlan)
      assertEquals(BuildRefused(open.key, BUILD_REFUSED), f.session.buildRefused.value)
      assertTrue(withTimeout(10_000) { f.session.answerQuestion(open.key, mapOf("q" to listOf("b"))) })
      assertEquals(listOf<Pair<String, Map<String, List<String>>?>>("q1" to mapOf("q" to listOf("b"))), connection.answered.toList())
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `an answer given after Stop was pressed, while the agent is still winding down, is not recorded and not sent`() = withTempHome {
    agentTest { background ->
      // Slow to end its turn after the cancel: the question must already be closed in that time.
      val connection = Asks(after = { cancelled ->
        cancelled.await()
        delay(400)
        emit(AgentEvent.TurnEnded("cancelled"))
      })
      val f = asking(background, connection)
      val turn = launch { f.session.send("ask") }
      val open = f.awaitOpenQuestion()
      f.session.stop()
      assertDismissed(f)
      f.session.answerQuestion(open.key, mapOf("q" to listOf("a")))
      assertEquals(onlyACancel, connection.answered)
      turn.join()
      assertEquals(onlyACancel, connection.answered)
      assertDismissed(f)
    }
  }

  @Test
  fun `a question that arrives after Stop was pressed is cancelled at once and never waits`() = withTempHome {
    agentTest { background ->
      val connection = Asks(after = { cancelled ->
        cancelled.await()
        emit(AgentEvent.QuestionAsked("q2", null, "One more thing?", fields))
        delay(400)
        emit(AgentEvent.TurnEnded("cancelled"))
      })
      val f = asking(background, connection)
      val turn = launch { f.session.send("ask") }
      f.awaitOpenQuestion()
      f.session.stop()
      val late = withTimeout(10_000) {
        var q: TranscriptItem.Question?
        do { q = f.questions().firstOrNull { it.message == "One more thing?" }; if (q == null) delay(5) } while (q == null)
        q
      }
      withTimeout(10_000) { while (connection.answered.size < 2) delay(5) }
      assertEquals(listOf<Pair<String, Map<String, List<String>>?>>("q1" to null, "q2" to null), connection.answered.toList())
      assertTrue(f.questions().all { it.resolved && it.dismissed }, "${f.questions()}")
      assertFalse(f.thread().question)
      f.session.answerQuestion(late.key, mapOf("q" to listOf("a")))
      turn.join()
      assertEquals(2, connection.answered.size)
      assertTrue(connection.answered.all { it.second == null })
    }
  }

  private fun asking(background: CoroutineScope, connection: Asks) = fixture(background, AgentDefinition("asks", "Asks") { connection })

  private val onlyACancel = listOf<Pair<String, Map<String, List<String>>?>>("q1" to null)

  private fun assertDismissed(f: Fixture) {
    val item = f.questions().single()
    assertTrue(item.resolved && item.dismissed, "the question must be shown as dismissed: $item")
    assertNull(item.answers)
    assertFalse(f.thread().question)
  }

  @Test
  fun `a message steered into the turn leaves an open question open, and its answer then reaches the agent once`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("question") }
      val open = f.awaitOpenQuestion()
      assertEquals(true, f.session.canSteer.value)
      f.session.steer(j3.agents.Message("also keep the old getter")).join()
      // Steering does not end the turn, so nothing about the question changes: open, waited on, nothing cancelled.
      assertEquals(listOf(open), f.questions())
      assertEquals(ThreadState.WAITING to true, f.thread().let { it.state to it.question })
      assertEquals(listOf(true), f.store.transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().drop(1).map { it.steer })
      assertNull(ReplayAgent.questionOutcomes[f.thread().sessionId!!])
      f.session.answerQuestion(open.key, mapOf("question_0" to listOf("joda")))
      turn.join()
      assertEquals("accept", f.awaitOutcome())
      val said = f.messages().joinToString(" ")
      assertEquals(1, said.split("You answered: question_0 = joda").size - 1, said)
      assertEquals(1, said.split("[steered: also keep the old getter]").size - 1, said)
      val item = f.questions().single()
      assertTrue(item.resolved && !item.dismissed)
      assertEquals(TurnOutcome.DONE, f.thread().outcome)
    }
  }

  /** Like [Asks], and keeps the order of what it is told: answers, the cancel of the turn, and the close. */
  private inner class Ordered(
    val withPermission: Boolean = false, val slowCancel: CompletableDeferred<Unit>? = null,
    /** False: every answer finds the agent's request gone. */
    val delivers: Boolean = true,
    /** An answer on its way to the agent waits for this. */
    val holdAnswer: CompletableDeferred<Unit>? = null,
    val planReview: Boolean = false,
  ) : AgentConnection {
    val answerStarted = CompletableDeferred<Unit>()
    /** True: an answer fails on its way to the agent. */
    @Volatile var failAnswer = false
    override suspend fun deliverPermission(requestId: String, choiceId: String?): Boolean {
      if (!delivers) return false
      answerPermission(requestId, choiceId)
      return true
    }
    override suspend fun deliverQuestion(requestId: String, answers: Map<String, List<String>>?): Boolean {
      answerStarted.complete(Unit)
      if (answers != null && failAnswer) throw java.io.IOException("the answer did not go")
      if (answers != null) holdAnswer?.await()
      if (!delivers) return false
      answerQuestion(requestId, answers)
      return true
    }
    val told = CopyOnWriteArrayList<String>()
    val cancelling = CompletableDeferred<Unit>()
    private val over = CompletableDeferred<Unit>()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      if (withPermission) {
        emit(AgentEvent.ToolCallStarted("t1", "Run make", if (planReview) "switch_mode" else "execute"))
        emit(AgentEvent.PermissionAsked("r1", "t1", "Run it?", listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))))
      }
      else emit(AgentEvent.QuestionAsked("q1", null, "Which one?", fields))
      over.await()
      emit(AgentEvent.TurnEnded("cancelled"))
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) { told += "permission:$choiceId" }
    override suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) { told += if (answers == null) "question:cancel" else "question:answer" }
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() {
      told += "cancel"
      cancelling.complete(Unit)
      slowCancel?.await()
      over.complete(Unit)
    }
    override fun close() { told += "close"; over.complete(Unit) }
  }

  // --- Task Z.7 ----------------------------------------------------------------------------------------------------

  @Test
  fun `Answer and build whose answer fails on its way leaves the question open, the thread planning, and says so`() = withTempHome {
    agentTest { background ->
      val connection = Ordered()
      connection.failAnswer = true
      val agent = AgentDefinition("ordered", "Ordered", modeIds = mapOf(PermissionMode.PLAN to "plan", PermissionMode.SUPERVISED to "default")) { connection }
      val f = fixture(background, agent)
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.PLAN) }
      val turn = launch { f.session.send("go") }
      val open = f.awaitOpenQuestion()
      f.session.answerAndBuild(open.key, mapOf("q" to listOf("a")))
      // Not answered, and not dismissed: the question waits as before, in Plan mode, and its card says what happened.
      assertEquals(listOf(false, false), f.questions().single().let { listOf(it.resolved, it.dismissed) })
      assertEquals(PermissionMode.PLAN, f.thread().permissionMode)
      assertEquals(BuildRefused(open.key, BUILD_REFUSED), f.session.buildRefused.value)
      assertEquals(ThreadState.WAITING to true, f.thread().state to f.thread().question)
      assertTrue(connection.told.none { it.startsWith("question") }, connection.told.toString())
      // The next press, with an answer that goes: answered once, outside Plan mode.
      connection.failAnswer = false
      f.session.answerAndBuild(open.key, mapOf("q" to listOf("a")))
      assertEquals(listOf(true, false), f.questions().single().let { listOf(it.resolved, it.dismissed) })
      assertEquals(PermissionMode.SUPERVISED, f.thread().permissionMode)
      assertEquals(listOf("question:answer"), connection.told.filter { it.startsWith("question") })
      assertNull(f.session.buildRefused.value)
      f.session.stop()
      turn.join()
    }
  }

  private fun ordered(background: CoroutineScope, connection: Ordered) = fixture(background, AgentDefinition("ordered", "Ordered") { connection })

  private suspend fun Fixture.awaitOpenApproval(): TranscriptItem.Permission = withTimeout(10_000) {
    var p: TranscriptItem.Permission?
    do { p = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().firstOrNull { !it.resolved }; if (p == null) delay(10) } while (p == null)
    while (thread().state != ThreadState.WAITING) delay(5)
    p
  }

  private fun Fixture.approval() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().single()

  @Test
  fun `an answer the agent's request was no longer waiting for is not recorded as given`() = withTempHome {
    agentTest { background ->
      val question = Ordered(delivers = false)
      val f = ordered(background, question)
      val turn = launch { f.session.send("go") }
      f.session.answerQuestion(f.awaitOpenQuestion().key, mapOf("q" to listOf("a")))
      assertDismissed(f)
      f.session.stop()
      turn.join()
      assertTrue("question:answer" !in question.told, question.told.toString())

      val approval = Ordered(withPermission = true, delivers = false)
      val g = ordered(background, approval)
      val second = launch { g.session.send("go") }
      g.session.answer(g.awaitOpenApproval().key, "allow")
      assertEquals(listOf(true, null), g.approval().let { listOf(it.resolved, it.chosenId) })
      g.session.stop()
      second.join()

      // A plan whose acceptance never reached the agent is not accepted: the thread stays in Plan.
      val plan = Ordered(withPermission = true, delivers = false, planReview = true)
      val agent = AgentDefinition("ordered", "Ordered", modeIds = mapOf(PermissionMode.PLAN to "plan", PermissionMode.FULL_ACCESS to "bypass"), planOptionModes = mapOf("allow" to PermissionMode.FULL_ACCESS)) { plan }
      val h = fixture(background, agent)
      h.store.update(h.id) { it.copy(permissionMode = PermissionMode.PLAN) }
      val third = launch { h.session.send("go") }
      h.session.answer(h.awaitOpenApproval().key, "allow")
      assertEquals(listOf(true, null), h.approval().let { listOf(it.resolved, it.chosenId) })
      assertEquals(PermissionMode.PLAN, h.thread().permissionMode)
      h.session.stop()
      third.join()
      assertEquals(PermissionMode.PLAN, h.thread().permissionMode)
    }
  }

  @Test
  fun `a mode answers nothing for the user once Stop was pressed - not a request that comes then, and not one that was open`() = withTempHome {
    agentTest { background ->
      // Open, and the user picks Full access while the stop is on its way.
      val release = CompletableDeferred<Unit>()
      val connection = Ordered(withPermission = true, slowCancel = release)
      val f = ordered(background, connection)
      val turn = launch { f.session.send("go") }
      f.awaitOpenApproval()
      val stopping = launch { f.session.stop() }
      connection.cancelling.await()
      f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      assertEquals(listOf("cancel"), connection.told.toList())
      assertEquals(listOf<Any?>(null, false), f.approval().let { listOf(it.chosenId, it.automatic) })
      release.complete(Unit)
      stopping.join(); turn.join()
      assertEquals(listOf("cancel"), connection.told.toList())
      assertEquals(listOf<Any?>(true, null, false), f.approval().let { listOf(it.resolved, it.chosenId, it.automatic) })

      // Asked only after the stop, in a thread with Full access.
      val told = CopyOnWriteArrayList<String>()
      val cancelled = CompletableDeferred<Unit>()
      val over = CompletableDeferred<Unit>()
      val late = AgentDefinition("late", "Late") {
        object : AgentConnection {
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
          override fun prompt(text: String): Flow<AgentEvent> = flow {
            emit(AgentEvent.MessageChunk("working"))
            cancelled.await()
            emit(AgentEvent.ToolCallStarted("t1", "Run make", "execute"))
            emit(AgentEvent.PermissionAsked("r1", "t1", "Run it?", listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))))
            over.await()
            emit(AgentEvent.TurnEnded("cancelled"))
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) { told += "permission:$choiceId" }
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() { told += "cancel"; cancelled.complete(Unit) }
          override fun close() { over.complete(Unit) }
        }
      }
      val g = fixture(background, late)
      g.store.update(g.id) { it.copy(permissionMode = PermissionMode.FULL_ACCESS) }
      val second = launch { g.session.send("go") }
      withTimeout(10_000) { while (g.messages().isEmpty()) delay(10) }
      g.session.stop()
      withTimeout(10_000) { while (g.store.transcript(g.id).none { it is TranscriptItem.Permission }) delay(10) }
      delay(100)
      // The cancel is said again when the agent shows it is still working; an approval is never said.
      assertTrue(told.isNotEmpty() && told.all { it == "cancel" }, told.toString())
      assertEquals(listOf<Any?>(true, null, false), g.approval().let { listOf(it.resolved, it.chosenId, it.automatic) })
      over.complete(Unit)
      second.join()
    }
  }

  @Test
  fun `closing does not wait for an answer that is stuck on its way to the agent`() = withTempHome {
    agentTest { background ->
      val hold = CompletableDeferred<Unit>()
      val connection = Ordered(holdAnswer = hold)
      val f = ordered(background, connection)
      val turn = launch { f.session.send("go") }
      val open = f.awaitOpenQuestion()
      val answering = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.answerQuestion(open.key, mapOf("q" to listOf("a"))) }
      connection.answerStarted.await()
      val started = System.currentTimeMillis()
      val closing = launch(kotlinx.coroutines.Dispatchers.IO) { f.session.close() }
      try {
        withTimeout(5_000) { closing.join() }
        assertTrue(System.currentTimeMillis() - started < 3_000)
      }
      finally {
        hold.complete(Unit)
      }
      answering.join(); turn.join()
    }
  }

  @Test
  fun `an approval given after Stop was pressed is refused - not sent, not recorded as given, shown as dismissed`() = withTempHome {
    agentTest { background ->
      // The agent takes its time over the cancel: the turn is still running, and stopped, when the answer comes.
      val release = CompletableDeferred<Unit>()
      val connection = Ordered(withPermission = true, slowCancel = release)
      val f = ordered(background, connection)
      val turn = launch { f.session.send("go") }
      val open = withTimeout(10_000) {
        var p: TranscriptItem.Permission?
        do { p = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().firstOrNull { !it.resolved }; if (p == null) delay(10) } while (p == null)
        p
      }
      val stopping = launch { f.session.stop() }
      connection.cancelling.await()
      f.session.answer(open.key, "allow")
      val shown = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().single()
      assertEquals(listOf(true, null, false), listOf(shown.resolved, shown.chosenId, shown.automatic))
      assertEquals(listOf("cancel"), connection.told.toList())
      release.complete(Unit)
      stopping.join()
      turn.join()
      assertEquals(listOf("cancel"), connection.told.toList())
      assertEquals(TurnOutcome.STOPPED, f.thread().outcome)
    }
  }

  @Test
  fun `Stop and an answer in the same moment - the answer is wholly before the stop, or refused`() = withTempHome {
    agentTest { background ->
      // Up to 40 rounds, and no more once the time is used: a round takes as long as the machine is slow, and the test must end before the limit of agentTest.
      val until = System.nanoTime() + ROUNDS_BUDGET_NANOS
      var round = 0
      while (round < 40 && (round < 2 || System.nanoTime() < until)) {
        for (withPermission in listOf(false, true)) {
          val connection = Ordered(withPermission)
          val f = ordered(background, connection)
          val turn = launch { f.session.send("go") }
          val key = withTimeout(10_000) {
            var k: String?
            do {
              k = f.store.transcript(f.id).firstOrNull { (it is TranscriptItem.Question && !it.resolved) || (it is TranscriptItem.Permission && !it.resolved) }?.key
              if (k == null) delay(5)
            } while (k == null)
            while (f.thread().state != ThreadState.WAITING) delay(5)
            k
          }
          val stopping = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.stop() }
          val answering = launch(kotlinx.coroutines.Dispatchers.Default) {
            if (withPermission) f.session.answer(key, "allow") else f.session.answerQuestion(key, mapOf("q" to listOf("a")))
          }
          stopping.join(); answering.join(); turn.join()
          val told = connection.told.toList()
          val answer = if (withPermission) "permission:allow" else "question:answer"
          val item = f.store.transcript(f.id).first { it.key == key }
          val recorded = (item as? TranscriptItem.Question)?.answers != null || (item as? TranscriptItem.Permission)?.chosenId != null
          // Recorded as given exactly when the agent got it, and it got it before it was told to stop.
          assertEquals(recorded, answer in told, "round $round permission=$withPermission: $told / $item")
          if (answer in told) assertTrue(told.indexOf(answer) < told.indexOf("cancel"), "round $round permission=$withPermission: $told")
          assertTrue(told.count { it == answer } <= 1, "round $round: $told")
        }
        round++
      }
    }
  }

  @Test
  fun `closing the session and an answer in the same moment - nothing is recorded as answered that the agent did not get before the close`() = withTempHome {
    agentTest { background ->
      repeat(60) { round ->
        val connection = Ordered()
        val f = ordered(background, connection)
        val turn = launch { f.session.send("go") }
        val open = f.awaitOpenQuestion()
        val closing = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.close() }
        val answering = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.answerQuestion(open.key, mapOf("q" to listOf("a"))) }
        closing.join(); answering.join(); turn.join()
        val told = connection.told.toList()
        val item = f.questions().single()
        assertTrue(item.resolved, "round $round: $item")
        if (item.answers != null) {
          assertTrue("question:answer" in told && told.indexOf("question:answer") < told.indexOf("close"), "round $round: recorded as answered, but the agent was told $told")
        }
        else assertTrue("question:answer" !in told || told.indexOf("question:answer") > told.indexOf("close"), "round $round: dismissed, but the agent got the answer: $told")
      }
    }
  }

  @Test
  fun `stop sends the agent a cancel and never an answer`() = withTempHome {
    agentTest { background ->
      val connection = Asks()
      val f = asking(background, connection)
      val turn = launch { f.session.send("ask") }
      f.awaitOpenQuestion()
      f.session.stop()
      turn.join()
      assertEquals(onlyACancel, connection.answered)
      assertDismissed(f)
    }
  }

  @Test
  fun `send now sends the agent a cancel and never an answer`() = withTempHome {
    agentTest { background ->
      val connection = Asks()
      val f = asking(background, connection)
      launch { f.session.send("ask") }
      f.awaitOpenQuestion()
      val now = f.session.queue("next")
      f.session.sendNow(now.id).join()
      f.awaitIdle()
      assertEquals(onlyACancel, connection.answered)
      assertDismissed(f)
      assertEquals("answer to next", f.messages().last())
    }
  }

  @Test
  fun `an agent that fails with a question open gets a cancel and the question is dismissed`() = withTempHome {
    agentTest { background ->
      val connection = Asks(after = { delay(150); emit(AgentEvent.Failed("Agent process exited (code 1)")) })
      val f = asking(background, connection)
      val turn = launch { f.session.send("ask") }
      f.awaitOpenQuestion()
      turn.join()
      assertEquals(onlyACancel, connection.answered)
      assertDismissed(f)
      assertEquals(TurnOutcome.FAILED, f.thread().outcome)
    }
  }

  @Test
  fun `a turn broken by an exception cancels its open question`() = withTempHome {
    agentTest { background ->
      val connection = Asks(after = { delay(150); throw IllegalStateException("boom") })
      val f = asking(background, connection)
      val turn = launch { try { f.session.send("ask") } catch (_: IllegalStateException) {} }
      f.awaitOpenQuestion()
      turn.join()
      assertEquals(onlyACancel, connection.answered)
      assertDismissed(f)
      assertEquals(ThreadState.IDLE, f.thread().state)
    }
  }

  @Test
  fun `a turn cut off from outside cancels its open question`() = withTempHome {
    agentTest { background ->
      val connection = Asks(after = { delay(60_000) })
      val f = asking(background, connection)
      val turn = launch { f.session.send("ask") }
      f.awaitOpenQuestion()
      turn.cancelAndJoin()
      assertEquals(onlyACancel, connection.answered)
      assertDismissed(f)
      assertEquals(ThreadState.IDLE, f.thread().state)
    }
  }

  @Test
  fun `closing the session dismisses an open question and answers nothing`() = withTempHome {
    agentTest { background ->
      val connection = Asks()
      val f = asking(background, connection)
      val turn = launch { f.session.send("ask") }
      f.awaitOpenQuestion()
      f.session.close()
      // Dismissed at once, whatever the agent then does.
      assertDismissed(f)
      turn.join()
      assertTrue(connection.answered.all { it.second == null }, "the session answered for the user: ${connection.answered}")
      assertDismissed(f)
    }
  }

  @Test
  fun `a mode change does not answer a question`() = withTempHome {
    agentTest { background ->
      val connection = Asks()
      val f = asking(background, connection)
      val turn = launch { f.session.send("ask") }
      val open = f.awaitOpenQuestion()
      f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      assertEquals(emptyList<Any>(), connection.answered)
      assertEquals(open, f.questions().single())
      assertEquals(ThreadState.WAITING, f.thread().state)
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `a question is answered once, and not after its turn is over`() = withTempHome {
    agentTest { background ->
      val connection = Asks()
      val f = asking(background, connection)
      val turn = launch { f.session.send("ask") }
      val open = f.awaitOpenQuestion()
      val answer = mapOf("q" to listOf("a"))
      f.session.answerQuestion(open.key, answer)
      f.session.answerQuestion(open.key, mapOf("q" to listOf("b")))
      assertEquals(listOf("q1" to answer), connection.answered.toList())
      assertEquals(ThreadState.WORKING, f.thread().state)
      assertFalse(f.thread().question)
      f.session.stop()
      turn.join()
      f.session.answerQuestion(open.key, mapOf("q" to listOf("b")))
      assertEquals(listOf("q1" to answer), connection.answered.toList())
      assertEquals(answer, f.questions().single().answers)
    }
  }

  @Test
  fun `an answer that comes after a stop is not sent`() = withTempHome {
    agentTest { background ->
      val connection = Asks()
      val f = asking(background, connection)
      val turn = launch { f.session.send("ask") }
      val open = f.awaitOpenQuestion()
      f.session.stop()
      turn.join()
      f.session.answerQuestion(open.key, mapOf("q" to listOf("a")))
      assertEquals(onlyACancel, connection.answered)
      assertDismissed(f)
    }
  }

  @Test
  fun `a question the agent takes back is dismissed and the turn goes on`() = withTempHome {
    agentTest { background ->
      val connection = Asks(after = { cancelled ->
        delay(150)
        emit(AgentEvent.QuestionWithdrawn("q1"))
        emit(AgentEvent.MessageChunk("Going on without an answer."))
        cancelled.await()
        emit(AgentEvent.TurnEnded("cancelled"))
      })
      val f = asking(background, connection)
      val turn = launch { f.session.send("ask") }
      val open = f.awaitOpenQuestion()
      withTimeout(10_000) { while (f.messages().isEmpty()) delay(10) }
      assertDismissed(f)
      assertEquals(ThreadState.WORKING, f.thread().state)
      // Too late to answer: the agent is told nothing.
      f.session.answerQuestion(open.key, mapOf("q" to listOf("a")))
      assertEquals(emptyList<Any>(), connection.answered)
      f.session.stop()
      turn.join()
      assertEquals(emptyList<Any>(), connection.answered)
    }
  }

  @Test
  fun `the thread waits until both an approval and a question are answered`() = withTempHome {
    agentTest { background ->
      val connection = Asks(withPermission = true)
      val f = asking(background, connection)
      val turn = launch { f.session.send("ask") }
      val open = f.awaitOpenQuestion()
      val permission = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().single()
      f.session.answer(permission.key, "allow")
      assertEquals(ThreadState.WAITING, f.thread().state)
      assertTrue(f.thread().question)
      f.session.answerQuestion(open.key, mapOf("q" to listOf("a")))
      assertEquals(ThreadState.WORKING, f.thread().state)
      assertEquals(listOf("r1" to "allow"), connection.permissions.toList())
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `a question that says when the agent goes on by itself keeps that time`() = withTempHome {
    agentTest { background ->
      val connection = Asks(autoAnswerSeconds = 60)
      val f = asking(background, connection)
      val store = f.store
      val id = f.id
      val session = f.session
      val before = System.currentTimeMillis()
      val turn = launch { session.send("ask") }
      val open = withTimeout(10_000) {
        var q: TranscriptItem.Question?
        do { q = store.transcript(id).filterIsInstance<TranscriptItem.Question>().firstOrNull { it.autoAnswerAt != null }; if (q == null) delay(10) } while (q == null)
        q
      }
      assertTrue(open.autoAnswerAt!! in (before + 60_000)..(System.currentTimeMillis() + 60_000), "at ${open.autoAnswerAt}, asked after $before")
      turn.cancelAndJoin()
    }
  }
}
