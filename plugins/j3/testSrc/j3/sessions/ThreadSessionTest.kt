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
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

class ThreadSessionTest {
  /** How long a turn took is not what these tests are about, and differs from run to run. */
  private fun List<TranscriptItem>.withoutTimes() = map { if (it is TranscriptItem.UserMessage) it.copy(seconds = null) else it }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession)

  private fun fixture(background: CoroutineScope, agent: AgentDefinition = AgentDefinitions.replay): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", agent.id, null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, agent, background))
  }

  /** Answers every permission request as soon as it shows up in the transcript, and records each state the thread passes through. */
  private fun CoroutineScope.watch(f: Fixture, allow: Boolean, states: MutableList<ThreadState> = CopyOnWriteArrayList()) = launch {
    val answered = HashSet<String>()
    f.store.changes.collect {
      f.store.get(f.id)?.state?.let { s -> if (states.lastOrNull() != s) states += s }
      for (p in f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>()) {
        if (!p.resolved && answered.add(p.key)) f.session.answer(p.key, if (allow) "allow" else "reject")
      }
    }
  }

  @Test
  fun `sending stores the user message then the agent's turn and ends idle`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val watcher = watch(f, allow = true)
      f.session.send("showcase")
      watcher.cancel()
      val transcript = f.store.transcript(f.id)
      assertEquals(
        listOf("UserMessage", "Thought", "Plan", "ToolCall", "ToolCall", "ToolCall", "Permission", "AgentMessage"),
        transcript.map { it::class.simpleName },
      )
      assertEquals("Done. **hello.txt** now says hello.", (transcript.last() as TranscriptItem.AgentMessage).text)
      val thread = f.store.get(f.id)!!
      assertEquals(ThreadState.IDLE, thread.state)
      assertNotNull(thread.sessionId)
      assertEquals(ReplayAgent.FAST, thread.modelId)
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), f.session.models.value.map { it.id })
    }
  }

  @Test
  fun `the session holds the agent's commands after the first turn and follows a later list`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(emptyList<String>(), f.session.commands.value.map { it.name })
      f.session.send("count")
      assertEquals(listOf("compact", "clear", "usage"), f.session.commands.value.map { it.name })
      f.session.send("commands")
      assertEquals(listOf("compact", "review"), f.session.commands.value.map { it.name })
      // An agent that takes its commands back leaves none.
      f.session.send("no-commands")
      assertEquals(emptyList<String>(), f.session.commands.value.map { it.name })
      // Commands are not part of the conversation.
      assertEquals(listOf("UserMessage", "AgentMessage"), f.store.transcript(f.id).map { it::class.simpleName }.distinct())
    }
  }

  @Test
  fun `the thread is working during a turn and waiting while a permission is open`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val states = CopyOnWriteArrayList<ThreadState>()
      val watcher = watch(f, allow = true, states)
      f.session.send("showcase")
      delay(100)
      watcher.cancel()
      assertEquals(listOf(ThreadState.WORKING, ThreadState.WAITING, ThreadState.WORKING, ThreadState.IDLE), states.dropWhile { it == ThreadState.IDLE })
    }
  }

  @Test
  fun `answering marks the permission resolved with the chosen id`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val watcher = watch(f, allow = false)
      f.session.send("showcase")
      watcher.cancel()
      val permission = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().single()
      assertTrue(permission.resolved)
      assertEquals("reject", permission.chosenId)
      assertEquals("Skipped the command.", (f.store.transcript(f.id).last() as TranscriptItem.AgentMessage).text)
    }
  }

  @Test
  fun `stop ends the turn and stores a stopped notice`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.selectModel(ReplayAgent.SLOW)
      val turn = launch { f.session.send("long") }
      while (f.store.transcript(f.id).none { it is TranscriptItem.AgentMessage }) delay(10)
      f.session.stop()
      turn.join()
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
      assertEquals(TranscriptItem.Notice("t1-n1", "Stopped.", false), f.store.transcript(f.id).last())
      assertTrue((f.store.transcript(f.id)[1] as TranscriptItem.AgentMessage).text.length < 200 * 5)
    }
  }

  @Test
  fun `the first message becomes the thread title, cut at 60 characters`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val watcher = watch(f, allow = true)
      val long = "x".repeat(80)
      f.session.send(long)
      assertEquals("x".repeat(60), f.store.get(f.id)!!.title)
      f.session.send("second message")
      watcher.cancel()
      assertEquals("x".repeat(60), f.store.get(f.id)!!.title)
    }
  }

  @Test
  fun `select model is remembered on the thread and used by the agent`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.selectModel(ReplayAgent.SLOW)
      assertEquals(ReplayAgent.SLOW, f.store.get(f.id)!!.modelId)
    }
  }

  @Test
  fun `a blank message is ignored`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("   ")
      assertTrue(f.store.transcript(f.id).isEmpty())
    }
  }

  @Test
  fun `a second turn does not overwrite the first turn's rows`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val watcher = watch(f, allow = true)
      f.session.send("showcase")
      f.session.send("showcase")
      watcher.cancel()
      assertEquals(16, f.store.transcript(f.id).size)
    }
  }

  private fun Fixture.lastAnswer() = (store.transcript(id).last { it is TranscriptItem.AgentMessage } as TranscriptItem.AgentMessage).text
  private fun Fixture.notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }

  @Test
  fun `after the connection is dropped the next message resumes the agent's session`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("count")
      assertEquals("1", f.lastAnswer())
      f.session.close()
      f.session.send("count")
      assertEquals("2", f.lastAnswer())
      assertTrue(f.notices().isEmpty(), "notices: ${f.notices()}")
    }
  }

  @Test
  fun `when resume is not possible the thread says so and carries on`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("count")
      val before = f.store.transcript(f.id)
      ReplayAgent.forget(f.store.get(f.id)!!.sessionId!!)
      f.session.close()
      f.session.send("count")
      assertEquals("1", f.lastAnswer())
      assertEquals(listOf("The agent was restarted and does not remember the earlier messages in this thread."), f.notices())
      assertEquals(before, f.store.transcript(f.id).take(before.size))
    }
  }

  @Test
  fun `a new store and session resume too`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("count")
      f.session.close()
      val store = ThreadStore()
      val session = ThreadSession(f.id, store, AgentDefinitions.replay, background)
      session.send("count")
      assertEquals("2", (store.transcript(f.id).last { it is TranscriptItem.AgentMessage } as TranscriptItem.AgentMessage).text)
      assertTrue(store.transcript(f.id).none { it is TranscriptItem.Notice })
    }
  }

  @Test
  fun `a status line from the agent's start is shown as a notice before the answer`() = withTempHome {
    agentTest { background ->
      val agent = AgentDefinition("fake", "Fake") {
        FakeConnection(null, listOf(AgentEvent.MessageChunk("hi"), AgentEvent.TurnEnded("end_turn")), status = "Downloading the Fake agent…")
      }
      val f = fixture(background, agent)
      f.session.send("go")
      assertEquals(
        listOf(
          TranscriptItem.UserMessage("t1-u", "go"),
          TranscriptItem.Notice("t1-n1", "Downloading the Fake agent…", false),
          TranscriptItem.AgentMessage("t1-m1", "hi"),
        ),
        f.store.transcript(f.id).withoutTimes(),
      )
    }
  }

  @Test
  fun `no status means no notice`() = withTempHome {
    agentTest { background ->
      val agent = AgentDefinition("fake", "Fake") { FakeConnection(null, listOf(AgentEvent.MessageChunk("hi"), AgentEvent.TurnEnded("end_turn"))) }
      val f = fixture(background, agent)
      f.session.send("go")
      assertTrue(f.notices().isEmpty())
    }
  }

  // --- failures -------------------------------------------------------------------------------------------------

  private class FakeConnection(
    private val startError: Throwable?,
    private val events: List<AgentEvent>,
    private val startDelayMs: Long = 0,
    private val prompts: MutableList<String> = ArrayList(),
    private val status: String? = null,
  ) : AgentConnection {
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
      status?.let(onStatus)
      delay(startDelayMs)
      startError?.let { throw it }
      return SessionInfo("fake-session", emptyList(), null)
    }

    override fun prompt(text: String): Flow<AgentEvent> = flow {
      prompts += text
      events.forEach { emit(it) }
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectMode(modeId: String): Boolean = true
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun cancel() {}
    override fun close() {}
  }

  @Test
  fun `stop while the agent is still starting sends nothing to it`() = withTempHome {
    agentTest { background ->
      val prompts = CopyOnWriteArrayList<String>()
      val agent = AgentDefinition("fake", "Fake") { FakeConnection(null, listOf(AgentEvent.MessageChunk("hi"), AgentEvent.TurnEnded("end_turn")), 400, prompts) }
      val f = fixture(background, agent)
      val turn = launch { f.session.send("go") }
      while (f.store.get(f.id)!!.state != ThreadState.WORKING) delay(10)
      f.session.stop()
      turn.join()
      assertTrue(prompts.isEmpty())
      assertEquals(listOf(TranscriptItem.UserMessage("t1-u", "go"), TranscriptItem.Notice("t1-n1", "Stopped.", false)), f.store.transcript(f.id).withoutTimes())
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
    }
  }

  @Test
  fun `a thread with history that gets a fresh agent says the agent does not remember`() = withTempHome {
    agentTest { background ->
      val agent = AgentDefinition("fake", "Fake") { FakeConnection(null, listOf(AgentEvent.Failed("boom"))) }
      val f = fixture(background, agent)
      f.session.send("one")
      f.session.send("two")
      val notices = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
      assertEquals(listOf("boom", "The agent was restarted and does not remember the earlier messages in this thread.", "boom"), notices)
    }
  }

  @Test
  fun `an agent that fails mid turn leaves an error notice, keeps earlier items and returns to idle`() = withTempHome {
    agentTest { background ->
      val agent = AgentDefinition("fake", "Fake") {
        FakeConnection(null, listOf(AgentEvent.MessageChunk("partial"), AgentEvent.Failed("Agent process exited (code 1)")))
      }
      val f = fixture(background, agent)
      f.session.send("go")
      assertEquals(
        listOf(
          TranscriptItem.UserMessage("t1-u", "go"),
          TranscriptItem.AgentMessage("t1-m1", "partial"),
          TranscriptItem.Notice("t1-n1", "Agent process exited (code 1)", true),
        ),
        f.store.transcript(f.id).withoutTimes(),
      )
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
    }
  }

  @Test
  fun `an agent that cannot start leaves one error notice and no stack trace`() = withTempHome {
    agentTest { background ->
      val message = "Claude agent is not installed. Open Settings > j3 to install it."
      val agent = AgentDefinition("fake", "Fake") { FakeConnection(IllegalStateException(message), emptyList()) }
      val f = fixture(background, agent)
      f.session.send("go")
      val transcript = f.store.transcript(f.id).withoutTimes()
      assertEquals(listOf(TranscriptItem.UserMessage("t1-u", "go"), TranscriptItem.Notice("t1-n1", message, true)), transcript)
      val notice = (transcript.last() as TranscriptItem.Notice).text
      assertFalse(notice.contains("\tat "))
      assertFalse(notice.contains("Exception"))
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
    }
  }

  @Test
  fun `after a failure the next send starts a fresh connection`() = withTempHome {
    agentTest { background ->
      var connections = 0
      val agent = AgentDefinition("fake", "Fake") {
        connections++
        FakeConnection(null, listOf(AgentEvent.Failed("boom")))
      }
      val f = fixture(background, agent)
      f.session.send("one")
      f.session.send("two")
      assertEquals(2, connections)
    }
  }

  @Test
  fun `sending while a turn is running is refused`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.selectModel(ReplayAgent.SLOW)
      val turn = launch { f.session.send("long") }
      while (f.store.get(f.id)!!.state != ThreadState.WORKING) delay(10)
      val error = runCatching { f.session.send("again") }.exceptionOrNull()
      assertEquals("A turn is already running.", error?.message)
      f.session.stop()
      turn.join()
    }
  }
}
