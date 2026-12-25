package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import kotlinx.coroutines.flow.receiveAsFlow
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class ThreadSessionQueueTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun state() = store.get(id)!!.state
    fun userMessages() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text }
    fun answers() = store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().map { it.text }
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    suspend fun awaitRunning() = withTimeout(10_000) { while (store.transcript(id).none { it is TranscriptItem.AgentMessage }) delay(10) }
    suspend fun awaitRunningOver() = withTimeout(10_000) { while (notices().isEmpty()) delay(10) }
    suspend fun awaitIdle() = withTimeout(20_000) { while (state() != ThreadState.IDLE || session.queued.value.isNotEmpty()) delay(20) }
  }

  private fun fixture(background: CoroutineScope, agent: AgentDefinition = AgentDefinitions.replay, slow: Boolean = true): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", agent.id, if (slow) ReplayAgent.SLOW else null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, agent, background))
  }

  @Test
  fun `a thread that is settled or deleted takes no message`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, slow = false)
      f.store.update(f.id) { it.copy(state = ThreadState.SETTLED) }
      var dropped = 0
      assertEquals(null, f.session.submit("count", onDropped = { dropped++ }))
      assertEquals(1, dropped)
      delay(200)
      assertEquals(emptyList<String>(), f.userMessages())
      assertEquals(ThreadState.SETTLED, f.state())
      assertTrue(f.session.queued.value.isEmpty())
      // Opened again, the thread takes a message as before.
      f.store.update(f.id) { it.copy(state = ThreadState.IDLE) }
      assertEquals(false, f.session.submit("count")?.waiting)
      withTimeout(10_000) { while (f.answers().isEmpty() || f.state() != ThreadState.IDLE) delay(10) }
      assertEquals(listOf("count"), f.userMessages())
      // Deleted: nothing is taken, and the sender is told.
      f.store.delete(f.id)
      assertEquals(null, f.session.submit("count", onDropped = { dropped++ }))
      assertEquals(2, dropped)
    }
  }

  @Test
  fun `a message that waits when its thread is settled stays in the queue, and goes when the thread is open again`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      val queued = f.session.queue("count")
      // Settled while the turn runs: the message that waits starts no turn.
      f.store.update(f.id) { it.copy(state = ThreadState.SETTLED) }
      turn.join()
      delay(300)
      assertEquals(listOf("long"), f.userMessages())
      assertEquals(listOf(queued), f.session.queued.value)
      assertEquals(ThreadState.SETTLED, f.state())
      assertEquals(listOf("Not sent: this thread is settled. The message is in the queue: edit it or remove it."), f.notices().filter { it.startsWith("Not sent") })
      // Send now does not start it either.
      f.session.sendNow(queued.id).join()
      assertEquals(listOf("long"), f.userMessages())
      assertEquals(ThreadState.SETTLED, f.state())
      assertEquals(listOf(queued), f.session.queued.value)
      // Opened again, it goes.
      f.store.update(f.id) { it.copy(state = ThreadState.IDLE) }
      f.session.sendNow(queued.id).join()
      assertEquals(listOf("long", "count"), f.userMessages())
      assertTrue(f.session.queued.value.isEmpty())
    }
  }

  @Test
  fun `a settled thread starts no turn for a message handed in directly, and takes none into a turn`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, slow = false)
      f.store.update(f.id) { it.copy(state = ThreadState.SETTLED) }
      f.session.send("count")
      assertEquals(emptyList<String>(), f.userMessages())
      assertEquals(ThreadState.SETTLED, f.state())
      assertEquals(listOf("count"), f.session.queued.value.map { it.text })
      val events = ArrayList<String>()
      withTimeout(10_000) { f.session.steer(j3.agents.Message("look"), onAccepted = { events += "accepted" }, onDropped = { events += "dropped" }, onWaiting = { events += "waiting" }).join() }
      assertEquals(listOf("dropped"), events)
      assertEquals(emptyList<String>(), f.userMessages())
    }
  }

  @Test
  fun `a queued message is sent when the turn ends`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      val queued = f.session.queue("count")
      assertEquals(listOf(queued), f.session.queued.value)
      turn.join()
      assertEquals(listOf("long", "count"), f.userMessages())
      assertEquals("2", f.answers().last())
      assertTrue(f.session.queued.value.isEmpty())
      assertEquals(ThreadState.IDLE, f.state())
    }
  }

  @Test
  fun `a message that waits says since when`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      val before = System.currentTimeMillis()
      f.session.queue("count")
      val since = f.session.queued.value.single().queuedAt
      assertTrue(since in before..System.currentTimeMillis(), "$since")
      turn.join()
    }
  }

  @Test
  fun `queued messages go in one turn, in order`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      f.session.queue("count")
      f.session.queue("mode")
      f.session.queue("count")
      // The agent knows no such text and asks for a permission: what the turn was given is seen before its end.
      withTimeout(20_000) { while (f.userMessages().size < 4) delay(10) }
      f.session.stop()
      turn.join()
      assertEquals(listOf("long", "count", "mode", "count"), f.userMessages())
      assertEquals(2, f.store.transcript(f.id).count { j3.ui.chat.startsTurn(it) })
    }
  }

  @Test
  fun `a removed message is not sent`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      val a = f.session.queue("count")
      f.session.queue("mode")
      f.session.removeQueued(a.id)
      turn.join()
      assertEquals(listOf("long", "mode"), f.userMessages())
    }
  }

  @Test
  fun `nothing is sent from the queue after a stop`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      val queued = f.session.queue("count")
      f.session.stop()
      turn.join()
      assertEquals(listOf("long"), f.userMessages())
      assertEquals(listOf(queued), f.session.queued.value)
      assertEquals(ThreadState.IDLE, f.state())
    }
  }

  private class Failing : AgentConnection {
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      emit(AgentEvent.MessageChunk("partial"))
      delay(300)
      emit(AgentEvent.Failed("Agent process exited (code 1)"))
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() {}
    override fun close() {}
  }

  @Test
  fun `nothing is sent from the queue after a failure`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, AgentDefinition("failing", "Failing") { Failing() }, slow = false)
      val turn = launch { f.session.send("go") }
      f.awaitRunning()
      val queued = f.session.queue("again")
      turn.join()
      assertEquals(listOf("go"), f.userMessages())
      assertEquals(listOf(queued), f.session.queued.value)
    }
  }

  @Test
  fun `send now stops the running turn and sends that message next, then the rest`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      launch { f.session.send("long") }
      f.awaitRunning()
      f.session.queue("mode")
      val now = f.session.queue("count")
      f.session.sendNow(now.id).join()
      withTimeout(20_000) { while (f.userMessages().size < 3) delay(10) }
      f.session.stop()
      f.awaitIdle()
      assertEquals(listOf("long", "count", "mode"), f.userMessages())
      assertTrue("Stopped." in f.notices())
      assertEquals(2, f.store.transcript(f.id).count { j3.ui.chat.startsTurn(it) })
      assertTrue((f.answers().first()).length < 200 * 5, "the long turn must have been cut short")
    }
  }

  @Test
  fun `send now with an open permission dismisses it and answers nothing`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, slow = false)
      launch { f.session.send("showcase") }
      withTimeout(10_000) { while (f.store.transcript(f.id).none { it is TranscriptItem.Permission && !it.resolved }) delay(10) }
      val now = f.session.queue("count")
      f.session.sendNow(now.id).join()
      f.awaitIdle()
      val permission = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().single()
      assertTrue(permission.resolved)
      assertEquals(null, permission.chosenId)
      assertEquals(false, permission.automatic)
      assertEquals(listOf("showcase", "count"), f.userMessages())
      assertEquals("2", f.answers().last())
    }
  }

  /** Asks for permission and then waits to be cancelled; records every answer it is given. */
  private class AsksAndWaits(val answers: MutableList<Pair<String, String?>>) : AgentConnection {
    private val cancelled = kotlinx.coroutines.CompletableDeferred<Unit>()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      if (text == "ask") {
        emit(AgentEvent.ToolCallStarted("t1", "Run rm -rf build", "execute"))
        emit(AgentEvent.PermissionAsked("r1", "t1", "Run it?", listOf(j3.agents.PermissionChoice("allow", "Allow", true), j3.agents.PermissionChoice("reject", "Reject", false))))
        cancelled.await()
        emit(AgentEvent.TurnEnded("cancelled"))
      }
      else {
        emit(AgentEvent.MessageChunk("answer to $text"))
        emit(AgentEvent.TurnEnded("end_turn"))
      }
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) { answers += requestId to choiceId }
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() { cancelled.complete(Unit) }
    override fun close() {}
  }

  @Test
  fun `send now never answers an open permission request for the user`() = withTempHome {
    agentTest { background ->
      val answers = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()
      val connection = AsksAndWaits(answers)
      val f = fixture(background, AgentDefinition("asks", "Asks") { connection }, slow = false)
      launch { f.session.send("ask") }
      withTimeout(10_000) { while (f.store.transcript(f.id).none { it is TranscriptItem.Permission && !it.resolved }) delay(10) }
      val now = f.session.queue("next")
      f.session.sendNow(now.id).join()
      f.awaitIdle()
      assertTrue(answers.isEmpty(), "the session answered the agent's request itself: $answers")
      assertEquals(listOf("ask", "next"), f.userMessages())
      assertEquals("answer to next", f.answers().last())
    }
  }

  @Test
  fun `two messages sent at the same moment while idle are both delivered`() = withTempHome {
    agentTest { background ->
      repeat(25) { round ->
        val f = fixture(background, slow = false)
        val a = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.queue("count") }
        val b = launch(kotlinx.coroutines.Dispatchers.Default) { f.session.queue("count") }
        a.join(); b.join()
        withTimeout(10_000) { while (f.answers().size < 2) delay(10) }
        f.awaitIdle()
        assertEquals(listOf("count", "count"), f.userMessages(), "round $round")
        assertEquals(listOf("1", "2"), f.answers(), "round $round")
      }
    }
  }

  @Test
  fun `send now pressed twice sends the message once`() = withTempHome {
    agentTest { background ->
      repeat(15) { round ->
        val f = fixture(background)
        launch { f.session.send("long") }
        f.awaitRunning()
        val now = f.session.queue("count")
        val a = f.session.sendNow(now.id)
        val b = f.session.sendNow(now.id)
        a.join(); b.join()
        f.awaitIdle()
        assertEquals(listOf("long", "count"), f.userMessages(), "round $round")
      }
    }
  }

  @Test
  fun `a message typed after a stop goes first and the waiting ones follow it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      f.session.queue("mode")
      f.session.stop()
      turn.join()
      f.session.send("count")
      assertEquals(listOf("long", "count", "mode"), f.userMessages())
      assertTrue(f.session.queued.value.isEmpty())
    }
  }

  @Test
  fun `stop pressed in the gap between two queued turns keeps the next message waiting`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, slow = false)
      // The hook runs after a turn is fully over and before the next message is picked: exactly the gap.
      var pressed = false
      f.session.betweenTurns = suspend { if (!pressed) { pressed = true; f.session.stop() } }
      // Both are handed over before any turn can run: the first claims the session, the second waits behind it.
      f.session.submit("count")
      f.session.queue("mode")
      withTimeout(10_000) { while (!pressed || f.state() != ThreadState.IDLE) delay(10) }
      delay(200)
      assertTrue(pressed)
      assertEquals(listOf("count"), f.userMessages())
      assertEquals(listOf("mode"), f.session.queued.value.map { it.text })
    }
  }

  @Test
  fun `stop wins over a send now that has not started yet`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      launch { f.session.send("long") }
      f.awaitRunning()
      val now = f.session.queue("count")
      // Send now stops the long turn; in the gap before "count" is picked, the user presses Stop.
      var pressed = false
      f.session.betweenTurns = suspend { if (!pressed) { pressed = true; f.session.stop() } }
      f.session.sendNow(now.id).join()
      withTimeout(10_000) { while (!pressed || f.state() != ThreadState.IDLE) delay(10) }
      delay(200)
      assertEquals(listOf("long"), f.userMessages())
      assertEquals(listOf("count"), f.session.queued.value.map { it.text })
    }
  }

  @Test
  fun `a stop meant for one turn does not cancel the next`() = withTempHome {
    agentTest { background ->
      // Counts cancels per prompt: the second prompt must never be cancelled by the send-now that stopped the first.
      val cancelledDuring = java.util.concurrent.CopyOnWriteArrayList<String>()
      val agent = AgentDefinition("slow", "Slow") {
        object : AgentConnection {
          @Volatile var current = ""
          val cancel = java.util.concurrent.atomic.AtomicReference(kotlinx.coroutines.CompletableDeferred<Unit>())
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
          override fun prompt(text: String): Flow<AgentEvent> = flow {
            current = text
            val mine = kotlinx.coroutines.CompletableDeferred<Unit>().also { cancel.set(it) }
            emit(AgentEvent.MessageChunk("working on $text"))
            if (text == "first") { mine.await(); emit(AgentEvent.TurnEnded("cancelled")) }
            else { delay(150); emit(AgentEvent.TurnEnded(if (mine.isCompleted) "cancelled" else "end_turn")) }
            current = ""
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() { cancelledDuring += current; cancel.get().complete(Unit) }
          override fun close() {}
        }
      }
      repeat(10) { round ->
        cancelledDuring.clear()
        val f = fixture(background, agent, slow = false)
        launch { f.session.send("first") }
        f.awaitRunning()
        val now = f.session.queue("second")
        f.session.sendNow(now.id).join()
        f.awaitIdle()
        assertEquals(listOf("first", "second"), f.userMessages(), "round $round")
        assertTrue("second" !in cancelledDuring, "round $round: the second turn was cancelled: $cancelledDuring")
        assertTrue(f.notices().count { it == "Stopped." } == 1, "round $round: ${f.notices()}")
      }
    }
  }

  @Test
  fun `a session whose scope has ended does not get stuck as busy`() = withTempHome {
    agentTest { _ ->
      val dead = CoroutineScope(kotlinx.coroutines.Job().apply { cancel() })
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, dead)
      session.submit("count")
      delay(100)
      // Before the fix the first submit claimed the session for a worker that never ran, and every later send was refused.
      val error = runCatching { session.send("count") }.exceptionOrNull()
      assertTrue(error?.message != "A turn is already running.", "the session stayed claimed: $error")
    }
  }

  @Test
  fun `a message sent while idle is never shown as waiting`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val sent = f.session.submit("long")!!
      // Straight after handing it over, before the worker can have picked it up.
      assertTrue(f.session.queued.value.isEmpty(), "shown as waiting: ${f.session.queued.value}")
      assertTrue(!sent.waiting)
      f.awaitRunning()
      f.session.stop()
      f.awaitIdle()
    }
  }

  @Test
  fun `a message stopped before it could start is shown as waiting, not lost from view`() = withTempHome {
    agentTest { background ->
      repeat(40) { round ->
        val f = fixture(background, slow = false)
        f.session.submit("count")
        f.session.stop()
        // Either its turn began before the stop (then it is in the transcript, answered or stopped), or it is
        // waiting where the user can see it. Never neither.
        val found = kotlinx.coroutines.withTimeoutOrNull(3_000) {
          while (f.session.queued.value.isEmpty() && f.userMessages().isEmpty()) delay(5)
          true
        }
        assertTrue(found == true, "round $round: the message is neither sent nor shown as waiting")
        // A message left waiting is the expected outcome here, so only the turn itself is waited for.
        withTimeout(10_000) { while (f.state() != ThreadState.IDLE) delay(10) }
        delay(30)
      }
    }
  }

  // --- what the thread list needs to know about a turn ----------------------------------------------------------------

  @Test
  fun `a turn records when it started and how it ended`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val before = System.currentTimeMillis()
      launch { f.session.send("long") }
      f.awaitRunning()
      val running = f.store.get(f.id)!!
      assertTrue(running.turnStartedAt!! >= before)
      assertEquals(null, running.outcome)
      f.session.stop()
      f.awaitIdle()
      val stopped = f.store.get(f.id)!!
      assertEquals(j3.threads.TurnOutcome.STOPPED, stopped.outcome)
      assertEquals(null, stopped.turnStartedAt)
      assertTrue(stopped.finishedAt!! >= running.turnStartedAt!!)
      f.session.send("count")
      assertEquals(j3.threads.TurnOutcome.DONE, f.store.get(f.id)!!.outcome)
    }
  }

  @Test
  fun `a finished turn's user message says how long the turn took`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, slow = false)
      f.session.send("count")
      val first = f.store.transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().single()
      assertEquals("count", first.text)
      assertTrue(first.seconds != null && first.seconds!! >= 0, "no duration: $first")
      // It is the same row, not a second message, and it is still first.
      assertTrue(f.store.transcript(f.id).first() is TranscriptItem.UserMessage)
      assertEquals(first, ThreadStore().transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().single())
    }
  }

  private fun misbehaving(prompt: suspend kotlinx.coroutines.flow.FlowCollector<AgentEvent>.(String) -> Unit) = AgentDefinition("odd", "Odd") {
    object : AgentConnection {
      override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
      override fun prompt(text: String): Flow<AgentEvent> = flow { prompt(text) }
      override suspend fun answerPermission(requestId: String, choiceId: String?) {}
      override suspend fun selectModel(modelId: String) {}
      override suspend fun selectEffort(effortId: String) {}
      override suspend fun selectMode(modeId: String) = true
      override suspend fun cancel() {}
      override fun close() {}
    }
  }

  @Test
  fun `a turn that blows up is a failed turn, not a finished one`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, misbehaving { emit(AgentEvent.MessageChunk("partial")); throw IllegalStateException("boom") }, slow = false)
      runCatching { f.session.send("go") }
      val thread = f.store.get(f.id)!!
      assertEquals(ThreadState.IDLE, thread.state)
      assertEquals(j3.threads.TurnOutcome.FAILED, thread.outcome)
      assertEquals("boom", thread.problem)
    }
  }

  @Test
  fun `a turn cut off from outside is recorded as interrupted`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, misbehaving { emit(AgentEvent.MessageChunk("partial")); kotlinx.coroutines.awaitCancellation() }, slow = false)
      val turn = launch { f.session.send("go") }
      f.awaitRunning()
      turn.cancel()
      turn.join()
      val thread = f.store.get(f.id)!!
      assertEquals(ThreadState.IDLE, thread.state)
      assertEquals(j3.threads.TurnOutcome.FAILED, thread.outcome)
      assertEquals("The turn was interrupted.", thread.problem)
    }
  }

  @Test
  fun `a turn that fails records the failure and its first line`() = withTempHome {
    agentTest { background ->
      val agent = AgentDefinition("fails", "Fails") {
        object : AgentConnection {
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
          override fun prompt(text: String): Flow<AgentEvent> = flow { emit(AgentEvent.Failed("Agent process exited (code 1)\nmore detail")) }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val f = fixture(background, agent, slow = false)
      f.session.send("go")
      val thread = f.store.get(f.id)!!
      assertEquals(j3.threads.TurnOutcome.FAILED, thread.outcome)
      assertEquals("Agent process exited (code 1)", thread.problem)
      // The next turn starts clean.
      f.session.submit("again")
      withTimeout(10_000) { while (f.store.get(f.id)!!.turnStartedAt == null && f.store.get(f.id)!!.outcome == j3.threads.TurnOutcome.FAILED && f.userMessages().size < 2) delay(5) }
      f.awaitIdle()
    }
  }

  @Test
  fun `a removed message tells whoever sent it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      launch { f.session.send("long") }
      f.awaitRunning()
      var dropped = 0
      val waiting = f.session.submit("count", onDropped = { dropped++ })!!
      f.session.removeQueued(waiting.message.id)
      assertEquals(1, dropped)
      f.session.stop()
      f.awaitIdle()
    }
  }

  @Test
  fun `a cancel the agent never answers does not hold up later messages`() = withTempHome {
    agentTest { background ->
      val release = kotlinx.coroutines.CompletableDeferred<Unit>()
      val prompted = kotlinx.coroutines.CompletableDeferred<Unit>()
      val agent = AgentDefinition("deaf", "Deaf") {
        object : AgentConnection {
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
          override fun prompt(text: String): Flow<AgentEvent> = flow {
            if (text == "first") { prompted.complete(Unit); release.await() }
            // The agent that takes the place of the deaf one gets the conversation before the message.
            emit(AgentEvent.MessageChunk("answer to ${text.lines().last()}"))
            emit(AgentEvent.TurnEnded("end_turn"))
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() { kotlinx.coroutines.awaitCancellation() }
          override fun close() {}
        }
      }
      val f = fixture(background, agent, slow = false)
      f.session.cancelTimeoutMs = 200
      f.session.submit("first")
      // Only once the agent has the prompt is there anything to cancel.
      withTimeout(10_000) { prompted.await() }
      val stopping = launch { f.session.stop() }
      delay(50)
      release.complete(Unit)
      withTimeout(10_000) { stopping.join() }
      withTimeout(10_000) { while (f.state() != ThreadState.IDLE) delay(5) }
      delay(100)
      withTimeout(10_000) { f.session.send("second") }
      assertEquals("answer to second", f.answers().last())
    }
  }

  @Test
  fun `queueing when nothing runs sends at once`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, slow = false)
      f.session.queue("count")
      withTimeout(10_000) { while (f.answers().isEmpty()) delay(10) }
      f.awaitIdle()
      assertEquals(listOf("count"), f.userMessages())
      assertTrue(f.session.queued.value.isEmpty())
    }
  }

  @Test
  fun `a blank message is not queued`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      f.session.queue("   ")
      assertTrue(f.session.queued.value.isEmpty())
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `send now for a message that is no longer queued does nothing`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      val a = f.session.queue("count")
      f.session.removeQueued(a.id)
      f.session.sendNow(a.id).join()
      assertEquals(ThreadState.WORKING, f.state())
      f.session.stop()
      turn.join()
      assertEquals(listOf("long"), f.userMessages())
    }
  }

  @Test
  fun `a stop that reaches the agent before the message does is repeated once the agent shows it is working`() = withTempHome {
    agentTest { background ->
      val asked = kotlinx.coroutines.CompletableDeferred<Unit>()
      val cancels = java.util.concurrent.atomic.AtomicInteger()
      val agent = AgentDefinition("early", "Early") {
        object : AgentConnection {
          @Volatile var arrived = false
          @Volatile var cancelled = false
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
          override fun prompt(text: String): Flow<AgentEvent> = flow {
            asked.complete(Unit)
            // The message is on its way; like a real agent, this one ignores a cancel for a turn it has not got yet.
            delay(300)
            arrived = true
            while (!cancelled) {
              emit(AgentEvent.MessageChunk("x"))
              delay(20)
            }
            emit(AgentEvent.TurnEnded("cancelled"))
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() { cancels.incrementAndGet(); if (arrived) cancelled = true }
          override fun close() {}
        }
      }
      val f = fixture(background, agent, slow = false)
      f.session.start("go")
      asked.await()
      f.session.stop()
      withTimeout(5_000) { while (f.state() != ThreadState.IDLE) delay(20) }
      assertEquals(listOf("Stopped."), f.notices())
      assertEquals(2, cancels.get())
    }
  }

  @Test
  fun `a queued message taken back for editing leaves the queue once, is not sent, and gives back what was held for it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      var dropped = 0
      var accepted = 0
      val file = j3.agents.Attachment("/x/error.log", "error.log", j3.agents.AttachmentKind.FILE)
      val taken = f.session.submit(j3.agents.Message("count", listOf(file)), onAccepted = { accepted++ }, onDropped = { dropped++ })!!.message
      f.session.queue("mode")
      assertEquals(taken, f.session.takeQueued(taken.id))
      assertEquals("count" to listOf(file), taken.text to taken.attachments)
      assertEquals(1, dropped)
      assertEquals(listOf("mode"), f.session.queued.value.map { it.text })
      // Gone: a second press finds nothing, and so does one for a message that never was.
      assertEquals(null, f.session.takeQueued(taken.id))
      assertEquals(null, f.session.takeQueued("no-such-id"))
      turn.join()
      assertEquals(listOf("long", "mode"), f.userMessages())
      assertEquals(0 to 1, accepted to dropped)
    }
  }

  @Test
  fun `the message a turn is running for cannot be taken back`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val running = f.session.submit("long")!!.message
      f.awaitRunning()
      assertEquals(null, f.session.takeQueued(running.id))
      // The turn is stopped, not waited for: the slow agent takes 200 steps, and how long that is depends on the machine.
      f.session.stop()
      f.awaitIdle()
      assertEquals(listOf("long"), f.userMessages())
    }
  }

  @Test
  fun `a message that was to start at once and ends up waiting says so to whoever sent it, once`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, slow = false)
      val gone = j3.agents.Attachment(home.resolve("gone.log").toString(), "gone.log", j3.agents.AttachmentKind.FILE)
      val events = java.util.concurrent.CopyOnWriteArrayList<String>()
      val submitted = f.session.submit(j3.agents.Message("look", listOf(gone)), onAccepted = { events += "accepted" }, onDropped = { events += "dropped" }, onWaiting = { events += "waiting" })!!
      assertEquals(false, submitted.waiting)
      withTimeout(10_000) { while (f.session.queued.value.isEmpty()) delay(10) }
      f.awaitRunningOver()
      assertEquals(listOf("waiting"), events.toList())
      // Tried again and held again: it was waiting already.
      f.session.sendNow(submitted.message.id).join()
      assertEquals(listOf("waiting"), events.toList())
      f.session.takeQueued(submitted.message.id)
      assertEquals(listOf("waiting", "dropped"), events.toList())
    }
  }

  private fun Fixture.users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>()

  @Test
  fun `a steered message goes into the running turn, which keeps running and is not stopped`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("long") }
      f.awaitRunning()
      assertEquals(true, f.session.canSteer.value)
      var accepted = 0
      f.session.steer(j3.agents.Message("look at the tests first"), onAccepted = { accepted++ }).join()
      // In the transcript at once, as the user's own, marked as steered; nothing waits in the queue.
      assertEquals(listOf("long" to false, "look at the tests first" to true), f.users().map { it.text to it.steer })
      assertEquals(1, accepted)
      assertTrue(f.session.queued.value.isEmpty())
      assertTrue(f.state() != ThreadState.IDLE, "the turn ended when it was steered")
      turn.join()
      // The agent got it within the turn it was in, once, and what it said next stands under the steered message.
      val items = f.store.transcript(f.id)
      val after = items.drop(items.indexOfFirst { it is TranscriptItem.UserMessage && it.steer } + 1).filterIsInstance<TranscriptItem.AgentMessage>()
      assertTrue(after.single().text.startsWith("[steered: look at the tests first] "), after.map { it.text.take(60) }.toString())
      assertEquals(1, f.answers().joinToString("").split("[steered:").size - 1)
      assertEquals(200, f.answers().joinToString("").split("word ").size - 1)
      assertEquals(emptyList<String>(), f.notices())
      assertEquals(2, f.users().size)
      assertEquals(j3.threads.TurnOutcome.DONE, f.store.get(f.id)!!.outcome)
      // A restart shows it as steered still.
      assertEquals(listOf(false, true), ThreadStore().transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().map { it.steer })
    }
  }

  @Test
  fun `steering when nothing runs sends the message as an ordinary one, once`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, slow = false)
      // Before the agent has even started.
      f.session.steer(j3.agents.Message("count")).join()
      // The join is over when the message is handed on, not when its turn is: wait for the answer itself.
      withTimeout(10_000) { while (f.answers().size < 1 || f.state() != ThreadState.IDLE) delay(10) }
      // And between two turns, with the agent there and idle.
      f.session.steer(j3.agents.Message("count")).join()
      withTimeout(10_000) { while (f.answers().size < 2 || f.state() != ThreadState.IDLE) delay(10) }
      assertEquals(listOf("count" to false, "count" to false), f.users().map { it.text to it.steer })
      assertEquals(listOf("1", "2"), f.answers())
    }
  }

  @Test
  fun `a steer that finds the turn just ended is answered with no running turn, and the message goes out as an ordinary one`() = withTempHome {
    agentTest { background ->
      // The session still believes the turn runs when it asks; the agent knows better.
      val asked = java.util.concurrent.atomic.AtomicInteger()
      val agent = AgentDefinition("ended", "Ended") {
        object : AgentConnection {
          val release = kotlinx.coroutines.CompletableDeferred<Unit>()
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null, canSteer = true)
          override fun prompt(text: String): Flow<AgentEvent> = flow {
            emit(AgentEvent.MessageChunk("answer to $text"))
            if (text == "first") release.await()
            emit(AgentEvent.TurnEnded("end_turn"))
          }
          override suspend fun steer(message: j3.agents.Message): j3.agents.SteerOutcome {
            asked.incrementAndGet()
            release.complete(Unit)
            return j3.agents.SteerOutcome.NO_RUNNING_TURN
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val f = fixture(background, agent, slow = false)
      launch { f.session.send("first") }
      f.awaitRunning()
      var accepted = 0
      f.session.steer(j3.agents.Message("second"), onAccepted = { accepted++ }).join()
      withTimeout(10_000) { while (f.answers().size < 2 || f.state() != ThreadState.IDLE) delay(10) }
      assertEquals(1, asked.get())
      assertEquals(listOf("first" to false, "second" to false), f.users().map { it.text to it.steer })
      assertEquals(listOf("answer to first", "answer to second"), f.answers())
      assertEquals(1, accepted)
    }
  }

  /** A connection whose turn "first" runs until it is cancelled, and whose answer to steering is [steer]. */
  private fun steered(canSteer: Boolean, prompts: MutableList<String>, steer: suspend () -> j3.agents.SteerOutcome) = AgentDefinition("plain", "Plain") {
    object : AgentConnection {
      val release = kotlinx.coroutines.CompletableDeferred<Unit>()
      override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null, canSteer = canSteer)
      override fun prompt(text: String): Flow<AgentEvent> = flow {
        prompts += text
        emit(AgentEvent.MessageChunk("answer to $text"))
        if (text == "first") release.await()
        emit(AgentEvent.TurnEnded("end_turn"))
      }
      override suspend fun steer(message: j3.agents.Message): j3.agents.SteerOutcome = steer()
      override suspend fun answerPermission(requestId: String, choiceId: String?) {}
      override suspend fun selectModel(modelId: String) {}
      override suspend fun selectEffort(effortId: String) {}
      override suspend fun selectMode(modeId: String) = true
      override suspend fun cancel() { release.complete(Unit) }
      override fun close() {}
    }
  }

  @Test
  fun `an agent without steering gets the message from the queue, and so does one that says nothing went to it`() = withTempHome {
    agentTest { background ->
      for (announced in listOf(false, true)) {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
        val f = fixture(background, steered(announced, prompts) { asked.incrementAndGet(); j3.agents.SteerOutcome.UNSUPPORTED }, slow = false)
        launch { f.session.send("first") }
        f.awaitRunning()
        assertEquals(announced, f.session.canSteer.value)
        f.session.steer(j3.agents.Message("second")).join()
        // An agent that does not announce steering is not even asked.
        assertEquals(if (announced) 1 else 0, asked.get())
        // Waiting like any queued message: shown, editable, sent when the turn is over.
        assertEquals(listOf("second"), f.session.queued.value.map { it.text })
        assertEquals(listOf("first"), f.users().map { it.text })
        f.session.sendNow(f.session.queued.value.single().id).join()
        withTimeout(10_000) { while (f.answers().size < 2 || f.state() != ThreadState.IDLE) delay(10) }
        assertEquals(listOf("first" to false, "second" to false), f.users().map { it.text to it.steer })
        assertEquals(listOf("first", "second"), prompts.toList())
      }
    }
  }

  @Test
  fun `a steer whose answer is lost is recorded once with a warning, not queued and never sent again`() = withTempHome {
    agentTest { background ->
      // The agent may have the message: the answer was not one j3 knows, or the wire broke after the request went out.
      // A protocol that closes under the request reports it as a cancellation, although nobody cancelled the steer.
      val lost = listOf<suspend () -> j3.agents.SteerOutcome>(
        { j3.agents.SteerOutcome.UNKNOWN }, { error("the wire broke") }, { throw kotlinx.coroutines.CancellationException("the protocol closed") },
      )
      for (answer in lost) {
        val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
        val f = fixture(background, steered(true, prompts, answer), slow = false)
        launch { f.session.send("first") }
        f.awaitRunning()
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        f.session.steer(j3.agents.Message("second"), onAccepted = { events += "accepted" }, onDropped = { events += "dropped" }, onWaiting = { events += "waiting" }).join()
        assertEquals(listOf("first" to false, "second" to true), f.users().map { it.text to it.steer })
        assertTrue(f.session.queued.value.isEmpty(), "queued: ${f.session.queued.value}")
        assertEquals(listOf("The agent did not say whether it took the message above. It was not sent again: send it again if the agent does not act on it."), f.notices())
        assertEquals(listOf("accepted"), events.toList())
        f.session.stop()
        withTimeout(10_000) { while (f.state() != ThreadState.IDLE) delay(10) }
        delay(100)
        // One message of the user's, and the agent was prompted once: nothing went out a second time.
        assertEquals(listOf("first"), prompts.toList())
        assertEquals(2, f.users().size)
        assertTrue(f.session.queued.value.isEmpty())
      }
    }
  }

  @Test
  fun `a steer cut off while the agent is being asked is still recorded, with the warning`() = withTempHome {
    agentTest { background ->
      val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
      val asked = kotlinx.coroutines.CompletableDeferred<Unit>()
      val f = fixture(background, steered(true, prompts) { asked.complete(Unit); kotlinx.coroutines.awaitCancellation() }, slow = false)
      launch { f.session.send("first") }
      f.awaitRunning()
      val steering = f.session.steer(j3.agents.Message("second"))
      asked.await()
      // The request is out; whoever asked goes away before the answer.
      steering.cancel()
      steering.join()
      assertEquals(listOf("first" to false, "second" to true), f.users().map { it.text to it.steer })
      assertEquals(listOf("The agent did not say whether it took the message above. It was not sent again: send it again if the agent does not act on it."), f.notices())
      assertTrue(f.session.queued.value.isEmpty())
      f.session.stop()
      withTimeout(10_000) { while (f.state() != ThreadState.IDLE) delay(10) }
      assertEquals(listOf("first"), prompts.toList())
    }
  }

  @Test
  fun `a steer the agent never answers is not sent a second time and does not vanish, and the thread says what is not known`() = withTempHome {
    agentTest { background ->
      val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
      val agent = AgentDefinition("silent", "Silent") {
        object : AgentConnection {
          val release = kotlinx.coroutines.CompletableDeferred<Unit>()
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null, canSteer = true)
          override fun prompt(text: String): Flow<AgentEvent> = flow {
            prompts += text
            emit(AgentEvent.MessageChunk("answer to $text"))
            release.await()
            emit(AgentEvent.TurnEnded("end_turn"))
          }
          // It may well have taken the message; it just never says so.
          override suspend fun steer(message: j3.agents.Message): j3.agents.SteerOutcome = kotlinx.coroutines.awaitCancellation()
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() { release.complete(Unit) }
          override fun close() {}
        }
      }
      val f = fixture(background, agent, slow = false)
      f.session.steerTimeoutMs = 200
      launch { f.session.send("first") }
      f.awaitRunning()
      val events = java.util.concurrent.CopyOnWriteArrayList<String>()
      f.session.steer(j3.agents.Message("second"), onAccepted = { events += "accepted" }, onDropped = { events += "dropped" }, onWaiting = { events += "waiting" }).join()
      // Shown as the user's, so it can be read and sent again by hand; not queued, so it cannot reach the agent twice.
      assertEquals(listOf("first" to false, "second" to true), f.users().map { it.text to it.steer })
      assertTrue(f.session.queued.value.isEmpty())
      assertEquals(listOf("The agent did not say whether it took the message above. It was not sent again: send it again if the agent does not act on it."), f.notices())
      assertEquals(listOf("accepted"), events.toList())
      f.session.stop()
      withTimeout(10_000) { while (f.state() != ThreadState.IDLE) delay(10) }
      assertEquals(listOf("first"), prompts.toList())
    }
  }

  /**
   * Issue #118: pressing Send now while the first turn's agent is still in `session/new` (or `session/resume`, or
   * selecting its model before publish) ends that start via `endStart()` -> `close()`. The protocol's cancellation of
   * the pending request must not abort the worker coroutine and leave the waiting message stuck in `QueueHold.FAILED`.
   */
  @Test
  fun `Send now while the agent is still opening its session stops the first turn and sends the waiting message`() = withTempHome {
    agentTest { background ->
      val inNewSession = kotlinx.coroutines.CompletableDeferred<Unit>()
      val starts = java.util.concurrent.atomic.AtomicInteger(0)
      val agent = AgentDefinition("replay", "Replay") { scope ->
        if (starts.incrementAndGet() > 1) return@AgentDefinition AgentDefinitions.replay.connect(scope)
        // A real AcpAgentConnection whose agent answers `initialize` and then holds `session/new` until closed.
        j3.agents.acp.AcpAgentConnection(scope) { connectionScope ->
          val clientToAgent = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
          val agentToClient = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
          connectionScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            for (line in clientToAgent) {
              val id = Regex("\"id\"\\s*:\\s*(\\d+)").find(line)?.groupValues?.get(1) ?: continue
              when {
                "\"initialize\"" in line -> agentToClient.send("""{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":1,"agentCapabilities":{"sessionCapabilities":{"resume":{}}}}}""")
                "\"session/new\"" in line -> {
                  inNewSession.complete(Unit)
                  kotlinx.coroutines.awaitCancellation()
                }
              }
            }
          }
          com.agentclientprotocol.transport.StdioTransport(connectionScope, kotlinx.coroutines.Dispatchers.IO, agentToClient.receiveAsFlow(), clientToAgent::send, "j3-hold-start")
        }
      }
      val f = fixture(background, agent, slow = false)
      launch { f.session.send("two-asks") }
      withTimeout(10_000) { inNewSession.await() }
      val waiting = f.session.queue("count")
      assertEquals(listOf("count"), f.session.queued.value.map { it.text })
      f.session.sendNow(waiting.id).join()
      withTimeout(10_000) { while (f.session.busy || f.state() != ThreadState.IDLE) delay(10) }
      assertEquals(emptyList<String>(), f.session.queued.value.map { it.text }, "queue hold: ${f.session.queue.value.hold}")
      assertEquals(null, f.session.queue.value.hold)
      assertEquals(listOf("two-asks", "count"), f.users().map { it.text })
      assertEquals(TurnOutcome.STOPPED, f.users().first().outcome)
      assertEquals(TurnOutcome.DONE, f.users().last().outcome)
      assertEquals(listOf("1"), f.answers())
    }
  }

  @Test
  fun `Send now while the agent is still selecting its model at start stops the first turn and sends the waiting message`() = withTempHome {
    agentTest { background ->
      val inSetModel = kotlinx.coroutines.CompletableDeferred<Unit>()
      val starts = java.util.concurrent.atomic.AtomicInteger(0)
      val agent = AgentDefinition("replay", "Replay") { scope ->
        if (starts.incrementAndGet() > 1) return@AgentDefinition AgentDefinitions.replay.connect(scope)
        j3.agents.acp.AcpAgentConnection(scope) { connectionScope ->
          val clientToAgent = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
          val agentToClient = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
          connectionScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            for (line in clientToAgent) {
              val id = Regex("\"id\"\\s*:\\s*(\\d+)").find(line)?.groupValues?.get(1) ?: continue
              when {
                "\"initialize\"" in line -> agentToClient.send("""{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":1,"agentCapabilities":{"sessionCapabilities":{"resume":{}}}}}""")
                "\"session/new\"" in line -> agentToClient.send(
                  """{"jsonrpc":"2.0","id":$id,"result":{"sessionId":"s1","models":{"currentModelId":"replay-fast","availableModels":[{"modelId":"replay-fast","name":"Replay Fast"},{"modelId":"replay-slow","name":"Replay Slow"}]}}}"""
                )
                "\"session/set_model\"" in line -> {
                  inSetModel.complete(Unit)
                  kotlinx.coroutines.awaitCancellation()
                }
              }
            }
          }
          com.agentclientprotocol.transport.StdioTransport(connectionScope, kotlinx.coroutines.Dispatchers.IO, agentToClient.receiveAsFlow(), clientToAgent::send, "j3-hold-model")
        }
      }
      val f = fixture(background, agent, slow = false)
      f.store.update(f.id) { it.copy(modelId = j3.agents.replay.ReplayAgent.SLOW) }
      launch { f.session.send("two-asks") }
      withTimeout(10_000) { inSetModel.await() }
      val waiting = f.session.queue("count")
      f.session.sendNow(waiting.id).join()
      withTimeout(10_000) { while (f.session.busy || f.state() != ThreadState.IDLE) delay(10) }
      assertEquals(emptyList<String>(), f.session.queued.value.map { it.text }, "queue hold: ${f.session.queue.value.hold}")
      assertEquals(null, f.session.queue.value.hold)
      assertEquals(listOf("two-asks", "count"), f.users().map { it.text })
      assertEquals(TurnOutcome.STOPPED, f.users().first().outcome)
      assertEquals(TurnOutcome.DONE, f.users().last().outcome)
      assertTrue(f.notices().none { "did not take" in it }, "notices: ${f.notices()}")
    }
  }
}
