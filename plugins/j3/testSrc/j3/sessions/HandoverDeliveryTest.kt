package j3.sessions

import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.talk.ThreadFacts
import j3.threads.AgentIdentity
import j3.threads.AgentSegment
import j3.threads.HandoverState
import j3.threads.J3Thread
import j3.threads.PreviousAgent
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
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

/** The conversation counts as given only when the agent has taken the message that carried it (plan of #82, Call 3). */
class HandoverDeliveryTest {
  private val ended = AgentEvent.TurnEnded("end_turn")
  private val said = AgentEvent.MessageChunk("done")

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents) {
    val thread: J3Thread get() = store.get(id)!!
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>()
    fun last() = users().last()
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    /** Everything that went to an agent. */
    fun sent() = agents.claimed.map { it.second }
    fun answers(answer: suspend (String) -> List<AgentEvent>) { agents.next.answer = answer }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      while (!condition()) delay(5)
      what
    }
  }

  private fun fixture(scope: CoroutineScope, store: ThreadStore = ThreadStore(), notes: Boolean = false): Fixture {
    val agents = SwitchAgents()
    val id = store.create("/tmp", agents.claude.id, null, "New thread").id
    return Fixture(store, id, session(store, id, agents, scope, notes), agents)
  }

  private fun session(store: ThreadStore, id: String, agents: SwitchAgents, scope: CoroutineScope, notes: Boolean = false) =
    ThreadSession(id, store, agents.byId(store.get(id)!!.agentId)!!, scope, currentAgent = agents::byId, keepsNotes = notes, claudeConfig = { Path.of("/nonexistent-j3-test-config") })

  /** One turn, then a rewind of a second one: the conversation of the first is due. */
  private suspend fun rewound(scope: CoroutineScope, store: ThreadStore = ThreadStore()): Fixture {
    val f = fixture(scope, store)
    f.session.send("first")
    f.session.send("second")
    f.session.rewind(f.last().key, restoreFiles = false)
    assertTrue(f.thread.handoffDue)
    return f
  }

  /** A thread of the test's Claude Code with one turn, as a change to Codex leaves it: nothing went to Codex yet. */
  private fun switched(scope: CoroutineScope, notes: Boolean = false, change: (J3Thread) -> J3Thread = { it }): Fixture {
    val store = ThreadStore()
    val agents = SwitchAgents()
    val id = store.create("/tmp", agents.claude.id, null, "Totals").id
    store.append(id, TranscriptItem.UserMessage("t1-u", "Round the totals", agentId = agents.claude.id))
    store.append(id, TranscriptItem.AgentMessage("t1-m0", "Rounded."))
    store.flush(id)
    store.update(id) {
      change(it.copy(agentId = agents.codex.id, segment = 1, handoffDue = true, opening = true,
                     previous = PreviousAgent(AgentIdentity(agents.claude.id), "Claude Code", 0, sessionId = "claude-1")))
    }
    return Fixture(store, id, session(store, id, agents, scope, notes), agents)
  }

  private fun facts(id: String) = ThreadFacts(id, "Tidy routes", "Claude Code", "/tmp", ThreadState.IDLE, null, false)
  private fun carries(text: String) = HANDOFF_START in text

  /** The way back, whether the conversation is due, and whether only the user may start the agent. */
  private fun J3Thread.state() = Triple(previous != null, handoffDue, opening)

  @Test
  fun `the conversation stays due until the agent shows work on the message`() = withTempHome {
    agentTest { scope ->
      for (work in listOf(said, AgentEvent.ThoughtChunk("hm"), AgentEvent.ToolCallStarted("c", "ls", "execute"), ended)) {
        val f = rewound(scope)
        val seen = ArrayList<Boolean>()
        f.session.switchSeams.at = { step -> if (step == SwitchStep.RECORDED || step == SwitchStep.CLAIMING || step == SwitchStep.WORKED) seen += f.thread.handoffDue }
        f.answers { seen += f.thread.handoffDue; listOf(AgentEvent.CommandsAvailable(emptyList()), work, ended) }
        f.session.send("go on")
        assertEquals(listOf(true, true, true, true), seen)
        assertFalse(f.thread.handoffDue)
        assertTrue(carries(f.sent().last()))
        assertEquals(HandoverState.TAKEN, f.last().handover?.state)
        assertTrue(f.sent().last().startsWith(f.last().handover!!.text))
      }
    }
  }

  @Test
  fun `a usage update or a list of commands is no sign of work, and neither is a cancelled end`() = withTempHome {
    agentTest { scope ->
      val f = rewound(scope)
      f.answers { listOf(AgentEvent.CommandsAvailable(emptyList()), AgentEvent.Usage(j3.usage.ThreadUsage(1, 10)), AgentEvent.TurnEnded("cancelled")) }
      f.session.send("go on")
      assertTrue(f.thread.handoffDue)
      assertEquals(HandoverState.SENT, f.last().handover?.state)
      f.answers { listOf(said, ended) }
      f.session.send("again")
      assertTrue(carries(f.sent().last()))
      assertFalse(f.thread.handoffDue)
    }
  }

  @Test
  fun `a refusal before the claim keeps the conversation, the way back and the opening, and the message has no line`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      f.agents.next.onStart = { throw IllegalStateException("no such program") }
      f.session.send("go on")
      assertEquals(Triple(true, true, true), f.thread.state())
      assertFalse(f.thread.previous!!.tried)
      assertNull(f.last().handover)
      assertEquals(emptyList<String>(), f.sent())
    }
  }

  @Test
  fun `a sign-in refusal after the claim and without work keeps them too, and the way back knows that something went`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      f.answers { listOf(AgentEvent.Failed("sign in", signIn = true)) }
      f.session.send("go on")
      assertEquals(Triple(true, true, true), f.thread.state())
      assertTrue(f.thread.previous!!.tried)
      assertNull(f.last().handover)
      f.answers { listOf(said, ended) }
      f.session.send("again")
      assertEquals(2, f.sent().count(::carries))
      assertEquals(Triple(false, false, false), f.thread.state())
    }
  }

  @Test
  fun `work beats a later refusal`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      f.answers { listOf(said, AgentEvent.Failed("sign in", signIn = true)) }
      f.session.send("go on")
      assertEquals(Triple(false, false, false), f.thread.state())
      assertEquals(HandoverState.TAKEN, f.last().handover?.state)
      assertEquals(listOf(AgentSegment(0, AgentIdentity("claude-test"), "Claude Code")), f.thread.segments)
      assertTrue(f.thread.handoffIfNew)
    }
  }

  @Test
  fun `an agent that dies before any event keeps the conversation due, and there is no free way back`() = withTempHome {
    agentTest { scope ->
      for (death in listOf(emptyList(), listOf(AgentEvent.Failed("The agent stopped.")))) {
        val f = switched(scope)
        f.answers { death }
        f.session.send("go on")
        assertEquals(Triple(false, true, true), f.thread.state())
        assertEquals(1, f.thread.segments.size)
        assertEquals(HandoverState.SENT, f.last().handover?.state)
        f.answers { listOf(said, ended) }
        f.session.send("again")
        assertTrue(carries(f.sent().last()) && "User: go on" in f.sent().last())
        assertEquals(Triple(false, false, false), f.thread.state())
        assertEquals(1, f.thread.segments.size)
      }
    }
  }

  @Test
  fun `a Stop before the claim sends nothing and tells the agent nothing`() = withTempHome {
    agentTest { scope ->
      val f = rewound(scope)
      val before = f.sent().size
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) f.session.stop() }
      f.session.send("go on")
      assertEquals(before, f.sent().size)
      assertTrue(f.thread.handoffDue)
      assertNull(f.last().handover)
      assertEquals("Stopped.", f.notices().last())
      assertEquals(j3.threads.TurnOutcome.STOPPED, f.thread.outcome)
      f.session.switchSeams.at = null
      f.session.send("again")
      assertTrue(carries(f.sent().last()) && "User: go on" in f.sent().last())
    }
  }

  @Test
  fun `what went with a message that a Stop took back goes with the next one`() = withTempHome { home ->
    agentTest { scope ->
      val store = ThreadStore()
      Files.writeString(home.resolve("j3.json"), """{"never": ["git stash*"]}""")
      val agents = SwitchAgents()
      val source = store.create(home.toString(), agents.claude.id, null, "The other").id
      store.append(source, TranscriptItem.UserMessage("t1-u", "what the other said"))
      val id = store.create(home.toString(), agents.claude.id, null, "New thread").id
      store.update(id) { it.copy(continues = source, continuesTitle = "The other") }
      val f = Fixture(store, id, session(store, id, agents, scope, notes = true), agents)
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) f.session.stop() }
      f.session.send("go")
      assertEquals(source, f.thread.continues)
      assertFalse(f.thread.notesTold)
      assertNull(f.last().rulesSent)
      f.session.switchSeams.at = null
      f.session.send("again")
      val sent = f.sent().single()
      assertTrue("git stash*" in sent && "what the other said" in sent && store.notesFile(id).toString() in sent, sent)
      assertNull(f.thread.continues)
      assertTrue(f.thread.notesTold)
    }
  }

  @Test
  fun `a Stop before a steered message goes keeps it in the queue`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val held = CompletableDeferred<Unit>()
      f.answers { if (it == "first") held.await(); listOf(said, ended) }
      launch { f.session.send("first") }
      f.await("the turn runs") { f.sent() == listOf("first") }
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) f.session.stop() }
      f.session.steer(j3.agents.Message("second")).join()
      assertEquals(listOf("first"), f.sent())
      assertEquals(listOf("second"), f.session.queued.value.map { it.text })
      assertEquals(listOf("first"), f.users().map { it.text })
      held.complete(Unit)
      f.await("the session is idle") { !f.session.busy }
      assertEquals(listOf("second"), f.session.queued.value.map { it.text })
    }
  }

  @Test
  fun `what the agent does before the message goes is no work on it`() = withTempHome {
    agentTest { scope ->
      val f = rewound(scope)
      f.agents.next.before = listOf(said)
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) f.session.stop() }
      f.session.send("go on")
      assertTrue(f.thread.handoffDue)
      assertNull(f.last().handover)
    }
  }

  @Test
  fun `an empty word is no work`() = withTempHome {
    agentTest { scope ->
      val f = rewound(scope)
      f.answers { listOf(AgentEvent.MessageChunk(""), AgentEvent.ThoughtChunk(""), AgentEvent.Failed("sign in", signIn = true)) }
      f.session.send("go on")
      assertTrue(f.thread.handoffDue)
    }
  }

  @Test
  fun `a message is accepted when it goes, and given back when a Stop took it back`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val told = ArrayList<String>()
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) { told += "asked"; f.session.stop() } }
      f.session.submit(j3.agents.Message("go"), onAccepted = { told += "accepted" }, onDropped = { told += "dropped" })
      f.await("the session is idle") { !f.session.busy }
      assertEquals(listOf("asked", "dropped"), told)
      told.clear()
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) told += "asked" }
      f.answers { told += "sent"; listOf(said, ended) }
      f.session.submit(j3.agents.Message("go"), onAccepted = { told += "accepted" }, onDropped = { told += "dropped" })
      f.await("the session is idle") { !f.session.busy }
      assertEquals(listOf("asked", "accepted", "sent"), told)
    }
  }

  @Test
  fun `a close before the claim sends nothing, and what was due stays due`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val source = f.store.create("/tmp", f.agents.claude.id, null, "The other").id
      f.store.append(source, TranscriptItem.UserMessage("t1-u", "what the other said"))
      f.store.update(f.id) { it.copy(continues = source, continuesTitle = "The other") }
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) f.session.close() }
      f.session.send("go")
      assertEquals(emptyList<String>(), f.sent())
      assertEquals(source, f.thread.continues)
      assertEquals("The session was closed before the agent started. Nothing was sent.", f.notices().last())
    }
  }

  @Test
  fun `a steered message that a Stop took back waits, also when the turn is over by then`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val held = CompletableDeferred<Unit>()
      f.answers { if (it == "first") held.await(); listOf(said, ended) }
      launch { f.session.send("first") }
      f.await("the turn runs") { f.sent() == listOf("first") }
      f.session.switchSeams.at = {
        if (it == SwitchStep.CLAIMING) {
          f.session.stop()
          held.complete(Unit)
          f.await("the turn is over") { !f.session.busy }
        }
      }
      val told = ArrayList<String>()
      f.session.steer(j3.agents.Message("second"), onAccepted = { told += "accepted" }, onDropped = { told += "dropped" }, onWaiting = { told += "waiting" }).join()
      delay(100)
      assertFalse(f.session.busy)
      assertEquals(listOf("first"), f.sent())
      assertEquals(listOf("second"), f.session.queued.value.map { it.text })
      assertEquals(listOf("waiting"), told)
    }
  }

  /** An own turn of the agent that ends when the test says so. */
  private class OwnWork(val over: CompletableDeferred<Unit>) : j3.agents.OwnTurn {
    override val startedAt = System.currentTimeMillis()
    override val events = kotlinx.coroutines.flow.flow {
      over.await()
      emit(AgentEvent.MessageChunk("by myself"))
      emit(AgentEvent.TurnEnded("end_turn"))
    }
    override val endedBy: String? = null
    override fun end(reason: String) {}
  }

  @Test
  fun `a steered message that a Stop took back waits also when the agent works by itself by then, until the user says so`() = withTempHome {
    agentTest { scope ->
      for (sendsNow in listOf(true, false)) {
        val f = fixture(scope)
        val held = CompletableDeferred<Unit>()
        val own = CompletableDeferred<Unit>()
        f.answers { if (it == "first") held.await(); listOf(said, ended) }
        launch { f.session.send("first") }
        f.await("the turn runs") { f.sent() == listOf("first") }
        f.session.switchSeams.at = {
          if (it == SwitchStep.CLAIMING) {
            f.session.stop()
            held.complete(Unit)
            f.await("the turn is over") { !f.session.busy }
            f.agents.made.single().wakes(OwnWork(own))
            f.await("the agent works by itself") { f.session.busy }
          }
        }
        f.session.steer(j3.agents.Message("second")).join()
        f.session.switchSeams.at = null
        own.complete(Unit)
        f.await("the own turn is over") { !f.session.busy }
        assertEquals(listOf("first"), f.sent())
        assertEquals(listOf("second"), f.session.queued.value.map { it.text })
        if (sendsNow) f.session.sendNow(f.session.queued.value.single().id).join() else f.session.submit("third")
        f.await("it went") { f.session.queued.value.isEmpty() && !f.session.busy }
        assertEquals(if (sendsNow) listOf("first", "second") else listOf("first", "third", "second"), f.sent())
      }
    }
  }

  @Test
  fun `a close before a steered message goes does not call it steered`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val held = CompletableDeferred<Unit>()
      f.answers { if (it == "first") held.await(); listOf(said, ended) }
      launch { f.session.send("first") }
      f.await("the turn runs") { f.sent() == listOf("first") }
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) f.session.close() }
      f.session.steer(j3.agents.Message("second")).join()
      assertEquals(listOf("first"), f.sent())
      assertEquals(listOf("second"), f.session.queued.value.map { it.text })
      assertTrue(f.users().none { it.steer })
      f.session.switchSeams.at = null
      held.complete(Unit)
      f.await("the session is idle") { !f.session.busy }
    }
  }

  @Test
  fun `a steered message that was not sent in time is not called steered`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val held = CompletableDeferred<Unit>()
      f.answers { if (it == "first") held.await(); listOf(said, ended) }
      launch { f.session.send("first") }
      f.await("the turn runs") { f.sent() == listOf("first") }
      f.session.steerTimeoutMs = 100
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) awaitCancellation() }
      f.session.steer(j3.agents.Message("second")).join()
      assertEquals(listOf("second"), f.session.queued.value.map { it.text })
      assertEquals(emptyList<String>(), f.notices())
      f.session.switchSeams.at = null
      held.complete(Unit)
      f.await("both went") { f.sent() == listOf("first", "second") }
      f.await("the session is idle") { !f.session.busy }
      assertEquals(listOf(false, false), f.users().map { it.steer })
    }
  }

  @Test
  fun `a rewind is due after a restart, also when the finishing after a crash could not read the file`() = withTempHome { home ->
    agentTest { scope ->
      val f = switched(scope)
      val held = CompletableDeferred<Unit>()
      f.session.switchSeams.at = { if (it == SwitchStep.WORKED) { held.complete(Unit); awaitCancellation() } }
      val turn = scope.launch { f.session.send("go on") }
      withTimeout(10_000) { held.await() }
      val left = filesAtCrash(j3.J3Paths.threads(), home.resolve("crash"))
      turn.cancel()
      // The file cannot be read while the session starts, and can later.
      val file = left.resolve(f.id).resolve("transcript.jsonl")
      Files.move(file, home.resolve("away"))
      Files.createDirectory(file)
      val store = ThreadStore(left)
      store.update(f.id) { it.copy(state = ThreadState.IDLE) }
      val session = session(store, f.id, f.agents, scope)
      session.swept.join()
      assertTrue(store.get(f.id)!!.handoffDue)
      Files.delete(file)
      Files.move(home.resolve("away"), file)
      assertEquals("go on", session.rewind("t2-u", restoreFiles = false))
      val opened = ThreadStore(left)
      session(opened, f.id, f.agents, scope).swept.join()
      assertTrue(opened.get(f.id)!!.handoffDue)
    }
  }

  @Test
  fun `the record is on the disk before the claim`() = withTempHome {
    agentTest { scope ->
      val f = rewound(scope)
      var onDisk: TranscriptItem.UserMessage? = null
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) onDisk = ThreadStore().transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().last() }
      f.session.send("go on")
      assertEquals("go on" to HandoverState.OFFERED, onDisk!!.text to onDisk!!.handover?.state)
      assertEquals(f.last().handover!!.text, onDisk!!.handover!!.text)
    }
  }

  @Test
  fun `a record that cannot be written sends nothing, and the message is in the queue and not in the chat`() = withTempHome { home ->
    agentTest { scope ->
      val f = rewound(scope)
      val before = f.sent().size
      // Codes for a disk that takes nothing more: the file of the transcript is a folder when the record is written.
      val file = j3.J3Paths.threads().resolve(f.id).resolve("transcript.jsonl")
      val kept = home.resolve("kept.jsonl")
      f.agents.next.onStart = {
        f.store.flush(f.id)
        Files.move(file, kept)
        Files.createDirectory(file)
      }
      val back = ArrayList<String>()
      f.session.submit(j3.agents.Message("go on"), onAccepted = { back += "accepted" }, onDropped = { back += "dropped" }, onWaiting = { back += "waiting" })
      f.await("the session is idle") { !f.session.busy }
      assertEquals(before, f.sent().size)
      assertEquals(listOf("go on"), f.session.queued.value.map { it.text })
      assertEquals(listOf("waiting"), back)
      assertTrue(f.users().none { it.text == "go on" })
      assertTrue(f.thread.handoffDue)
      Files.delete(file)
      Files.move(kept, file)
      f.agents.next.onStart = {}
      f.session.sendNow(f.session.queued.value.single().id).join()
      assertTrue(carries(f.sent().last()))
    }
  }

  @Test
  fun `notes that were copied for a message whose record cannot be written are removed`() = withTempHome { home ->
    agentTest { scope ->
      val f = switched(scope, notes = true)
      val source = f.store.create("/tmp", f.agents.claude.id, null, "The other").id
      f.store.append(source, TranscriptItem.UserMessage("t1-u", "what the other said"))
      f.store.makeNotes(source)
      Files.writeString(f.store.notesFile(source), "## Decisions\n- hidden later\n")
      f.store.update(f.id) { it.copy(continues = source, continuesTitle = "The other") }
      val file = j3.J3Paths.threads().resolve(f.id).resolve("transcript.jsonl")
      f.agents.next.onStart = { f.store.flush(f.id); Files.move(file, home.resolve("kept.jsonl")); Files.createDirectory(file) }
      f.session.submit("go on")
      f.await("the session is idle") { !f.session.busy }
      assertEquals(listOf("go on"), f.session.queued.value.map { it.text })
      assertFalse(Files.exists(f.store.notesFile(f.id)))
    }
  }

  @Test
  fun `a crash at each barrier is read as the table says`() = withTempHome { home ->
    agentTest { scope ->
      for (step in SwitchStep.entries - SwitchStep.CHANGING) {
        val f = switched(scope)
        val held = CompletableDeferred<Unit>()
        f.session.switchSeams.at = { if (it == step) { held.complete(Unit); awaitCancellation() } }
        val turn = scope.launch { f.session.send("go on") }
        withTimeout(10_000) { held.await() }
        // What is on the disk at this moment, and nothing that the session writes when it is cut off.
        val left = filesAtCrash(j3.J3Paths.threads(), home.resolve("crash-$step"))
        turn.cancel()
        val store = ThreadStore(left)
        val agents = SwitchAgents()
        val again = Fixture(store, f.id, session(store, f.id, agents, scope), agents)
        again.session.swept.join()
        assertEquals("go on", again.last().text, "$step")
        val taken = step == SwitchStep.WORKED || step == SwitchStep.COMMITTING
        assertEquals(if (taken) Triple(false, false, false) else Triple(false, true, true), again.thread.state(), "$step")
        assertEquals(1, again.thread.segments.size, "$step")
        // Done twice it changes nothing.
        val written = again.thread
        session(store, f.id, agents, scope).swept.join()
        assertEquals(written, store.get(f.id), "$step")
        again.session.send("again")
        assertEquals(!taken, carries(again.sent().single()), "$step")
      }
    }
  }

  @Test
  fun `a crash after a message with both conversations was taken gives neither again`() = withTempHome { home ->
    agentTest { scope ->
      val f = switched(scope)
      val source = f.store.create("/tmp", f.agents.claude.id, null, "The other").id
      f.store.append(source, TranscriptItem.UserMessage("t1-u", "what the other said"))
      f.store.flush(source)
      f.store.update(f.id) { it.copy(continues = source, continuesTitle = "The other") }
      val held = CompletableDeferred<Unit>()
      f.session.switchSeams.at = { if (it == SwitchStep.WORKED) { held.complete(Unit); awaitCancellation() } }
      val turn = scope.launch { f.session.send("go on") }
      withTimeout(10_000) { held.await() }
      val store = ThreadStore(filesAtCrash(j3.J3Paths.threads(), home.resolve("crash")))
      turn.cancel()
      session(store, f.id, f.agents, scope).swept.join()
      assertEquals(null to false, store.get(f.id)!!.let { it.continues to it.handoffDue })
    }
  }

  @Test
  fun `a rewind right after a restart is due, also when a crash left a handover that was taken`() = withTempHome { home ->
    agentTest { scope ->
      val f = switched(scope)
      val held = CompletableDeferred<Unit>()
      f.session.switchSeams.at = { if (it == SwitchStep.WORKED) { held.complete(Unit); awaitCancellation() } }
      val turn = scope.launch { f.session.send("go on") }
      withTimeout(10_000) { held.await() }
      filesAtCrash(j3.J3Paths.threads(), home.resolve("crash"))
      turn.cancel()
      repeat(20) { n ->
        val store = ThreadStore(filesAtCrash(home.resolve("crash"), home.resolve("crash-$n")))
        val session = session(store, f.id, f.agents, scope)
        // A turn that a crash cut off is idle when j3 opens the thread again.
        store.update(f.id) { it.copy(state = ThreadState.IDLE) }
        assertEquals("go on", session.rewind("t2-u", restoreFiles = false))
        session.swept.join()
        assertTrue(store.get(f.id)!!.handoffDue)
      }
    }
  }

  @Test
  fun `a rewind after a handover that was taken is still due after a restart, also when it was undone`() = withTempHome {
    agentTest { scope ->
      for (undone in listOf(false, true)) {
        val store = ThreadStore()
        val f = rewound(scope, store)
        f.session.send("go on")
        f.session.send("more")
        f.session.rewind(f.last().key, restoreFiles = false)
        if (undone) assertTrue(f.session.undoRewind(f.store.transcript(f.id).filterIsInstance<TranscriptItem.Cut>().last().key))
        val opened = ThreadStore()
        val again = Fixture(opened, f.id, session(opened, f.id, f.agents, scope), f.agents)
        again.session.swept.join()
        assertTrue(again.thread.handoffDue)
        again.session.send("again")
        assertTrue(carries(again.sent().last()))
        store.delete(f.id)
      }
    }
  }

  @Test
  fun `a message of another thread, a note and a stop message do not carry it, and it stays due`() = withTempHome {
    agentTest { scope ->
      val f = rewound(scope)
      f.session.deliverFromThread(facts("other"), "Which file?", onDropped = {})
      f.await("it is over") { !f.session.busy }
      f.session.deliverFromThread(facts("other"), "It ended.", onDropped = {}, note = true)
      f.await("it is over") { !f.session.busy }
      assertTrue(f.session.submitIfIdle("Stop the command.", control = true))
      f.await("it is over") { !f.session.busy }
      assertTrue(f.session.submitIfIdle("continue"))
      f.await("it is over") { !f.session.busy }
      assertEquals(4, f.sent().size - 2)
      assertTrue(f.sent().none(::carries))
      assertTrue(f.thread.handoffDue)
      f.session.send("go on")
      assertTrue(carries(f.sent().last()))
      assertFalse(f.thread.handoffDue)
    }
  }

  @Test
  fun `a slash command does not carry it and closes the way back, and the message after carries it`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      f.session.send("/status")
      assertEquals(listOf("/status"), f.sent())
      assertEquals(Triple(false, true, true), f.thread.state())
      assertNull(f.last().handover)
      f.session.send("go on")
      assertTrue(carries(f.sent().last()))
      assertEquals(Triple(false, false, false), f.thread.state())
    }
  }

  @Test
  fun `with handoffIfNew a session that could not be resumed gets the conversation with this message, or with the next that can carry it`() = withTempHome {
    agentTest { scope ->
      for (first in listOf("go on", "/status")) {
        val f = switched(scope) { it.copy(handoffDue = false, opening = false, previous = null, handoffIfNew = true, sessionId = "gone", segments = listOf(AgentSegment(0, AgentIdentity("claude-test"), "Claude Code"))) }
        f.agents.next.resumes = { false }
        f.session.send(first)
        assertEquals(first == "go on", carries(f.sent().single()))
        assertTrue(f.notices().none { "does not remember" in it }, f.notices().toString())
        f.session.send("more")
        assertEquals(1, f.sent().count(::carries))
      }
    }
  }

  @Test
  fun `a thread that never switched and whose session is lost gives the conversation too, and says so once`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.session.send("first")
      val agents = SwitchAgents().apply { next.resumes = { false } }
      val again = Fixture(f.store, f.id, session(f.store, f.id, agents, scope), agents)
      again.session.send("second")
      assertTrue(carries(again.sent().single()))
      assertEquals(listOf("Claude Code started a new session. The conversation so far went with your message."), again.notices())
      assertFalse(again.thread.handoffIfNew || again.thread.handoffDue)
      again.session.send("third")
      assertEquals("third", again.sent().last())
      assertEquals(1, again.notices().size)
    }
  }

  @Test
  fun `it is not sent twice in one session after it was taken`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      f.session.send("go on")
      f.session.send("more")
      assertEquals(listOf(true, false), f.sent().map(::carries))
      assertEquals("more", f.sent().last())
    }
  }

  @Test
  fun `after a rewind the notes are not named to a new agent, and the whole outgoing text has only its known parts`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope, notes = true)
      f.store.makeNotes(f.id)
      f.session.send("go on")
      // The path of the notes, then the conversation, then the message. Nothing else.
      val handed = f.last().handover!!.text
      val note = j3.threads.notesFor("go on", f.store.notesFile(f.id).toString(), told = false, due = false)
      assertEquals(j3.threads.withNotes(note, withHandoff(handed, "go on")), f.sent().single())
      val cut = switched(scope, notes = true)
      cut.store.append(cut.id, TranscriptItem.UserMessage("t2-u", "hidden", agentId = "claude-test"))
      cut.store.append(cut.id, TranscriptItem.Cut("cut-1", "t2-u", 1))
      cut.store.makeNotes(cut.id)
      cut.session.send("go on")
      assertEquals(withHandoff(cut.last().handover!!.text, "go on"), cut.sent().single())
      assertFalse("hidden" in cut.sent().single())
    }
  }

  @Test
  fun `a thread that changed its agent hands over the text of the switch, and another thread the text of a rewind`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      f.session.send("go on")
      assertTrue("> User: Round the totals\n> Agent: Rounded.\n\n$HANDOFF_END" in f.sent().single())
      val single = rewound(scope)
      single.session.send("go on")
      assertTrue("> User: first\n\n> Agent: done\n\n$HANDOFF_END" in single.sent().last())
      assertNotNull(single.last().handover)
    }
  }
}
