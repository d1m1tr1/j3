package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.ModelChoice
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ThreadSessionTest {
  private val CLOSED_IN_WAIT = "The folder was being cleaned up, so nothing was sent to the agent. Send the message again."
  private val CLOSED_AT_START = "The session was closed before the agent started. Nothing was sent."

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
  fun `a turn that ends keeps the first line of the agent's last answer on the thread`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val watcher = watch(f, allow = true)
      f.session.send("showcase")
      watcher.cancel()
      assertEquals("Done. hello.txt now says hello.", f.store.get(f.id)!!.lastSaid)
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
          TranscriptItem.UserMessage("t1-u", "go", agentId = f.store.get(f.id)?.agentId, outcome = TurnOutcome.DONE),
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
      assertEquals(listOf(TranscriptItem.UserMessage("t1-u", "go", agentId = f.store.get(f.id)?.agentId, outcome = TurnOutcome.STOPPED), TranscriptItem.Notice("t1-n1", "Stopped.", false)), f.store.transcript(f.id).withoutTimes())
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
    }
  }

  @Test
  fun `stop while the agent starts ends the start`() = withTempHome {
    agentTest { background ->
      val connection = SlowStart()
      val f = fixture(background, AgentDefinition("fake", "Fake") { connection })
      val turn = launch { f.session.send("go") }
      withTimeout(10_000) { connection.started.await() }
      f.session.stop()
      withTimeout(2_000) { turn.join() }
      assertEquals(1, connection.closes.get())
      val thread = f.store.get(f.id)!!
      assertEquals(listOf<Any?>(ThreadState.IDLE, TurnOutcome.STOPPED), listOf(thread.state, thread.outcome))
      assertFalse(f.session.connected)
      assertEquals(emptyList<String>(), connection.prompts.toList())
      val stopped = listOf(TranscriptItem.UserMessage("t1-u", "go", agentId = f.store.get(f.id)?.agentId, outcome = TurnOutcome.STOPPED), TranscriptItem.Notice("t1-n1", "Stopped.", false))
      assertEquals(stopped, f.store.transcript(f.id).withoutTimes())
    }
  }

  @Test
  fun `a start that returns after close does not publish the agent`() = withTempHome {
    agentTest { background ->
      val connection = SlowStart(endsOnClose = false)
      val f = fixture(background, AgentDefinition("fake", "Fake") { connection })
      val turn = launch { f.session.send("go") }
      withTimeout(10_000) { connection.started.await() }
      f.session.close()
      connection.letGo.complete(Unit)
      withTimeout(10_000) { turn.join() }
      assertFalse(f.session.connected)
      assertEquals(1, connection.closes.get())
      assertEquals(emptyList<String>(), connection.prompts.toList())
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
      assertEquals(listOf(CLOSED_AT_START), f.notices())
    }
  }

  @Test
  fun `a close that comes as the agent is published takes the agent`() = withTempHome {
    agentTest { background ->
      val connection = SlowStart(endsOnClose = false).apply { letGo.complete(Unit) }
      val f = fixture(background, AgentDefinition("fake", "Fake") { connection })
      var closer: Thread? = null
      // The close comes after the checks of the publish and before the agent is in place.
      f.session.publishing = {
        closer = thread { f.session.close() }
        val until = System.nanoTime() + 5_000_000_000L
        while (closer!!.isAlive && closer!!.state != Thread.State.BLOCKED && System.nanoTime() < until) Thread.sleep(1)
      }
      withTimeout(10_000) { f.session.send("go") }
      closer!!.join(10_000)
      assertFalse(closer!!.isAlive)
      assertFalse(f.session.connected)
      assertEquals(1, connection.closes.get())
    }
  }

  @Test
  fun `a close while the agent is told a model picked during its start closes it once and it is not used`() = withTempHome {
    agentTest { background ->
      val connection = SlowStart(endsOnClose = false, models = listOf(ModelChoice("a", "A"), ModelChoice("b", "B")))
      connection.picked = CompletableDeferred()
      val f = fixture(background, AgentDefinition("fake", "Fake") { connection })
      val turn = launch { f.session.send("go") }
      withTimeout(10_000) { connection.started.await() }
      // Picked while the agent starts: told to the agent once it is published.
      f.session.selectModel("b")
      connection.letGo.complete(Unit)
      withTimeout(10_000) { connection.picking.await() }
      f.session.close()
      connection.picked.complete(Unit)
      withTimeout(10_000) { turn.join() }
      assertFalse(f.session.connected)
      assertEquals(1, connection.closes.get())
      assertEquals(emptyList<String>(), connection.prompts.toList())
      assertEquals(listOf(CLOSED_AT_START), f.notices())
    }
  }

  @Test
  fun `a cancellation while the messaging tools are made closes the agent once`() = withTempHome {
    agentTest { background ->
      val asked = CompletableDeferred<Unit>()
      val release = java.util.concurrent.CountDownLatch(1)
      val talk = object : j3.talk.TalkLink {
        override fun toolsFor(thread: j3.threads.J3Thread): j3.agents.AgentTools? {
          asked.complete(Unit)
          release.await()
          return null
        }
      }
      val connection = SlowStart()
      val agent = AgentDefinition("fake", "Fake") { connection }
      val store = ThreadStore()
      val id = store.create("/tmp", agent.id, null, "New thread").id
      val session = ThreadSession(id, store, agent, background, talk = talk)
      // The turn runs in the coroutine that sends: cancelling it cancels the start.
      val turn = launch { session.send("go") }
      withTimeout(10_000) { asked.await() }
      turn.cancel()
      release.countDown()
      withTimeout(10_000) { turn.join() }
      withTimeout(10_000) { connection.closed.await() }
      assertEquals(1, connection.closes.get())
      assertFalse(connection.started.isCompleted)
      assertFalse(session.connected)
    }
  }

  @Test
  fun `a turn whose events end with no end is failed`() = withTempHome {
    agentTest { background ->
      val connection = SlowStart(endsTurns = false)
      connection.letGo.complete(Unit)
      val f = fixture(background, AgentDefinition("fake", "Fake") { connection })
      withTimeout(10_000) { f.session.send("go") }
      val thread = f.store.get(f.id)!!
      assertEquals(
        listOf<Any?>(j3.threads.TurnOutcome.FAILED, "The agent stopped without an answer.", 1, false),
        listOf(thread.outcome, thread.problem, connection.closes.get(), f.session.connected),
      )
    }
  }

  @Test
  fun `a cancellation while the agent starts closes it once and lets it go`() = withTempHome {
    agentTest { background ->
      val connection = SlowStart(endsOnClose = false)
      val f = fixture(background, AgentDefinition("fake", "Fake") { connection })
      val turn = launch { f.session.send("go") }
      withTimeout(10_000) { connection.started.await() }
      withTimeout(10_000) { turn.cancelAndJoin() }
      assertEquals(1, connection.closes.get())
      // The session has let go of it: a close finds nothing to close.
      f.session.close()
      assertEquals(1, connection.closes.get())
      assertFalse(f.session.connected)
    }
  }

  @Test
  fun `stop while the agent's adapter downloads ends the start at once, and no agent starts after the download`() = withTempHome { home ->
    agentTest { background ->
      val ran = home.resolve("ran")
      val program = home.resolve("agent.sh")
      java.nio.file.Files.writeString(program, "#!/bin/sh\ntouch '$ran'\nsleep 60\n")
      program.toFile().setExecutable(true)
      val downloading = CompletableDeferred<Unit>()
      val release = java.util.concurrent.CountDownLatch(1)
      // As the Claude adapter's download: a blocking install, shared by the app.
      val install = j3.agents.SharedInstall({ null }, {
        downloading.complete(Unit)
        release.await()
        program
      })
      var process: j3.agents.acp.ProcessAgentConnection? = null
      val closes = AtomicInteger()
      val agent = AgentDefinition("fake", "Fake") { scope ->
        val inner = j3.agents.acp.ProcessAgentConnection(scope, mapOf("PATH" to "/usr/bin:/bin")) { _, onStatus ->
          listOf(install.command { onStatus("Downloading.") }.toString())
        }
        process = inner
        object : AgentConnection by inner {
          override fun close() {
            closes.incrementAndGet()
            inner.close()
          }
        }
      }
      val f = fixture(background, agent)
      val turn = launch { f.session.send("go") }
      try {
        withTimeout(10_000) { downloading.await() }
        f.session.stop()
        withTimeout(2_000) { turn.join() }
        val thread = f.store.get(f.id)!!
        assertEquals(listOf<Any?>(ThreadState.IDLE, TurnOutcome.STOPPED), listOf(thread.state, thread.outcome))
        assertEquals(1, closes.get())
        assertFalse(f.session.connected)
      }
      finally {
        release.countDown()
      }
      // The download ends, and the start that was stopped starts nothing with it.
      withTimeout(10_000) { install.command {} }
      withTimeout(10_000) { turn.join() }
      assertNull(process!!.started)
      assertFalse(java.nio.file.Files.exists(ran))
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
          TranscriptItem.UserMessage("t1-u", "go", agentId = f.store.get(f.id)?.agentId, outcome = TurnOutcome.FAILED),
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
      assertEquals(listOf(TranscriptItem.UserMessage("t1-u", "go", agentId = f.store.get(f.id)?.agentId, outcome = TurnOutcome.FAILED), TranscriptItem.Notice("t1-n1", message, true)), transcript)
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

  private fun attachments(dir: Path): List<j3.agents.Attachment> {
    val image = dir.resolve("shot.png").also { java.nio.file.Files.write(it, byteArrayOf(1, 2, 3, 4)) }
    val log = dir.resolve("error.log").also { java.nio.file.Files.writeString(it, "boom") }
    return listOf(
      j3.agents.Attachment(image.toString(), "shot.png", j3.agents.AttachmentKind.IMAGE, "image/png"),
      j3.agents.Attachment(log.toString(), "error.log", j3.agents.AttachmentKind.FILE),
    )
  }

  @Test
  fun `attachments reach the agent after the text, an image as an image and a file as a link, and the transcript names them after a reload`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background)
      val attached = attachments(home)
      f.session.send(j3.agents.Message("attached", attached))
      val transcript = f.store.transcript(f.id)
      assertEquals("text, image image/png 4 bytes, file error.log ${java.nio.file.Path.of(attached[1].path).toUri()}",
                   transcript.filterIsInstance<TranscriptItem.AgentMessage>().single().text)
      assertEquals(attached, transcript.filterIsInstance<TranscriptItem.UserMessage>().single().attachments)
      assertEquals(j3.agents.PromptCapabilities(images = true, files = true), f.session.promptCapabilities.value)
      // A restart shows the message with what was attached to it, and the file holds names and places, not the bytes.
      assertEquals(attached, ThreadStore().transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().single().attachments)
      val onDisk = java.nio.file.Files.readString(home.resolve("threads").resolve(f.id).resolve("transcript.jsonl"))
      assertTrue(onDisk.contains("\"kind\":\"image\"") && onDisk.contains("shot.png"), onDisk)
      assertFalse(onDisk.contains("AQIDBA"), "the image's bytes are in the transcript")
    }
  }

  @Test
  fun `a message whose attachment vanished is not sent and not lost, and the user is told which one`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background)
      val attached = attachments(home)
      java.nio.file.Files.delete(java.nio.file.Path.of(attached[1].path))
      f.session.send(j3.agents.Message("attached", attached))
      val transcript = f.store.transcript(f.id)
      assertEquals(
        listOf(TranscriptItem.Notice("", "Not sent: error.log is no longer there. The message is in the queue: edit it or remove it.", true)),
        transcript.map { (it as TranscriptItem.Notice).copy(key = "") },
      )
      val waiting = f.session.queued.value.single()
      assertEquals("attached" to attached, waiting.text to waiting.attachments)
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
      // Put right, it goes out when asked to, once.
      java.nio.file.Files.writeString(java.nio.file.Path.of(attached[1].path), "boom")
      f.session.sendNow(waiting.id).join()
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
      assertTrue(f.session.queued.value.isEmpty())
    }
  }

  @Test
  fun `an image for an agent that turns out to take none is not sent and stays in the queue, and the turn says why`() = withTempHome { home ->
    agentTest { background ->
      val prompts = CopyOnWriteArrayList<String>()
      val agent = AgentDefinition("fake", "Fake") {
        object : AgentConnection {
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
          override fun prompt(text: String): Flow<AgentEvent> = flow { prompts += text; emit(AgentEvent.TurnEnded("end_turn")) }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val f = fixture(background, agent)
      val attached = attachments(home)
      var accepted = 0
      f.session.send(j3.agents.Message("look", attached)) { accepted++ }
      assertEquals(emptyList<String>(), prompts.toList())
      assertEquals(0, accepted)
      assertEquals("Not sent: This agent does not take images. The message is in the queue: edit it or remove it.",
                   f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().single().text)
      assertEquals("look" to attached, f.session.queued.value.single().let { it.text to it.attachments })
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
      // Nothing went out, so nothing is recorded as said: the message is in the queue and nowhere else, after a restart too.
      assertEquals(0, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
      assertEquals(0, ThreadStore().transcript(f.id).count { it is TranscriptItem.UserMessage })
      f.session.removeQueued(f.session.queued.value.single().id)
      // A file alone goes to any agent: a link to a file is part of the protocol's base.
      f.session.send(j3.agents.Message("read", attached.drop(1)))
      assertEquals(listOf("read"), prompts.toList())
    }
  }

  @Test
  fun `an attachment that vanishes while the agent starts is found before the message counts as sent, and the message stays in the queue`() = withTempHome { home ->
    agentTest { background ->
      val attached = attachments(home)
      // Replay, with a start during which the picture is deleted: after the session's first look, before the agent gets anything.
      val agent = AgentDefinition("replay", "Replay") { scope ->
        val inner = ReplayAgent.connect(scope)
        object : AgentConnection by inner {
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
            java.nio.file.Files.deleteIfExists(Path.of(attached[0].path))
            return inner.start(cwd, resumeSessionId, onStatus)
          }
          override fun prompt(message: j3.agents.Message) = inner.prompt(message)
          override suspend fun check(message: j3.agents.Message) = inner.check(message)
        }
      }
      val f = fixture(background, agent)
      var accepted = 0
      f.session.send(j3.agents.Message("attached", attached)) { accepted++ }
      assertEquals(0, accepted)
      assertEquals(emptyList<TranscriptItem>(), f.store.transcript(f.id).filterIsInstance<TranscriptItem.AgentMessage>())
      assertEquals(listOf("Not sent: shot.png is no longer there. The message is in the queue: edit it or remove it."),
                   f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().map { it.text })
      val waiting = f.session.queued.value.single()
      assertEquals("attached" to attached, waiting.text to waiting.attachments)
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
      assertEquals(0, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
      // Put back, it goes out on the same connection, and is recorded once.
      java.nio.file.Files.write(Path.of(attached[0].path), byteArrayOf(1, 2, 3, 4))
      f.session.sendNow(waiting.id).join()
      assertEquals(1, accepted)
      assertEquals(listOf("attached"), f.store.transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertEquals(listOf("attached"), ThreadStore().transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertTrue(f.store.transcript(f.id).filterIsInstance<TranscriptItem.AgentMessage>().single().text.startsWith("text, image image/png 4 bytes"))
      assertTrue(f.session.queued.value.isEmpty())
    }
  }

  @Test
  fun `what a refused attempt left in the transcript is not written over by the attempt that follows`() = withTempHome { home ->
    agentTest { background ->
      val agent = AgentDefinition("fake", "Fake") {
        object : AgentConnection {
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
            onStatus("Getting the agent ready.")
            return SessionInfo("s", emptyList(), null)
          }
          override fun prompt(text: String): Flow<AgentEvent> = flow { emit(AgentEvent.Notice("heard $text")); emit(AgentEvent.TurnEnded("end_turn")) }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val f = fixture(background, agent)
      f.session.send(j3.agents.Message("look", attachments(home)))
      f.session.removeQueued(f.session.queued.value.single().id)
      f.session.send("go")
      assertEquals(
        listOf("Getting the agent ready.", "Not sent: This agent does not take images. The message is in the queue: edit it or remove it.", "go", "heard go"),
        f.store.transcript(f.id).map { (it as? TranscriptItem.Notice)?.text ?: (it as TranscriptItem.UserMessage).text },
      )
      assertEquals(j3.threads.TurnOutcome.DONE, f.store.get(f.id)!!.outcome)
    }
  }

  @Test
  fun `a message with eleven images is not sent, stays in the queue, and the thread says why`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background)
      val images = (1..11).map { n ->
        val file = home.resolve("shot$n.png").also { java.nio.file.Files.write(it, byteArrayOf(1, 2, 3, 4)) }
        j3.agents.Attachment(file.toString(), "shot$n.png", j3.agents.AttachmentKind.IMAGE, "image/png")
      }
      var accepted = 0
      f.session.send(j3.agents.Message("attached", images)) { accepted++ }
      assertEquals(0, accepted)
      assertEquals(listOf("Not sent: A message can carry at most 10 images; this one has 11. The message is in the queue: edit it or remove it."),
                   f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().map { it.text })
      assertEquals(emptyList<TranscriptItem>(), f.store.transcript(f.id).filter { it is TranscriptItem.AgentMessage || it is TranscriptItem.UserMessage })
      assertEquals(images, f.session.queued.value.single().attachments)
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
      // Steered into a running turn it is not handed to the agent either: it waits, and is refused when its turn comes.
      f.session.removeQueued(f.session.queued.value.single().id)
      f.store.update(f.id) { it.copy(modelId = ReplayAgent.SLOW) }
      val g = ThreadSession(f.id, f.store, AgentDefinitions.replay, background)
      val turn = launch { g.send("long") }
      while (f.store.transcript(f.id).none { it is TranscriptItem.AgentMessage }) delay(10)
      g.steer(j3.agents.Message("look", images)).join()
      assertEquals(images, g.queued.value.single().attachments)
      turn.join()
      assertEquals(listOf("long"), f.store.transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertFalse(f.store.transcript(f.id).filterIsInstance<TranscriptItem.AgentMessage>().any { it.text.contains("[steered") })
      assertEquals(2, f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().count { it.text.startsWith("Not sent: A message can carry at most 10 images") })
    }
  }

  @Test
  fun `a call still open when the turn is stopped is closed as interrupted, with its end time`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("showcase") }
      while (f.store.transcript(f.id).none { it is TranscriptItem.Permission }) delay(10)
      val open = f.store.transcript(f.id).first { it.key == "t1-tool-run-1" } as TranscriptItem.ToolCall
      assertEquals(listOf(j3.agents.ToolStatus.PENDING, false, null), listOf(open.status, open.interrupted, open.endedAt))
      assertNotNull(open.startedAt)
      f.session.stop()
      turn.join()
      val items = f.store.transcript(f.id)
      val closed = items.first { it.key == "t1-tool-run-1" } as TranscriptItem.ToolCall
      assertEquals(listOf(j3.agents.ToolStatus.FAILED, true), listOf(closed.status, closed.interrupted))
      assertTrue(closed.endedAt!! >= closed.startedAt!!)
      // It stays where it was in the conversation, and the calls that had finished are as they were.
      assertEquals(listOf("t1-tool-read-1", "t1-tool-edit-1", "t1-tool-run-1"), items.filterIsInstance<TranscriptItem.ToolCall>().map { it.key })
      assertEquals(listOf(false, false), items.filterIsInstance<TranscriptItem.ToolCall>().take(2).map { it.interrupted })
      // What is on disk says the same.
      assertEquals(closed, ThreadStore().transcript(f.id).first { it.key == "t1-tool-run-1" })
    }
  }

  /**
   * An agent that reports its open call as failed when its permission request is dismissed, and only then hears of
   * the cancel. With [failsBeforeStop] the call fails by itself first, and the Stop comes while the turn goes on.
   */
  private fun failsOnStop(failsBeforeStop: Boolean = false, kind: String = "execute"): AgentDefinition = AgentDefinition("fake", "Fake") {
    object : AgentConnection {
      private val cancelled = kotlinx.coroutines.CompletableDeferred<Unit>()
      override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
      override fun prompt(text: String): Flow<AgentEvent> = flow {
        val failed = AgentEvent.ToolCallUpdated("run-1", j3.agents.ToolStatus.FAILED, null, null, null)
        emit(AgentEvent.ToolCallStarted("run-1", "Run echo hello", kind))
        if (failsBeforeStop) {
          emit(failed)
          emit(AgentEvent.MessageChunk("It failed."))
        }
        else {
          emit(AgentEvent.PermissionAsked("p1", "run-1", "Run `echo hello`?", listOf(j3.agents.PermissionChoice("allow", "Allow", allows = true))))
        }
        cancelled.await()
        // What the dismissed request leads to comes first; the agent has not seen the cancel yet.
        emit(failed)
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

  @Test
  fun `a call the agent reports as failed after Stop is shown as interrupted`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, failsOnStop())
      val turn = launch { f.session.send("go") }
      while (f.store.transcript(f.id).none { it is TranscriptItem.Permission }) delay(10)
      f.session.stop()
      turn.join()
      val closed = f.store.transcript(f.id).first { it.key == "t1-tool-run-1" } as TranscriptItem.ToolCall
      assertEquals(listOf(j3.agents.ToolStatus.FAILED, true), listOf(closed.status, closed.interrupted))
      assertNotNull(closed.endedAt)
      assertEquals(closed, ThreadStore().transcript(f.id).first { it.key == "t1-tool-run-1" })
    }
  }

  @Test
  fun `a call that failed before Stop stays failed when the agent repeats its end after Stop`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, failsOnStop(failsBeforeStop = true))
      val turn = launch { f.session.send("go") }
      while (f.store.transcript(f.id).none { it is TranscriptItem.AgentMessage }) delay(10)
      f.session.stop()
      turn.join()
      val closed = f.store.transcript(f.id).first { it.key == "t1-tool-run-1" } as TranscriptItem.ToolCall
      assertEquals(listOf(j3.agents.ToolStatus.FAILED, false), listOf(closed.status, closed.interrupted))
    }
  }

  @Test
  fun `a connection that runs in another folder than the thread works in is not used again`() = withTempHome { home ->
    agentTest { background ->
      val started = CopyOnWriteArrayList<String>()
      val closed = CopyOnWriteArrayList<String>()
      val agent = AgentDefinition("fake", "Fake") {
        object : AgentConnection {
          private var folder = ""
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
            folder = cwd.toString()
            started += folder
            return SessionInfo("s", emptyList(), null)
          }
          override fun prompt(text: String): Flow<AgentEvent> = flow { emit(AgentEvent.MessageChunk("in $folder")); emit(AgentEvent.TurnEnded("end_turn")) }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() { closed += folder }
        }
      }
      val f = fixture(background, agent)
      val worktree = java.nio.file.Files.createDirectories(home.resolve("worktree")).toString()
      f.store.update(f.id) { it.copy(worktreePath = worktree) }
      f.session.send("one")
      assertEquals(worktree, f.session.connectionFolder)
      f.session.send("two")
      assertEquals(listOf(worktree), started.toList())
      // The thread lost its worktree, as when a clean-up took it: the agent in the old folder is let go.
      f.store.update(f.id) { it.copy(worktreePath = null) }
      f.session.send("three")
      assertEquals(listOf(worktree, "/tmp"), started.toList())
      assertEquals(listOf(worktree), closed.toList())
      assertEquals("/tmp", f.session.connectionFolder)
      assertEquals("in /tmp", (f.store.transcript(f.id).last { it is TranscriptItem.AgentMessage } as TranscriptItem.AgentMessage).text)
      f.session.close()
      assertEquals(null, f.session.connectionFolder)
    }
  }

  @Test
  fun `an agent that a session let go is noted with its folder until it has ended`() = withTempHome { home ->
    agentTest { background ->
      val ends = CopyOnWriteArrayList<java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>>()
      val agent = AgentDefinition("fake", "Fake") {
        object : AgentConnection {
          override val ended = java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>().also { ends += it }
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
          override fun prompt(text: String): Flow<AgentEvent> = flow { emit(AgentEvent.TurnEnded("end_turn")) }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val store = ThreadStore()
      val id = store.create("/tmp", agent.id, null, "New thread").id
      val ending = EndingAgents()
      val session = ThreadSession(id, store, agent, background, ending = ending)
      val worktree = java.nio.file.Files.createDirectories(home.resolve("worktree")).toString()
      store.update(id) { it.copy(worktreePath = worktree) }
      session.send("one")
      assertEquals(listOf(worktree, emptyList<String>()), listOf(session.connectionFolder, ending.folders()))
      // The thread lost its worktree: the agent in it is let go, and is ending there until its stop is over.
      store.update(id) { it.copy(worktreePath = null) }
      session.send("two")
      assertEquals(listOf("/tmp", listOf(worktree)), listOf(session.connectionFolder, ending.folders()))
      assertEquals(listOf(ends[0]), ending.endsIn { it == worktree })
      session.close()
      assertEquals(listOf(null, listOf(worktree, "/tmp")), listOf(session.connectionFolder, ending.folders()))
      ends[1].complete(j3.agents.AgentEnd())
      assertEquals(listOf(worktree), ending.folders())
      // A stop that left a process: the agent is ending in the folder for as long as that process runs.
      val process = ProcessBuilder("/bin/sleep", "60").start()
      try {
        ends[0].complete(j3.agents.AgentEnd(listOf(process.toHandle())))
        assertEquals(listOf(worktree), ending.folders())
        assertEquals(listOf(ends[0]), ending.endsIn { it == worktree })
        process.destroyForcibly().onExit().get(5, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(emptyList<String>(), ending.folders())
        assertEquals(emptyList<Any>(), ending.endsIn { true })
      }
      finally {
        process.destroyForcibly()
      }
    }
  }

  /** An agent that says in which folder it was started, and whose start waits for [mayStart]. */
  private fun startedIn(folders: MutableList<String>, mayStart: kotlinx.coroutines.CompletableDeferred<Unit>): AgentDefinition = AgentDefinition("fake", "Fake") {
    object : AgentConnection {
      override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
        folders += cwd.toString()
        mayStart.await()
        return SessionInfo("s", emptyList(), null)
      }
      override fun prompt(text: String): Flow<AgentEvent> = flow { emit(AgentEvent.TurnEnded("end_turn")) }
      override suspend fun answerPermission(requestId: String, choiceId: String?) {}
      override suspend fun selectModel(modelId: String) {}
      override suspend fun selectEffort(effortId: String) {}
      override suspend fun selectMode(modeId: String) = true
      override suspend fun cancel() {}
      override fun close() {}
    }
  }

  @Test
  fun `an agent is not started in a folder that a clean-up has, and then starts where the thread works by then`() = withTempHome { home ->
    agentTest { background ->
      val started = CopyOnWriteArrayList<String>()
      val store = ThreadStore()
      val project = java.nio.file.Files.createDirectories(home.resolve("project")).toRealPath().toString()
      val worktree = java.nio.file.Files.createDirectories(home.resolve("worktree")).toRealPath().toString()
      val id = store.create(project, "fake", null, "New thread").id
      store.update(id) { it.copy(worktreePath = worktree) }
      val folders = j3.worktrees.AgentFolders()
      val session = ThreadSession(id, store, startedIn(started, kotlinx.coroutines.CompletableDeferred(Unit)), background, folders = folders)
      val taken = folders.take(worktree)!!
      val turn = launch { session.send("one") }
      // The turn is on its way before the folder is looked at.
      kotlinx.coroutines.withTimeout(10_000) { while (store.get(id)?.turnStartedAt == null) delay(20) }
      delay(300)
      assertEquals(emptyList<String>(), started.toList(), "the agent was started in a folder that a clean-up has")
      // The clean-up took the worktree from the thread and removed it.
      store.update(id) { it.copy(worktreePath = null) }
      java.nio.file.Files.delete(Path.of(worktree))
      folders.release(taken)
      kotlinx.coroutines.withTimeout(10_000) { turn.join() }
      assertEquals(listOf(project), started.toList())
      assertEquals(project, session.connectionFolder)
    }
  }

  @Test
  fun `a folder in which an agent is being started is not given to a clean-up, and is once the session names it`() = withTempHome { home ->
    agentTest { background ->
      val started = CopyOnWriteArrayList<String>()
      val mayStart = kotlinx.coroutines.CompletableDeferred<Unit>()
      val store = ThreadStore()
      val project = java.nio.file.Files.createDirectories(home.resolve("project")).toRealPath().toString()
      val id = store.create(project, "fake", null, "New thread").id
      val folders = j3.worktrees.AgentFolders()
      val session = ThreadSession(id, store, startedIn(started, mayStart), background, folders = folders)
      val turn = launch { session.send("one") }
      kotlinx.coroutines.withTimeout(10_000) { while (started.isEmpty()) delay(20) }
      // The agent is starting: no session names the folder yet.
      assertEquals(listOf<Any?>(null, null), listOf(session.connectionFolder, folders.take(project)))
      mayStart.complete(Unit)
      kotlinx.coroutines.withTimeout(10_000) { turn.join() }
      // From here the session names the folder, and whoever cleans up asks the sessions.
      assertEquals(project, session.connectionFolder)
      assertNotNull(folders.take(project))
    }
  }

  @Test
  fun `Stop ends a turn that waits for a folder a clean-up has, and no agent is started`() = withTempHome { home ->
    agentTest { background ->
      val started = CopyOnWriteArrayList<String>()
      val store = ThreadStore()
      val project = java.nio.file.Files.createDirectories(home.resolve("project")).toRealPath().toString()
      val id = store.create(project, "fake", null, "New thread").id
      val asked = kotlinx.coroutines.CompletableDeferred<Unit>()
      val folders = object : j3.worktrees.AgentFolders() {
        override suspend fun starting(folder: String, giveUp: kotlinx.coroutines.Deferred<Unit>?): String? {
          asked.complete(Unit)
          return super.starting(folder, giveUp)
        }
      }
      val session = ThreadSession(id, store, startedIn(started, kotlinx.coroutines.CompletableDeferred(Unit)), background, folders = folders)
      val taken = folders.take(project)!!
      val turn = launch { session.send("one") }
      // The turn has asked for the folder: it is past every look at Stop that comes before the wait.
      kotlinx.coroutines.withTimeout(10_000) { asked.await() }
      session.stop()
      val ended = kotlinx.coroutines.withTimeoutOrNull(5_000) { turn.join() } != null
      try {
        assertTrue(ended, "the turn still waits for the folder after Stop")
        assertEquals(emptyList<String>(), started.toList())
        assertEquals(listOf("Stopped."), store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text })
        assertEquals(listOf<Any?>(ThreadState.IDLE, j3.threads.TurnOutcome.STOPPED), listOf(store.get(id)?.state, store.get(id)?.outcome))
      }
      finally {
        folders.release(taken)
        turn.join()
      }
      // Nothing of the stopped turn is left on the folder: a clean-up gets it, and the next message starts the agent.
      folders.release(folders.take(project)!!)
      session.send("two")
      assertEquals(listOf(project), started.toList())
    }
  }

  @Test
  fun `a turn that was stopped as its wait for a folder ended does not start the agent`() = withTempHome { home ->
    agentTest { background ->
      val started = CopyOnWriteArrayList<String>()
      val store = ThreadStore()
      val project = java.nio.file.Files.createDirectories(home.resolve("project")).toRealPath().toString()
      val id = store.create(project, "fake", null, "New thread").id
      lateinit var session: ThreadSession
      val waits = kotlinx.coroutines.CompletableDeferred<Unit>()
      // The folder is given the moment Stop was asked for: the wait ends by itself, not by the Stop.
      val folders = object : j3.worktrees.AgentFolders() {
        override suspend fun starting(folder: String, giveUp: kotlinx.coroutines.Deferred<Unit>?): String? {
          waits.complete(Unit)
          kotlinx.coroutines.withTimeout(10_000) { while (!session.stopIsRequested) delay(20) }
          return super.starting(folder, null)
        }
      }
      session = ThreadSession(id, store, startedIn(started, kotlinx.coroutines.CompletableDeferred(Unit)), background, folders = folders)
      val turn = launch { session.send("one") }
      kotlinx.coroutines.withTimeout(10_000) { waits.await() }
      session.stop()
      kotlinx.coroutines.withTimeout(10_000) { turn.join() }
      assertEquals(emptyList<String>(), started.toList())
      assertEquals(listOf("Stopped."), store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text })
      assertNotNull(folders.take(project))
    }
  }

  @Test
  fun `closing ends a turn that waits for a folder a clean-up has, and no agent is started when the folder is free again`() = withTempHome { home ->
    agentTest { background ->
      val started = CopyOnWriteArrayList<String>()
      val store = ThreadStore()
      val project = java.nio.file.Files.createDirectories(home.resolve("project")).toRealPath().toString()
      val id = store.create(project, "fake", null, "New thread").id
      val asked = kotlinx.coroutines.CompletableDeferred<Unit>()
      val folders = object : j3.worktrees.AgentFolders() {
        override suspend fun starting(folder: String, giveUp: kotlinx.coroutines.Deferred<Unit>?): String? {
          asked.complete(Unit)
          return super.starting(folder, giveUp)
        }
      }
      val session = ThreadSession(id, store, startedIn(started, kotlinx.coroutines.CompletableDeferred(Unit)), background, folders = folders)
      val taken = folders.take(project)!!
      val turn = launch { session.send("one") }
      kotlinx.coroutines.withTimeout(10_000) { asked.await() }
      session.close()
      val ended = kotlinx.coroutines.withTimeoutOrNull(5_000) { turn.join() } != null
      try {
        assertTrue(ended, "the turn still waits for the folder after the close")
      }
      finally {
        folders.release(taken)
        turn.join()
      }
      assertEquals(emptyList<String>(), started.toList())
      assertEquals(listOf(CLOSED_IN_WAIT), store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text })
      assertEquals(listOf<Any?>(ThreadState.IDLE, j3.threads.TurnOutcome.FAILED), listOf(store.get(id)?.state, store.get(id)?.outcome))
      assertFalse(session.stopIsRequested)
      // Nothing of the closed turn is left on the folder. The session is used again: its next message starts the agent.
      folders.release(folders.take(project)!!)
      session.send("two")
      assertEquals(listOf(project), started.toList())
    }
  }

  @Test
  fun `a turn that was closed as its wait for a folder ended does not start the agent`() = withTempHome { home ->
    agentTest { background ->
      val started = CopyOnWriteArrayList<String>()
      val store = ThreadStore()
      val project = java.nio.file.Files.createDirectories(home.resolve("project")).toRealPath().toString()
      val id = store.create(project, "fake", null, "New thread").id
      val waits = kotlinx.coroutines.CompletableDeferred<Unit>()
      val closed = kotlinx.coroutines.CompletableDeferred<Unit>()
      // The folder is given the moment the session was closed: the wait ends by itself, not by the close.
      val folders = object : j3.worktrees.AgentFolders() {
        override suspend fun starting(folder: String, giveUp: kotlinx.coroutines.Deferred<Unit>?): String? {
          waits.complete(Unit)
          kotlinx.coroutines.withTimeout(10_000) { closed.await() }
          return super.starting(folder, null)
        }
      }
      val session = ThreadSession(id, store, startedIn(started, kotlinx.coroutines.CompletableDeferred(Unit)), background, folders = folders)
      val turn = launch { session.send("one") }
      kotlinx.coroutines.withTimeout(10_000) { waits.await() }
      session.close()
      closed.complete(Unit)
      kotlinx.coroutines.withTimeout(10_000) { turn.join() }
      assertEquals(emptyList<String>(), started.toList())
      assertEquals(listOf(CLOSED_IN_WAIT), store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text })
      assertNotNull(folders.take(project))
    }
  }

  @Test
  fun `an agent whose stop could not tell what is left, or failed, stays noted`() {
    val ending = EndingAgents()
    ending.note("/w/unsure", java.util.concurrent.CompletableFuture.completedFuture(j3.agents.AgentEnd(unsure = true)))
    ending.note("/w/failed", java.util.concurrent.CompletableFuture.failedFuture(IllegalStateException("the stop failed")))
    ending.note("/w/ended", java.util.concurrent.CompletableFuture.completedFuture(j3.agents.AgentEnd()))
    assertEquals(listOf("/w/unsure", "/w/failed"), ending.folders())
    assertEquals(1, ending.endsIn { it == "/w/unsure" }.size)
  }

  @Test
  fun `an agent that has ended is not kept, and of one whose stop could not tell only the folder is`() {
    val ending = EndingAgents()
    val ends = List(3) { java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>() }
    ends.forEachIndexed { index, end -> ending.note("/w/$index", end) }
    assertEquals(3, ending.noted())
    // Dropped when its stop is over: nobody has to ask first.
    ends[0].complete(j3.agents.AgentEnd())
    assertEquals(2, ending.noted())
    val process = ProcessBuilder("/bin/sleep", "60").start()
    try {
      // A stop that could not tell: the folder stays noted, and no process is held for it.
      ends[1].complete(j3.agents.AgentEnd(listOf(process.toHandle()), unsure = true))
      val kept = ending.endsIn { it == "/w/1" }.single().get()
      assertEquals(listOf(true, emptyList<ProcessHandle>()), listOf(kept.unsure, kept.notEnded))
      // A stop that left a process: dropped when another agent is noted after that process has ended.
      ends[2].complete(j3.agents.AgentEnd(listOf(process.toHandle())))
      assertEquals(2, ending.noted())
      process.destroyForcibly().onExit().get(5, java.util.concurrent.TimeUnit.SECONDS)
      ending.note("/w/3", java.util.concurrent.CompletableFuture())
      assertEquals(2, ending.noted())
      assertEquals(listOf("/w/1", "/w/3"), ending.folders())
    }
    finally {
      process.destroyForcibly()
    }
  }

  @Test
  fun `an agent that failed to start is noted with its folder, also when its close throws`() = withTempHome {
    agentTest { background ->
      val end = java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>()
      val agent = AgentDefinition("fake", "Fake") {
        object : AgentConnection {
          override val ended = end
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo = error("the agent did not answer")
          override fun prompt(text: String): Flow<AgentEvent> = flow { emit(AgentEvent.TurnEnded("end_turn")) }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() = error("the close failed")
        }
      }
      val store = ThreadStore()
      val id = store.create("/tmp", agent.id, null, "New thread").id
      val ending = EndingAgents()
      val session = ThreadSession(id, store, agent, background, ending = ending)
      runCatching { session.send("one") }
      assertEquals(listOf("/tmp"), ending.folders())
      end.complete(j3.agents.AgentEnd())
      assertEquals(emptyList<String>(), ending.folders())
    }
  }

  @Test
  fun `subagents puts the children under their parents in the transcript, also the one that came first`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val watcher = watch(f, allow = true)
      f.session.send("subagents")
      watcher.cancel()
      val tools = f.store.transcript(f.id).filterIsInstance<TranscriptItem.ToolCall>()
      assertEquals(
        mapOf("t1-tool-agent-1" to listOf("t1-tool-a1-read", "t1-tool-a1-search", "t1-tool-a1-run"),
              "t1-tool-agent-2" to listOf("t1-tool-a2-read", "t1-tool-a2-edit", "t1-tool-a2-run")),
        tools.filter { it.parent != null }.groupBy({ it.parent!! }, { it.key }),
      )
      assertEquals(listOf("Task", "Task"), tools.filter { it.key in setOf("t1-tool-agent-1", "t1-tool-agent-2") }.map { it.toolName })
      assertEquals(2, tools.first { it.key == "t1-tool-a1-run" }.exitCode)
      assertTrue(tools.all { it.startedAt != null && it.endedAt != null && !it.interrupted }, tools.toString())
    }
  }
}

