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
    val id = store.create("/tmp", agent.id, null, "New thread").id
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
  ) : AgentConnection {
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
    override suspend fun answerPermission(requestId: String, choiceId: String?) { permissions += requestId to choiceId }
    override suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) { answered += requestId to answers }
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() { cancelled.complete(Unit) }
    override fun close() { cancelled.complete(Unit) }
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
