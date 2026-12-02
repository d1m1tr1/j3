package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.usage.ThreadUsage
import j3.usage.UsageLimit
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

class ThreadSessionLimitTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun thread() = store.get(id)!!
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>()
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text }
  }

  private fun fixture(background: CoroutineScope, agent: AgentDefinition = AgentDefinitions.replay, model: String? = null): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", agent.id, model, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, agent, background))
  }

  private val reset = System.currentTimeMillis() / 1000 + 3_600
  private fun rejected(kind: String = "five_hour", until: Long? = reset) = AgentEvent.Usage(ThreadUsage(10, 100, limits = listOf(UsageLimit(kind, "rejected", 100.0, until)), limitsAt = 1))
  private fun allowed() = AgentEvent.Usage(ThreadUsage(10, 100, limits = listOf(UsageLimit("five_hour", "allowed", 40.0, reset)), limitsAt = 2))

  /** An agent that plays, for each prompt, the events [script] gives for it. */
  private fun scripted(script: (String) -> List<AgentEvent>) = AgentDefinition("fake", "Fake") {
    object : AgentConnection {
      override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
      override fun prompt(text: String): Flow<AgentEvent> = flow { for (event in script(text)) emit(event) }
      override suspend fun answerPermission(requestId: String, choiceId: String?) {}
      override suspend fun selectModel(modelId: String) {}
      override suspend fun selectEffort(effortId: String) {}
      override suspend fun selectMode(modeId: String) = true
      override suspend fun cancel() {}
      override fun close() {}
    }
  }

  @Test
  fun `a turn the agent ends because a limit is reached leaves the thread limited until the reset, and says so`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val before = System.currentTimeMillis() / 1000
      f.session.send("limit")
      val thread = f.thread()
      assertEquals(ThreadState.IDLE to TurnOutcome.LIMITED, thread.state to thread.outcome)
      assertTrue(thread.limitedUntil!! in (before + 119)..(before + 125), "resets at ${thread.limitedUntil}, now $before")
      assertEquals(null, thread.problem)
      assertEquals(listOf(TranscriptItem.Notice("", "Usage limit reached.", true)), f.notices().map { it.copy(key = "") })
      assertEquals("rejected", thread.usage!!.limits.single().status)
      // The next turn starts clean, and one that ends well is done.
      f.session.send("count")
      assertEquals(listOf(TurnOutcome.DONE, null), f.thread().let { listOf(it.outcome, it.limitedUntil) })
    }
  }

  @Test
  fun `a rejected limit left on the thread by an earlier turn does not make a later failure a limit`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, scripted { text ->
        if (text == "limit") listOf(rejected(), AgentEvent.TurnEnded("refusal")) else listOf(AgentEvent.MessageChunk("partial"), AgentEvent.Failed("Agent process exited (code 1)"))
      })
      f.session.send("limit")
      assertEquals(TurnOutcome.LIMITED to reset, f.thread().let { it.outcome to it.limitedUntil })
      f.session.send("go")
      val thread = f.thread()
      // The rejected window is still what the agent last said about the account. This turn did not end by it.
      assertEquals("rejected", thread.usage!!.limits.single().status)
      assertEquals(listOf(TurnOutcome.FAILED, null, "Agent process exited (code 1)"), listOf(thread.outcome, thread.limitedUntil, thread.problem))
    }
  }

  @Test
  fun `only a limit reported as rejected in a turn that did not end well counts`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, scripted { text ->
        when (text) {
          // Reported, and the agent finished all the same.
          "finished" -> listOf(rejected(), AgentEvent.MessageChunk("done"), AgentEvent.TurnEnded("end_turn"))
          // High is not reached.
          "high" -> listOf(allowed(), AgentEvent.TurnEnded("refusal"))
          // The agent took it back within the turn.
          "back" -> listOf(rejected(), allowed(), AgentEvent.TurnEnded("max_tokens"))
          // The agent died saying so.
          "died" -> listOf(rejected("seven_day", null), AgentEvent.Failed("rate limited"))
          else -> listOf(rejected(), rejected("seven_day", reset + 500), AgentEvent.TurnEnded("refusal"))
        }
      })
      f.session.send("finished")
      assertEquals(TurnOutcome.DONE to null, f.thread().let { it.outcome to it.limitedUntil })
      f.session.send("high")
      assertEquals(TurnOutcome.DONE to null, f.thread().let { it.outcome to it.limitedUntil })
      f.session.send("back")
      assertEquals(TurnOutcome.DONE to null, f.thread().let { it.outcome to it.limitedUntil })
      f.session.send("died")
      assertEquals(TurnOutcome.LIMITED to null, f.thread().let { it.outcome to it.limitedUntil })
      // Two windows reached: the thread can go on when the later one has reset.
      f.session.send("both")
      assertEquals(TurnOutcome.LIMITED to reset + 500, f.thread().let { it.outcome to it.limitedUntil })
    }
  }

  @Test
  fun `a turn the user stopped is a stopped one, whatever the agent said about limits`() = withTempHome {
    agentTest { background ->
      val cancelled = kotlinx.coroutines.CompletableDeferred<Unit>()
      val agent = AgentDefinition("fake", "Fake") {
        object : AgentConnection {
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
          override fun prompt(text: String): Flow<AgentEvent> = flow {
            emit(rejected())
            emit(AgentEvent.MessageChunk("working"))
            cancelled.await()
            emit(AgentEvent.TurnEnded("cancelled"))
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() { cancelled.complete(Unit) }
          override fun close() {}
        }
      }
      val f = fixture(background, agent)
      val turn = launch { f.session.send("go") }
      withTimeout(10_000) { while (f.store.transcript(f.id).none { it is TranscriptItem.AgentMessage }) delay(10) }
      f.session.stop()
      turn.join()
      assertEquals(TurnOutcome.STOPPED to null, f.thread().let { it.outcome to it.limitedUntil })
    }
  }

  @Test
  fun `a new turn takes a wish to continue at reset and a closed note with it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("limit")
      f.store.setContinueAt(f.id, f.thread().limitedUntil)
      f.store.update(f.id) { it.copy(limitDismissed = true) }
      f.session.send("limit")
      assertEquals(listOf(TurnOutcome.LIMITED, null, null, false), f.thread().let { listOf(it.outcome, it.continueAt, it.continueAskedAt, it.limitDismissed) })
    }
  }

  @Test
  fun `a message meant for the thread as it was is not sent, and leaves no trace, when the thread is no longer so as its turn starts`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("limit")
      // Settled in the moment before the turn starts.
      f.store.update(f.id) { it.copy(state = ThreadState.SETTLED) }
      val before = f.thread()
      var dropped = 0
      assertEquals(true, f.session.submitIfIdle("continue", onlyIf = { it.state == ThreadState.IDLE }, onDropped = { dropped++ }))
      delay(300)
      assertEquals(before, f.thread())
      // Its sender is told the message went nowhere: whatever it held for it is let go.
      assertEquals(1, dropped)
      assertEquals(listOf("limit"), f.users())
      assertTrue(f.session.queued.value.isEmpty())
      // The session is free again, and a thread that is as expected gets the message.
      f.store.update(f.id) { it.copy(state = ThreadState.IDLE) }
      assertEquals(true, f.session.submitIfIdle("count", onlyIf = { it.state == ThreadState.IDLE }))
      withTimeout(10_000) { while (f.users().size < 2 || f.thread().state != ThreadState.IDLE) delay(10) }
      assertEquals(listOf("limit", "count"), f.users())
    }
  }

  @Test
  fun `a message for an idle thread only is sent when nothing runs and nothing waits, and not otherwise`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, model = ReplayAgent.SLOW)
      assertEquals(true, f.session.submitIfIdle("count"))
      withTimeout(10_000) { while (f.thread().state != ThreadState.IDLE || f.users().isEmpty()) delay(10) }
      assertEquals(listOf("count"), f.users())
      // While a turn runs it is not queued behind it: whoever asked wanted "now, if idle".
      // Handed over the way the chat does: the thread shows idle a moment before the session is free again.
      val turn = f.session.start("long")
      withTimeout(10_000) { while (f.store.transcript(f.id).count { it is TranscriptItem.AgentMessage } < 2) delay(10) }
      assertEquals(false, f.session.submitIfIdle("continue"))
      assertTrue(f.session.queued.value.isEmpty())
      // Nor ahead of a message that waits after a stop.
      f.session.queue("mode")
      f.session.stop()
      turn.join()
      assertEquals(listOf("mode"), f.session.queued.value.map { it.text })
      assertEquals(false, f.session.submitIfIdle("continue"))
      assertEquals(false, f.session.submitIfIdle("  "))
      assertEquals(listOf("count", "long"), f.users())
    }
  }

  @Test
  fun `with Resume at reset chosen, a limited turn notes the wish on the thread as the button does, and Cancel takes it back for good`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", AgentDefinitions.replay.id, null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background, onLimit = { j3.settings.OnLimit.RESUME_AT_RESET })
      session.send("limit")
      val thread = store.get(id)!!
      val now = System.currentTimeMillis() / 1000
      val until = thread.limitedUntil!!
      assertEquals(until, thread.continueAt)
      assertEquals(thread.updatedAt, thread.continueAskedAt)
      assertTrue(j3.usage.limitBanner(thread, "Replay", now)!!.scheduled)
      assertEquals(j3.usage.ContinueStep.Wait(until), j3.usage.continueStep(thread, now))
      // Cancel on the note, as the chat does it.
      store.setContinueAt(id, null)
      assertEquals(j3.usage.ContinueStep.None, j3.usage.continueStep(store.get(id)!!, until + 5))
      val sent = ArrayList<String>()
      j3.usage.ContinueAtReset(store, { until + 5 }) { threadId, _, _ -> sent += threadId; true }.tick()
      assertEquals(emptyList<String>(), sent)
    }
  }

  @Test
  fun `with Pause and ask a limited turn notes no wish, and choosing Resume at reset later leaves that thread alone`() = withTempHome {
    agentTest { background ->
      var choice = j3.settings.OnLimit.PAUSE
      val store = ThreadStore()
      val id = store.create("/tmp", AgentDefinitions.replay.id, null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background, onLimit = { choice })
      session.send("limit")
      assertEquals(TurnOutcome.LIMITED, store.get(id)!!.outcome)
      assertEquals(null, store.get(id)!!.continueAt)
      choice = j3.settings.OnLimit.RESUME_AT_RESET
      val sent = ArrayList<String>()
      j3.usage.ContinueAtReset(store, { store.get(id)!!.limitedUntil!! + 5 }) { threadId, _, _ -> sent += threadId; true }.tick()
      assertEquals(null, store.get(id)!!.continueAt)
      assertEquals(emptyList<String>(), sent)
    }
  }

  @Test
  fun `Codex on 96f0243ec7 - the choice is the one stored before the limit was written, never one stored after it`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", AgentDefinitions.replay.id, null, "New thread").id
      val seen = ArrayList<TurnOutcome?>()
      val session = ThreadSession(id, store, AgentDefinitions.replay, background, onLimit = { seen += store.get(id)!!.outcome; j3.settings.OnLimit.PAUSE })
      session.send("limit")
      assertEquals(TurnOutcome.LIMITED, store.get(id)!!.outcome)
      // Asked once, while the thread was not limited yet.
      assertEquals(listOf<TurnOutcome?>(null), seen)
    }
  }
}