/**
 * An agent whose start waits until [letGo] is completed. When [endsOnClose], a close completes it, and the start then
 * fails as a closed agent's does. [started] completes when the start begins. [closes] counts the calls of [close],
 * and [closed] completes at the first. The start offers [models]. A model pick waits until [picked] is completed,
 * and [picking] completes when it begins. With [endsTurns] false a turn's events end with no end.
 */
internal class SlowStart(private val endsOnClose: Boolean = true, private val models: List<ModelChoice> = emptyList(), private val endsTurns: Boolean = true) : AgentConnection {
  val started = CompletableDeferred<Unit>()
  val letGo = CompletableDeferred<Unit>()
  val closes = AtomicInteger()
  val closed = CompletableDeferred<Unit>()
  val prompts = CopyOnWriteArrayList<String>()
  val picking = CompletableDeferred<Unit>()
  var picked: CompletableDeferred<Unit> = CompletableDeferred(Unit)

  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
    started.complete(Unit)
    letGo.await()
    if (endsOnClose && closes.get() > 0) throw IllegalStateException("The agent was closed.")
    return SessionInfo("slow", models, models.firstOrNull()?.id)
  }

  override fun prompt(text: String): Flow<AgentEvent> = flow {
    prompts += text
    if (endsTurns) emit(AgentEvent.TurnEnded("end_turn"))
  }
  override suspend fun answerPermission(requestId: String, choiceId: String?) {}
  override suspend fun selectModel(modelId: String) {
    picking.complete(Unit)
    picked.await()
  }
  override suspend fun selectEffort(effortId: String) {}
  override suspend fun selectMode(modeId: String) = true
  override suspend fun cancel() {}
  override fun close() {
    closes.incrementAndGet()
    closed.complete(Unit)
    if (endsOnClose) letGo.complete(Unit)
  }
}

