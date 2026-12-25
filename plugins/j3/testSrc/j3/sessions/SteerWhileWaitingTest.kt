package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.agents.Message
import j3.agents.PermissionChoice
import j3.agents.QuestionField
import j3.agents.QuestionOption
import j3.agents.SessionInfo
import j3.agents.SteerOutcome
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.permissions.SWITCH_MODE
import j3.review.ReviewComments
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.DurableState
import j3.threads.Scratch
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.scheduleDurableMessage
import j3.ui.chat.ChatViewModel
import j3.ui.chat.Draft
import j3.ui.chat.Drafts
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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class SteerWhileWaitingTest {
  /**
   * Deterministic stand-in agent: on "first", opens [requests] (plan review, approval, or question), waits for each to
   * be answered, optionally holds the turn open after answers via [finishTurn] so steered messages land in the same
   * turn, and records every prompt and steer it receives.
   */
  private class WaitingAgent(
    val canSteer: Boolean = true,
    val holdAfterAnswer: Boolean = true,
    private val openKind: OpenKind = OpenKind.PLAN,
    private val requestCount: Int = 1,
  ) : AgentConnection {
    enum class OpenKind { PLAN, APPROVAL, QUESTION }

    val prompts = CopyOnWriteArrayList<String>()
    val steers = CopyOnWriteArrayList<String>()
    val answers = CopyOnWriteArrayList<Pair<String, String?>>()
    val questionAnswers = CopyOnWriteArrayList<Pair<String, Map<String, List<String>>?>>()
    val finishTurn = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()
    private val permWaiters = (1..requestCount).associate { "req-$it" to CompletableDeferred<String?>() }
    private val qWaiters = (1..requestCount).associate { "q-$it" to CompletableDeferred<Map<String, List<String>>?>() }

    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
      SessionInfo("s", emptyList(), null, canSteer = canSteer)

    override fun prompt(text: String): Flow<AgentEvent> = flow {
      prompts += text
      emit(AgentEvent.MessageChunk("working on $text"))
      if (text == "first") {
        when (openKind) {
          OpenKind.PLAN -> {
            for (i in 1..requestCount) {
              val id = "req-$i"
              val choices = listOf(
                PermissionChoice("acceptEdits", "Accept plan", true),
                PermissionChoice("reject", "Keep planning", false),
              )
              emit(AgentEvent.PermissionAsked(id, "tc-$i", "Plan review", choices, toolKind = SWITCH_MODE))
            }
            for (i in 1..requestCount) permWaiters.getValue("req-$i").await()
          }
          OpenKind.APPROVAL -> {
            for (i in 1..requestCount) {
              val id = "req-$i"
              val choices = listOf(
                PermissionChoice("allow", "Allow", true),
                PermissionChoice("deny", "Deny", false),
              )
              emit(AgentEvent.PermissionAsked(id, "tc-$i", "Run command $i", choices, toolKind = "execute"))
            }
            for (i in 1..requestCount) permWaiters.getValue("req-$i").await()
          }
          OpenKind.QUESTION -> {
            val fields = listOf(QuestionField("q0", "Which library?", options = listOf(QuestionOption("a", "A")), freeText = true))
            for (i in 1..requestCount) {
              emit(AgentEvent.QuestionAsked("q-$i", null, "Pick $i", fields))
            }
            for (i in 1..requestCount) qWaiters.getValue("q-$i").await()
          }
        }
        if (holdAfterAnswer && !cancelled.isCompleted) finishTurn.await()
        emit(AgentEvent.TurnEnded(if (cancelled.isCompleted) "cancelled" else "end_turn"))
      }
      else {
        emit(AgentEvent.TurnEnded("end_turn"))
      }
    }

    override suspend fun steer(message: Message): SteerOutcome {
      if (!canSteer) return SteerOutcome.UNSUPPORTED
      steers += message.text
      return SteerOutcome.INJECTED
    }

    override suspend fun answerPermission(requestId: String, choiceId: String?) {
      answers += requestId to choiceId
      permWaiters[requestId]?.complete(choiceId)
    }

    override suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) {
      questionAnswers += requestId to answers
      qWaiters[requestId]?.complete(answers)
    }

    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() {
      cancelled.complete(Unit)
      permWaiters.values.forEach { it.complete(null) }
      qWaiters.values.forEach { it.complete(null) }
      finishTurn.complete(Unit)
    }

    override fun close() {
      permWaiters.values.forEach { it.complete(null) }
      qWaiters.values.forEach { it.complete(null) }
      finishTurn.complete(Unit)
    }
  }

  private fun scratchFolder(): String = Scratch.newFolder(id = UUID.randomUUID().toString()).toString()

  private fun definition(agent: WaitingAgent, id: String = "wait-agent", name: String = "Waiter"): AgentDefinition =
    AgentDefinition(id, name, modeIds = mapOf(PermissionMode.SUPERVISED to "ask", PermissionMode.PLAN to "plan")) { agent }

  private suspend fun awaitWaiting(store: ThreadStore, id: String) = withTimeout(10_000) {
    while (store.get(id)?.state != ThreadState.WAITING) delay(10)
  }

  private suspend fun awaitOpenPermissions(store: ThreadStore, id: String, count: Int = 1): List<TranscriptItem.Permission> =
    withTimeout(10_000) {
      while (true) {
        val open = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().filter { !it.resolved }
        if (open.size >= count && store.get(id)?.state == ThreadState.WAITING) return@withTimeout open
        delay(10)
      }
      error("unreachable")
    }

  private suspend fun awaitOpenQuestions(store: ThreadStore, id: String, count: Int = 1): List<TranscriptItem.Question> =
    withTimeout(10_000) {
      while (true) {
        val open = store.transcript(id).filterIsInstance<TranscriptItem.Question>().filter { !it.resolved }
        if (open.size >= count && store.get(id)?.state == ThreadState.WAITING) return@withTimeout open
        delay(10)
      }
      error("unreachable")
    }

  @Test
  fun `message steered while a plan waits stays in queue and goes into the same turn after answer`() = withTempHome {
    agentTest { background ->
      val agent = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.PLAN)
      val store = ThreadStore()
      val id = store.create(scratchFolder(), "wait-agent", null, "Plan test").id
      val session = ThreadSession(id, store, definition(agent), background)
      val turn = launch { session.send("first") }
      val plan = awaitOpenPermissions(store, id).single()

      session.steer(Message("also check edge cases")).join()

      // Nothing handed to the agent, nothing shown as sent in the chat, message waits in the queue.
      assertEquals(emptyList<String>(), agent.steers.toList())
      assertEquals(listOf("first"), store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertEquals(listOf("also check edge cases"), session.queued.value.map { it.text })

      // Answering the plan delivers the waiting message into the running turn.
      session.answer(plan.key, "acceptEdits", session.revisionOf(plan.key))
      withTimeout(10_000) {
        while (agent.steers.isEmpty() || store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().size < 2) delay(10)
      }
      assertEquals(listOf("also check edge cases"), agent.steers.toList())
      assertEquals(emptyList<QueuedMessage>(), session.queued.value)
      assertEquals(
        listOf("first" to false, "also check edge cases" to true),
        store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text to it.steer },
      )
      agent.finishTurn.complete(Unit)
      turn.join()
      assertEquals(listOf("first"), agent.prompts.toList())

      // Once handed to the agent, a later close/restart must not restore it into the box.
      session.close()
      val freshStore = ThreadStore()
      val freshSession = ThreadSession(id, freshStore, definition(WaitingAgent()), background)
      val freshModel = ChatViewModel(id, freshStore, freshSession, "Waiter", emptyList(), background)
      assertEquals("", freshModel.draftForBox().text)
      freshModel.closed()
      freshSession.close()
    }
  }

  @Test
  fun `message steered while an approval waits stays in queue until all open approvals are answered`() = withTempHome {
    agentTest { background ->
      val agent = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.APPROVAL, requestCount = 2)
      val store = ThreadStore()
      val id = store.create(scratchFolder(), "wait-agent", null, "Approval test").id
      val session = ThreadSession(id, store, definition(agent), background)
      val turn = launch { session.send("first") }
      val open = awaitOpenPermissions(store, id, count = 2)

      session.steer(Message("follow up")).join()
      assertEquals(emptyList<String>(), agent.steers.toList())
      assertEquals(listOf("follow up"), session.queued.value.map { it.text })

      // Answering only the first approval still keeps the steered message in the queue.
      session.answer(open[0].key, "allow", session.revisionOf(open[0].key))
      delay(100)
      assertEquals(emptyList<String>(), agent.steers.toList())
      assertEquals(listOf("follow up"), session.queued.value.map { it.text })

      // Answering the second approval releases it into the turn.
      session.answer(open[1].key, "allow", session.revisionOf(open[1].key))
      withTimeout(10_000) { while (agent.steers.isEmpty()) delay(10) }
      assertEquals(listOf("follow up"), agent.steers.toList())
      agent.finishTurn.complete(Unit)
      turn.join()
    }
  }

  @Test
  fun `message steered while a question waits goes after the turn when the agent cannot steer or the turn ends`() = withTempHome {
    agentTest { background ->
      for (canSteer in listOf(false, true)) {
        val agent = WaitingAgent(canSteer = canSteer, holdAfterAnswer = false, openKind = WaitingAgent.OpenKind.QUESTION)
        val store = ThreadStore()
        val id = store.create(scratchFolder(), "wait-agent", null, "Question test").id
        val session = ThreadSession(id, store, definition(agent), background)
        val turn = launch { session.send("first") }
        val q = awaitOpenQuestions(store, id).single()

        session.steer(Message("after question")).join()
        assertEquals(emptyList<String>(), agent.steers.toList())
        assertEquals(listOf("after question"), session.queued.value.map { it.text })
        assertEquals(listOf("first"), store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text })

        // Answer in words goes as today and lets the held message proceed.
        assertTrue(session.answerQuestion(q.key, mapOf("q0" to listOf("use A"))))
        turn.join()
        withTimeout(10_000) { while (store.get(id)?.state != ThreadState.IDLE || session.queued.value.isNotEmpty()) delay(10) }
        assertEquals(listOf("q-1" to mapOf("q0" to listOf("use A"))), agent.questionAnswers.toList())
        val delivered = agent.prompts.drop(1) + agent.steers
        assertEquals(listOf("after question"), delivered)
      }
    }
  }

  @Test
  fun `several steered messages and an earlier queued message keep their order after answer`() = withTempHome {
    agentTest { background ->
      // Two steered messages while plan waits: both go into the same turn in order.
      val agent1 = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.PLAN)
      val store = ThreadStore()
      val id1 = store.create(scratchFolder(), "wait-agent", null, "Order 1").id
      val s1 = ThreadSession(id1, store, definition(agent1), background)
      val turn1 = launch { s1.send("first") }
      val plan1 = awaitOpenPermissions(store, id1).single()
      s1.steer(Message("one")).join()
      s1.steer(Message("two")).join()
      assertEquals(listOf("one", "two"), s1.queued.value.map { it.text })
      s1.answer(plan1.key, "acceptEdits", s1.revisionOf(plan1.key))
      withTimeout(10_000) { while (agent1.steers.size < 2) delay(10) }
      assertEquals(listOf("one", "two"), agent1.steers.toList())
      agent1.finishTurn.complete(Unit)
      turn1.join()

      // A regular queued message ahead of a steered message: neither jumps ahead of the other.
      val agent2 = WaitingAgent(canSteer = true, holdAfterAnswer = false, openKind = WaitingAgent.OpenKind.PLAN)
      val id2 = store.create(scratchFolder(), "wait-agent", null, "Order 2").id
      val s2 = ThreadSession(id2, store, definition(agent2), background)
      val turn2 = launch { s2.send("first") }
      val plan2 = awaitOpenPermissions(store, id2).single()
      s2.queue("queued first")
      s2.steer(Message("steered second")).join()
      assertEquals(listOf("queued first", "steered second"), s2.queued.value.map { it.text })
      s2.answer(plan2.key, "acceptEdits", s2.revisionOf(plan2.key))
      turn2.join()
      withTimeout(10_000) { while (store.get(id2)?.state != ThreadState.IDLE || s2.queued.value.isNotEmpty()) delay(10) }
      assertEquals(emptyList<String>(), agent2.steers.toList())
      assertEquals(listOf("first", "queued first", "steered second"), agent2.prompts.toList())
    }
  }

  @Test
  fun `closing j3 before the answer restores messages with draft, attachments, comments and quotes in order without sending`() = withTempHome {
    agentTest { background ->
      val agent = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.PLAN)
      val store = ThreadStore()
      val project = scratchFolder()
      val id = store.create(project, "wait-agent", null, "Restart restore").id
      val comments = ReviewComments()
      val quotes = ThreadQuotes()
      val drafts = Drafts()
      val session = ThreadSession(id, store, definition(agent), background, quoteBoxes = quotes)
      val model = ChatViewModel(id, store, session, "Waiter", emptyList(), background, comments, drafts = drafts, quotes = quotes)
      val turn = launch { session.send("first") }
      val plan = awaitOpenPermissions(store, id).single()

      val att1 = Attachment(Files.writeString(Path.of(project).resolve("a.txt"), "a").toString(), "a.txt", AttachmentKind.FILE)
      val att2 = Attachment(Files.writeString(Path.of(project).resolve("b.txt"), "b").toString(), "b.txt", AttachmentKind.FILE)
      val attDraft = Attachment(Files.writeString(Path.of(project).resolve("d.txt"), "d").toString(), "d.txt", AttachmentKind.FILE)
      val c1 = comments.add(id, "Foo.kt", 10, 10, "val x = 1", "fix x")
      val q1 = ThreadQuote("q1", id, "Other", 1, "quoted one", fromProject = project)
      quotes.add(id, q1)
      assertTrue(model.steer("first steered", listOf(att1)))

      val c2 = comments.add(id, "Bar.kt", 20, 20, "val y = 2", "fix y")
      val q2 = ThreadQuote("q2", id, "Other", 2, "quoted two", fromProject = project)
      quotes.add(id, q2)
      assertTrue(model.steer("second steered", listOf(att2)))

      // User also leaves an existing draft and a new comment in the box.
      val c3 = comments.add(id, "Baz.kt", 30, 30, "val z = 3", "keep draft comment")
      model.flushDraft("existing draft", listOf(attDraft)).join()
      assertEquals(emptyList<String>(), agent.steers.toList())
      assertEquals(2, session.queued.value.size)

      // Closing and reopening a tab while the session is still alive must NOT dump queued messages into the box.
      val secondTab = ChatViewModel(id, store, session, "Waiter", emptyList(), background, comments, drafts = drafts, quotes = quotes)
      val liveDraft = secondTab.draftForBox()
      assertEquals("existing draft", liveDraft.text)
      assertEquals(listOf(attDraft), liveDraft.attachments)
      assertEquals(listOf(c3.id), comments.list(id).map { it.id })
      assertEquals(emptyList<String>(), quotes.of(id).map { it.id })
      secondTab.closed()

      // Clean close (simulate app quit before answering the plan).
      model.closed()
      session.close()
      turn.join()
      assertEquals(emptyList<String>(), agent.steers.toList())

      // Next start: fresh store, fresh quotes (in-memory cleared on restart), fresh session and view model.
      val restartedStore = ThreadStore()
      val restartedAgent = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.PLAN)
      val restartedQuotes = ThreadQuotes()
      val restartedComments = ReviewComments()
      val restartedSession = ThreadSession(id, restartedStore, definition(restartedAgent), background, quoteBoxes = restartedQuotes)
      val restartedModel = ChatViewModel(id, restartedStore, restartedSession, "Waiter", emptyList(), background, restartedComments, drafts = drafts, quotes = restartedQuotes)

      val restored = restartedModel.draftForBox()
      assertEquals("first steered\n\nsecond steered\n\nexisting draft", restored.text)
      assertEquals(listOf(att1, att2, attDraft), restored.attachments)
      assertEquals(listOf(c1.id, c2.id, c3.id), restartedComments.list(id).map { it.id })
      assertEquals(listOf(q1.id, q2.id), restartedQuotes.of(id).map { it.id })
      // Nothing was sent automatically.
      assertEquals(emptyList<String>(), restartedAgent.prompts.toList())
      assertEquals(emptyList<String>(), restartedAgent.steers.toList())
      assertEquals(emptyList<QueuedMessage>(), restartedSession.queued.value)
      restartedModel.closed()
      restartedSession.close()
    }
  }

  @Test
  fun `abrupt kill without close still restores held steered message on next start`() = withTempHome {
    agentTest { background ->
      val agent = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.PLAN)
      val store = ThreadStore()
      val project = scratchFolder()
      val id = store.create(project, "wait-agent", null, "Kill test").id
      val comments = ReviewComments()
      val quotes = ThreadQuotes()
      val drafts = Drafts()
      val session = ThreadSession(id, store, definition(agent), background, quoteBoxes = quotes)
      val model = ChatViewModel(id, store, session, "Waiter", emptyList(), background, comments, drafts = drafts, quotes = quotes)
      val turn = launch { session.send("first") }
      awaitOpenPermissions(store, id).single()

      val c1 = comments.add(id, "Kill.kt", 1, 1, "code", "survives kill")
      val q1 = ThreadQuote("qk", id, "Source", 1, "quoted across kill", fromProject = project)
      quotes.add(id, q1)
      assertTrue(model.steer("must survive kill"))

      // Do NOT call session.close() yet: verify recovery works purely from what is already on disk.
      val freshStore = ThreadStore()
      val freshQuotes = ThreadQuotes()
      val freshComments = ReviewComments()
      val freshSession = ThreadSession(id, freshStore, definition(WaitingAgent()), background, quoteBoxes = freshQuotes)
      val freshModel = ChatViewModel(id, freshStore, freshSession, "Waiter", emptyList(), background, freshComments, drafts = drafts, quotes = freshQuotes)
      val restored = freshModel.draftForBox()
      assertEquals("must survive kill", restored.text)
      assertEquals(listOf(c1.id), freshComments.list(id).map { it.id })
      assertEquals(listOf(q1.id), freshQuotes.of(id).map { it.id })

      // Simulate an abrupt kill right before draft/comments were cleared: restoring again does not duplicate anything.
      HeldSteers.shared.sync(freshStore, id) {
        listOf(HeldSteer("dup-id", "must survive kill", comments = listOf(c1), quotes = listOf(q1)))
      }
      assertTrue(HeldSteers.shared.restore(freshStore, id, drafts, freshComments, freshQuotes))
      assertEquals("must survive kill", freshModel.draftForBox().text)
      assertEquals(listOf(c1.id), freshComments.list(id).map { it.id })
      assertEquals(listOf(q1.id), freshQuotes.of(id).map { it.id })

      freshModel.closed()
      freshSession.close()
      model.closed()
      session.close()
      turn.join()
    }
  }

  @Test
  fun `editing or removing a waiting steered message clears it from disk so restart does not bring it back`() = withTempHome {
    agentTest { background ->
      val agent = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.PLAN)
      val store = ThreadStore()
      val id = store.create(scratchFolder(), "wait-agent", null, "Remove test").id
      val session = ThreadSession(id, store, definition(agent), background)
      val turn = launch { session.send("first") }
      awaitOpenPermissions(store, id).single()

      session.steer(Message("to remove")).join()
      session.steer(Message("to edit")).join()
      val queued = session.queued.value
      assertEquals(2, queued.size)
      assertTrue(session.removeQueued(queued[0].id))
      assertNotNull(session.takeQueued(queued[1].id))
      assertTrue(session.queued.value.isEmpty())

      session.close()
      turn.join()

      val freshStore = ThreadStore()
      val freshSession = ThreadSession(id, freshStore, definition(WaitingAgent()), background)
      val freshModel = ChatViewModel(id, freshStore, freshSession, "Waiter", emptyList(), background)
      assertEquals("", freshModel.draftForBox().text)
      freshModel.closed()
      freshSession.close()
    }
  }

  @Test
  fun `send now on a message waiting behind a plan stops the turn and sends the message`() = withTempHome {
    agentTest { background ->
      val agent = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.PLAN)
      val store = ThreadStore()
      val id = store.create(scratchFolder(), "wait-agent", null, "Send now test").id
      val session = ThreadSession(id, store, definition(agent), background)
      val turn = launch { session.send("first") }
      awaitOpenPermissions(store, id).single()

      session.steer(Message("interrupt now")).join()
      val queued = session.queued.value.single()
      session.sendNow(queued.id).join()
      turn.join()
      withTimeout(10_000) { while (store.get(id)?.state != ThreadState.IDLE || session.queued.value.isNotEmpty()) delay(10) }

      assertTrue(agent.cancelled.isCompleted)
      assertEquals(listOf("first", "interrupt now"), agent.prompts.toList())
      assertEquals(emptyList<String>(), agent.steers.toList())
    }
  }

  @Test
  fun `messages of other threads and durable messages keep their existing rules while an approval waits`() = withTempHome {
    agentTest { background ->
      val agent = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.APPROVAL)
      val store = ThreadStore()
      val project = scratchFolder()
      val id = store.create(project, "wait-agent", null, "Other and durable").id
      val session = ThreadSession(id, store, definition(agent), background)
      val turn = launch { session.send("first") }
      awaitOpenPermissions(store, id).single()

      // Message from another thread waits in the queue and is not steered while approval waits.
      val from = j3.talk.ThreadFacts("other-id", "Other", "Waiter", project, ThreadState.IDLE, null, false)
      assertEquals(true, session.deliverFromThread(from, "hello from other", onDropped = {}))
      delay(100)
      assertEquals(emptyList<String>(), agent.steers.toList())

      // Durable message of j3 keeps its own rule: it goes into the running turn via mayGiveOwn.
      val durable = DurableMessage("dur-1", "Wait finished", DurableKind.USER_PRESSED, DurableState.WAITING)
      store.update(id) { scheduleDurableMessage(it, durable).thread }
      assertTrue(session.drainDurableMessages())
      withTimeout(10_000) { while (agent.steers.isEmpty()) delay(10) }
      assertTrue(agent.steers.single().contains("Wait finished"))

      // Closing while other-thread message waits does not put it into the user's draft box.
      session.close()
      turn.join()
      val freshStore = ThreadStore()
      val freshSession = ThreadSession(id, freshStore, definition(WaitingAgent()), background)
      val freshModel = ChatViewModel(id, freshStore, freshSession, "Waiter", emptyList(), background)
      assertEquals("", freshModel.draftForBox().text)
      freshModel.closed()
      freshSession.close()
    }
  }

  @Test
  fun `stop while a steered message waits cancels the turn, does not send the message, and restart restores it`() = withTempHome {
    agentTest { background ->
      val agent = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.PLAN)
      val store = ThreadStore()
      val id = store.create(scratchFolder(), "wait-agent", null, "Stop test").id
      val session = ThreadSession(id, store, definition(agent), background)
      val turn = launch { session.send("first") }
      awaitOpenPermissions(store, id).single()

      session.steer(Message("held during stop")).join()
      session.stop()
      turn.join()
      withTimeout(10_000) { while (session.busy) delay(10) }

      assertEquals(emptyList<String>(), agent.steers.toList())
      assertEquals(listOf("first"), agent.prompts.toList())
      assertEquals(listOf("held during stop"), session.queued.value.map { it.text })
      assertEquals(QueueHold.STOPPED, session.queue.value.hold)

      session.close()
      val freshStore = ThreadStore()
      val freshSession = ThreadSession(id, freshStore, definition(WaitingAgent()), background)
      val freshModel = ChatViewModel(id, freshStore, freshSession, "Waiter", emptyList(), background)
      assertEquals("held during stop", freshModel.draftForBox().text)
      freshModel.closed()
      freshSession.close()
    }
  }

  @Test
  fun `rewind is refused while waiting and leaves the held message unsent after stop`() = withTempHome {
    agentTest { background ->
      val agent = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.PLAN)
      val store = ThreadStore()
      val id = store.create(scratchFolder(), "wait-agent", null, "Rewind test").id
      val session = ThreadSession(id, store, definition(agent), background)
      val turn = launch { session.send("first") }
      awaitOpenPermissions(store, id).single()

      session.steer(Message("held during rewind")).join()
      val firstKey = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().single().key
      assertNull(session.rewind(firstKey, restoreFiles = false))
      assertEquals(emptyList<String>(), agent.steers.toList())
      assertEquals(listOf("held during rewind"), session.queued.value.map { it.text })

      session.stop()
      turn.join()
      withTimeout(10_000) { while (session.busy) delay(10) }
      assertEquals("first", session.rewind(firstKey, restoreFiles = false))
      assertEquals(emptyList<String>(), agent.steers.toList())
      assertEquals(listOf("held during rewind"), session.queued.value.map { it.text })
      session.close()
    }
  }

  @Test
  fun `changing the agent while a steered message waits does not send it to either agent`() = withTempHome {
    agentTest { background ->
      val agentA = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.PLAN)
      val agentB = WaitingAgent(canSteer = true, holdAfterAnswer = false, openKind = WaitingAgent.OpenKind.PLAN)
      val defA = definition(agentA, "agent-a", "Agent A")
      val defB = definition(agentB, "agent-b", "Agent B")
      val byId = mapOf(defA.id to defA, defB.id to defB)
      val store = ThreadStore()
      val id = store.create(scratchFolder(), defA.id, null, "Switch test").id
      val session = ThreadSession(id, store, defA, background, currentAgent = byId::get, claudeConfig = { Path.of("/nonexistent-j3-test-config") })
      val turn = launch { session.send("first") }
      awaitOpenPermissions(store, id).single()

      session.steer(Message("held during switch")).join()
      val seen = session.switchSeen(defB)!!
      assertEquals(SwitchResult.Done, session.switchAgent(defB, seen))
      turn.join()
      withTimeout(10_000) { while (session.busy) delay(10) }

      assertEquals(emptyList<String>(), agentA.steers.toList())
      assertEquals(emptyList<String>(), agentB.prompts.toList())
      assertEquals(emptyList<String>(), agentB.steers.toList())
      assertEquals(listOf("held during switch"), session.queued.value.map { it.text })
      assertEquals(QueueHold.NEW_AGENT, session.queue.value.hold)
      session.close()
    }
  }

  @Test
  fun `deleting the thread while a steered message waits never sends it and does not recreate the thread folder`() = withTempHome {
    agentTest { background ->
      val agent = WaitingAgent(canSteer = true, holdAfterAnswer = true, openKind = WaitingAgent.OpenKind.PLAN)
      val store = ThreadStore()
      val id = store.create(scratchFolder(), "wait-agent", null, "Delete test").id
      val session = ThreadSession(id, store, definition(agent), background)
      val turn = launch { session.send("first") }
      awaitOpenPermissions(store, id).single()

      session.steer(Message("held during delete")).join()
      assertTrue(session.retire())
      session.dropMessagesOfThreads()
      session.close()
      turn.join()
      val folder = store.notesFile(id).parent
      store.delete(id)

      assertEquals(emptyList<String>(), agent.steers.toList())
      assertFalse(Files.exists(folder))
    }
  }
}
