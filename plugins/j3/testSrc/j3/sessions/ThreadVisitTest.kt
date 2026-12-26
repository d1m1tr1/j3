package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentEnd
import j3.agents.AgentEvent
import j3.agents.SessionInUse
import j3.agents.acp.ReadPlace
import j3.agents.acp.SaidMessage
import j3.agents.acp.SessionRead
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.talk.ThreadFacts
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.DurableState
import j3.threads.TerminalVisit
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.ThreadWaitingMessages
import j3.threads.TranscriptItem
import j3.threads.VisitMessage
import j3.threads.VisitState
import j3.threads.away
import j3.threads.endVisit
import j3.threads.scheduleDurableMessage
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** A thread goes on in the agent's own terminal program, and comes back (#30). The terminal, the reader and the agents are made up. */
class ThreadVisitTest {
  /** The record of the agent, as the reader gives it. */
  private class Link : VisitLink() {
    /** The read before, and each one after. Null: it cannot be read. */
    @Volatile var before: suspend () -> SessionRead? = { SessionRead(listOf(SaidMessage("m1", true, "First")), ReadPlace("c1", "m1")) }
    @Volatile var after: suspend () -> SessionRead? = { SessionRead(emptyList(), ReadPlace("c2", "m1")) }
    val asked = CopyOnWriteArrayList<Triple<String, String, ReadPlace?>>()
    override fun goes(agentId: String) = agentId == "claude-test" || agentId == "codex-test"
    @Volatile var atCanGo: () -> Unit = {}
    override fun canGo(agentId: String, sessionId: String): Boolean {
      atCanGo()
      return true
    }
    override suspend fun read(agent: AgentDefinition, sessionId: String, folder: Path, after: ReadPlace?): SessionRead? {
      asked += Triple(sessionId, folder.toString(), after)
      return if (after == null) before() else this.after()
    }
  }

  /** The app of one run of j3: its store, its agents and the terminal. */
  private class Run(val scope: CoroutineScope, val store: ThreadStore, val id: String, val agents: SwitchAgents, val link: Link, val ending: EndingAgents = EndingAgents()) {
    val session = ThreadSession(id, store, agents.byId(store.get(id)!!.agentId)!!, scope, currentAgent = agents::byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") }, visits = link, ending = ending)
    val thread get() = store.get(id)!!
    val state get() = thread.visit?.state
    val begun = CopyOnWriteArrayList<TerminalVisit>()
    var program = CompletableDeferred<Int?>()
    fun visits() = store.transcript(id).filterIsInstance<TranscriptItem.Visit>()
    fun sent() = agents.claimed.map { it.second }
    suspend fun go(start: suspend () -> VisitStart = { VisitStart(program) }): HandOver = session.handOver { visit, _ -> begun += visit; start() }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Visit ${thread.visit}, sent ${sent()}, queue ${session.queued.value.map { it.text }}", e) }
    }
    suspend fun idle() = await("the session is idle") { !session.busy }
    suspend fun says(text: String) { session.submit(text); idle() }
    suspend fun back() = await("the thread is back") { !thread.away && link.runs.isEmpty() }
    /** The agent of another thread writes. */
    fun hears(text: String) = session.deliverFromThread(ThreadFacts("other", "Other", "Codex", thread.projectPath, ThreadState.IDLE, null, false), text, onDropped = {})
    /** A wait on GitHub ends. */
    fun wakes(id: String) {
      store.note(this.id) { scheduleDurableMessage(it, DurableMessage(id, "The run ended.", DurableKind.AUTO_CONTINUATION)).thread }
      session.drainDurableMessages()
    }
    /** j3 is closed and starts again: with the files as they are now. */
    fun restart(): Run {
      session.close()
      store.flushAll()
      return Run(scope, ThreadStore(), id, agents, Link().also { it.before = link.before; it.after = link.after })
    }
  }

  private fun visitTest(folder: Path? = null, agent: (SwitchAgents) -> AgentDefinition = { it.claude }, body: suspend CoroutineScope.(Run) -> Unit): Unit = withTempHome { home ->
    agentTest { scope ->
      val work = folder ?: Files.createDirectories(home.resolve("work"))
      val agents = SwitchAgents()
      val store = ThreadStore()
      val id = store.create(work.toString(), agent(agents).id, null, "New thread").id
      val run = Run(scope, store, id, agents, Link())
      run.says("Hello")
      body(run)
    }
  }

  @Test
  fun `the agent is gone and the visit is on the disk before the terminal starts`() = visitTest { run ->
    val old = run.agents.made.single()
    old.plan.endsAtClose = false
    val going = async { run.go { assertTrue(run.store.get(run.id)!!.visit != null, "it is noted first"); VisitStart(run.program) } }
    run.await("the agent is closed") { old.closed }
    delay(100)
    assertEquals(emptyList<TerminalVisit>(), run.begun)
    assertEquals(0, run.link.asked.size, "the record is read when the writer is gone")
    old.ended.complete(AgentEnd())
    assertEquals(HandOver.InTerminal, going.await())
    val visit = run.begun.single()
    assertEquals(listOf(old.session, "claude-test", "c1", "m1"), listOf(visit.sessionId, visit.agentId, visit.cursor, visit.lastMessageId))
    assertEquals(visit, run.thread.visit)
    assertEquals(VisitState.IN_TERMINAL, run.state)
    assertFalse(run.session.connected)
    // One at a time.
    assertEquals(HandOver.Refused(VisitRefusal.AWAY), run.go())
  }

  @Test
  fun `an agent that does not end in time starts nothing, and the thread is as it was`() = visitTest { run ->
    val old = run.agents.made.single()
    old.plan.endsAtClose = false
    run.session.closingWaitMs = 200
    assertEquals(HandOver.NotClosed, run.go())
    assertEquals(HandOver.NotClosed, run.session.visitProblem.value)
    assertEquals(emptyList<TerminalVisit>(), run.begun)
    assertNull(run.thread.visit)
    old.ended.complete(AgentEnd())
    run.says("Again")
    assertEquals(listOf("Hello", "Again"), run.sent())
  }

  @Test
  fun `each reason not to go is said, and nothing is closed`() = visitTest { run ->
    val agent = run.agents.made.single()
    suspend fun refused(why: VisitRefusal) {
      assertEquals(why, run.session.visitRefusal(), "$why before the press")
      assertEquals(HandOver.Refused(why), run.go())
      assertFalse(agent.closed, "$why")
      assertNull(run.thread.visit)
    }
    assertNull(run.session.visitRefusal())
    val kept = run.thread
    suspend fun with(why: VisitRefusal, change: (j3.threads.J3Thread) -> j3.threads.J3Thread) {
      run.store.update(run.id, change)
      refused(why)
      run.store.update(run.id) { kept }
    }
    with(VisitRefusal.NO_SESSION) { it.copy(sessionId = null) }
    with(VisitRefusal.NO_SESSION) { it.copy(handoffDue = true) }
    with(VisitRefusal.SWITCHING) { it.copy(opening = true) }
    with(VisitRefusal.CLOSED) { it.copy(state = ThreadState.SETTLED) }
    with(VisitRefusal.AGENT) { it.copy(agentId = "gemini") }
    with(VisitRefusal.FOLDER) { it.copy(worktreePath = "/nonexistent-j3-test") }
    agent.plan.holds = { it == "Work" }
    run.session.submit("Work")
    run.await("the turn runs") { agent.holding.isCompleted }
    refused(VisitRefusal.WORKING)
    agent.finish()
    run.idle()
    val reservation = run.session.beginSwitch()!!
    refused(VisitRefusal.SWITCHING)
    run.session.submit("For later")
    run.session.endSwitch(reservation, changed = false)
    run.idle()
    refused(VisitRefusal.WAITING)
  }

  @Test
  fun `Codex in Plan does not go`() = visitTest(agent = { it.codex }) { run ->
    run.store.update(run.id) { it.copy(permissionMode = PermissionMode.PLAN) }
    // As the real one is called: the rule is of Codex, whichever way it is started.
    assertEquals(VisitRefusal.PLAN, run.session.visitRefusal())
  }

  @Test
  fun `work in the background keeps the thread here`() = visitTest { run ->
    val agent = run.agents.made.single()
    agent.plan.answer = { trialEvents() + AgentEvent.TurnEnded("end_turn") }
    run.says("Work on")
    run.await("the command runs") { run.session.liveWork.value.live.isNotEmpty() }
    assertEquals(HandOver.Refused(VisitRefusal.BACKGROUND), run.go())
    assertFalse(agent.closed)
  }

  @Test
  fun `the line says what was said and how long it took, and it starts nothing`() = visitTest { run ->
    run.link.after = { SessionRead(listOf(SaidMessage("m2", true, "Fix the tax line too."), SaidMessage("m3", false, "Done.")), ReadPlace("c2", "m3")) }
    val before = run.thread
    val items = run.store.transcript(run.id)
    assertEquals(HandOver.InTerminal, run.go())
    run.program.complete(0)
    run.back()
    val visit = run.begun.single()
    val line = run.visits().single()
    assertEquals(items + line, run.store.transcript(run.id))
    assertEquals(listOf(VisitMessage(true, "Fix the tax line too."), VisitMessage(false, "Done.")), line.messages)
    assertEquals(visit.startedAt, line.startedAt)
    assertTrue(line.endedAt!! >= visit.startedAt)
    assertEquals(Triple(before.sessionId, before.sessionId, ReadPlace("c1", "m1")), run.link.asked.last().let { Triple(it.first, run.thread.sessionId, it.third) })
    // What was read back is no turn, asks nothing, costs nothing and wakes nobody.
    delay(100)
    val now = run.thread
    assertEquals(before, now.copy(visit = null, updatedAt = before.updatedAt))
    assertEquals(1, run.agents.made.size)
    assertEquals(listOf("Hello"), run.sent())
    assertTrue(run.session.liveWork.value.entries.isEmpty())
    // The next message opens that conversation and no other.
    run.says("Go on")
    val opened = run.agents.made.last()
    assertEquals(before.sessionId to true, opened.askedToResume to opened.onlyResume)
    assertEquals("t2-u", run.store.transcript(run.id).filterIsInstance<TranscriptItem.UserMessage>().last().key)
    assertNull(run.thread.visit)
    assertFalse(run.agents.made.first().onlyResume)
  }

  @Test
  fun `a stay in which nothing was said leaves a line without messages`() = visitTest { run ->
    run.go()
    run.program.complete(1)
    run.back()
    assertEquals(emptyList<VisitMessage>(), run.visits().single().messages)
  }

  @Test
  fun `a message of another thread and a wake-up wait from the lock to the return, and go once`() {
    // Between the lock and the start, during the stay, and while the record is read.
    for (moment in 0..2) visitTest { run ->
      val reached = CompletableDeferred<Unit>()
      val go = CompletableDeferred<Unit>()
      val stands: suspend () -> Unit = { reached.complete(Unit); go.await() }
      if (moment == 0) run.link.before = { stands(); SessionRead(emptyList(), ReadPlace("c1", "m1")) }
      if (moment == 2) run.link.after = { stands(); SessionRead(emptyList(), ReadPlace("c2", "m1")) }
      val going = async { run.go() }
      if (moment > 0) going.await()
      if (moment == 2) run.program.complete(0)
      if (moment != 1) reached.await()
      assertEquals(true, run.hears("From the other"), "it waits, moment $moment")
      run.wakes("w1")
      delay(100)
      assertEquals(listOf("Hello"), run.sent())
      assertEquals(1, run.agents.made.size, "no agent is started, moment $moment")
      // It is kept for a restart.
      run.await("it is on the disk") { ThreadWaitingMessages.read(run.store, run.id).map { it.text } == listOf("From the other") }
      go.complete(Unit)
      going.await()
      run.program.complete(0)
      run.back()
      run.await("both went") { run.sent().size > 1 && run.session.queued.value.isEmpty() && !run.session.busy }
      val all = run.sent().drop(1).joinToString("\n")
      assertEquals(1, Regex("From the other").findAll(all).count(), all)
      assertEquals(1, Regex("The run ended").findAll(all).count(), all)
      assertTrue(run.agents.made.last().onlyResume)
      assertEquals(1, run.visits().size)
    }
  }

  @Test
  fun `what waited is there after a restart, and goes once after the return`() = visitTest { run ->
    run.go()
    run.hears("From the other")
    run.wakes("w1")
    run.await("it is on the disk") { ThreadWaitingMessages.read(run.store, run.id).isNotEmpty() }
    val hold = CompletableDeferred<Unit>()
    run.link.after = { hold.await(); SessionRead(emptyList(), ReadPlace("c2", "m1")) }
    val after = run.restart()
    assertTrue(after.thread.away)
    after.session.deliverStored()
    after.session.takeUpWaiting({}) { null }
    delay(100)
    assertEquals(listOf("Hello"), after.sent())
    hold.complete(Unit)
    after.await("both went") { after.sent().size > 1 && after.session.queued.value.isEmpty() && !after.session.busy }
    val all = after.sent().drop(1).joinToString("\n")
    assertEquals(1, Regex("From the other").findAll(all).count(), all)
    assertEquals(1, Regex("The run ended").findAll(all).count(), all)
    assertTrue(after.thread.durableMessages.none { it.state == DurableState.WAITING })
    // The program that ended with the old j3 says so late: nothing comes of it.
    run.program.complete(143)
    delay(100)
    // Its end was not seen, and nothing was said or changed there: maybe nothing ever ran, so no line says it did.
    assertEquals(emptyList<TranscriptItem.Visit>(), after.visits())
  }

  @Test
  fun `a Stop or a close before the terminal starts takes the hand over back`() {
    for (closes in listOf(false, true)) visitTest { run ->
      val reached = CompletableDeferred<Unit>()
      val go = CompletableDeferred<Unit>()
      run.link.before = { reached.complete(Unit); go.await(); null }
      val going = async { run.go() }
      reached.await()
      if (closes) run.session.close() else run.session.stop()
      go.complete(Unit)
      assertEquals(HandOver.Ended, going.await())
      assertEquals(emptyList<TerminalVisit>(), run.begun)
      assertNull(run.thread.visit)
      if (!closes) {
        run.says("Again")
        assertEquals(listOf("Hello", "Again"), run.sent())
      }
    }
  }

  @Test
  fun `a Stop during the stay and during the return changes nothing`() = visitTest { run ->
    val reached = CompletableDeferred<Unit>()
    val go = CompletableDeferred<Unit>()
    run.link.after = { reached.complete(Unit); go.await(); null }
    run.go()
    run.session.stop()
    assertEquals(VisitState.IN_TERMINAL, run.state)
    run.hears("From the other")
    run.program.complete(0)
    reached.await()
    run.session.stop()
    assertEquals(VisitState.RETURNING, run.state)
    go.complete(Unit)
    run.await("the message went") { run.sent().size == 2 }
    assertFalse(run.thread.userStopped)
  }

  @Test
  fun `the thread is closed and opened again while the program runs - it is still in the terminal`() = visitTest { run ->
    run.go()
    run.session.close()
    val again = Run(run.scope, run.store, run.id, run.agents, run.link)
    delay(100)
    assertEquals(VisitState.IN_TERMINAL, again.state)
    run.program.complete(0)
    again.back()
    assertEquals(1, again.visits().size)
    again.says("Go on")
    assertEquals(listOf("Hello", "Go on"), again.sent())
  }

  @Test
  fun `j3 is closed during the stay or the return - the next start is the return, and its line comes once`() {
    for (returning in listOf(false, true)) visitTest { run ->
      val reached = CompletableDeferred<Unit>()
      run.go()
      if (returning) {
        run.link.after = { reached.complete(Unit); CompletableDeferred<Unit>().await(); null }
        run.program.complete(0)
        reached.await()
      }
      run.link.after = { null }
      val after = run.restart()
      after.back()
      assertEquals(emptyList<VisitMessage>(), after.visits().single().messages)
      assertEquals(returning, after.visits().single().endedAt != null, "nobody saw the end of a terminal that ended with j3")
      after.session.close()
      after.store.flushAll()
      val third = Run(run.scope, ThreadStore(), run.id, run.agents, Link())
      delay(100)
      assertEquals(1, third.visits().size)
      third.says("Go on")
      assertEquals(listOf("Hello", "Go on"), third.sent())
    }
  }

  @Test
  fun `the line is written and j3 ends before the thread says so - no second one`() = visitTest { run ->
    run.go()
    val visit = run.thread.visit!!
    run.store.append(run.id, TranscriptItem.Visit(visitKey(visit), "claude-test", visit.startedAt, 5, messages = listOf(VisitMessage(true, "Kept"))))
    val after = run.restart()
    after.back()
    assertEquals(listOf(VisitMessage(true, "Kept")), after.visits().single().messages)
    assertEquals(0, after.link.asked.size, "nothing is read for it")
  }

  @Test
  fun `the folder of the worktree goes during the stay - the line comes without files and messages`(): Unit = withTempHome { home ->
    val tree = Files.createDirectories(home.resolve("tree"))
    agentTest { scope ->
      val agents = SwitchAgents()
      val store = ThreadStore()
      val id = store.create(home.toString(), agents.claude.id, null, "New thread", wantsWorktree = true).id
      store.update(id) { it.copy(worktreePath = tree.toString(), sessionId = "s1") }
      val run = Run(scope, store, id, agents, Link())
      assertEquals(HandOver.InTerminal, run.go())
      Files.delete(tree)
      run.program.complete(0)
      run.back()
      assertEquals(1, run.link.asked.size, "no reader is started in a folder that is gone")
      assertEquals(emptyList<VisitMessage>() to null, run.visits().single().let { it.messages to it.files })
    }
  }

  @Test
  fun `the line says how many files changed, and its snapshots are kept`() = withTempHome { home ->
    val repo = Files.createDirectories(home.resolve("repo"))
    fun git(vararg args: String) = assertEquals(0, ProcessBuilder(listOf("git", "-C", repo.toString(), "-c", "user.name=t", "-c", "user.email=t@example.com") + args).redirectErrorStream(true).start().also { it.inputStream.readAllBytes() }.waitFor())
    git("init", "-q")
    Files.writeString(repo.resolve("a.txt"), "a")
    git("add", ".")
    git("commit", "-qm", "a")
    visitTestIn(repo) { run ->
      run.go()
      assertNotNull(run.begun.single().checkpoint)
      Files.writeString(repo.resolve("a.txt"), "b")
      Files.writeString(repo.resolve("b.txt"), "b")
      run.program.complete(0)
      run.back()
      val line = run.visits().single()
      assertEquals(2, line.files)
      assertEquals(run.begun.single().checkpoint, line.before)
      assertTrue(run.session.referredForTest().containsAll(listOf(line.before, line.after)))
    }
  }

  private fun visitTestIn(folder: Path, body: suspend CoroutineScope.(Run) -> Unit) = agentTest { scope ->
    val agents = SwitchAgents()
    val store = ThreadStore()
    val run = Run(scope, store, store.create(folder.toString(), agents.claude.id, null, "New thread").id, agents, Link())
    run.says("Hello")
    body(run)
  }

  @Test
  fun `a terminal that does not start leaves the thread as it was`() = visitTest { run ->
    assertEquals(HandOver.NotStarted("the folder is gone"), run.go { VisitStart(null, "the folder is gone") })
    assertNull(run.thread.visit)
    assertTrue(run.session.visitProblem.value is HandOver.NotStarted)
    assertEquals(HandOver.InTerminal, run.go())
    assertNull(run.session.visitProblem.value)
    // No program ever ran in the terminal that was there.
    run.program.complete(null)
    run.await("it is as before") { run.thread.visit == null }
    assertEquals(emptyList<TranscriptItem.Visit>(), run.visits())
    assertTrue(run.session.visitProblem.value is HandOver.NotStarted)
    run.says("Again")
    assertEquals(listOf("Hello", "Again"), run.sent())
    assertNull(run.session.visitProblem.value)
  }

  @Test
  fun `a conversation that does not open again is kept, with a second try and a new one`() {
    for (elsewhere in listOf(false, true)) visitTest { run ->
      run.go()
      run.program.complete(0)
      run.back()
      val session = run.thread.sessionId
      val back = CopyOnWriteArrayList<String>()
      run.agents.next = SwitchAgents.Plan().also { it.onStart = { throw if (elsewhere) SessionInUse("in use") else j3.agents.SessionNotResumed("no") } }
      run.session.submit(j3.agents.Message("Go on"), onNotStarted = { back += "Go on" })
      run.idle()
      assertEquals(listOf("Go on"), back)
      assertEquals(VisitState.CANNOT_RETURN to elsewhere, run.thread.visit!!.let { it.state to it.elsewhere })
      assertEquals(session, run.thread.sessionId)
      // Nothing goes meanwhile.
      run.hears("From the other")
      delay(100)
      assertEquals(2, run.agents.made.size)
      run.agents.next = SwitchAgents.Plan()
      if (elsewhere) {
        run.session.tryReturnAgain()
        run.await("the message went") { run.sent().size == 2 && !run.session.busy }
        assertEquals(session to true, run.agents.made.last().let { it.askedToResume to it.onlyResume })
        assertEquals(session, run.thread.sessionId)
      }
      else {
        assertTrue(run.session.startNewAfterVisit())
        run.await("the message went") { run.sent().size == 2 && !run.session.busy }
        assertEquals(null to false, run.agents.made.last().let { it.askedToResume to it.onlyResume })
        // The conversation goes with the user's next message, as after every new start.
        run.says("Go on")
        assertTrue("Hello" in run.sent().last(), "the conversation goes with it: ${run.sent().last()}")
      }
      assertNull(run.thread.visit)
    }
  }

  @Test
  fun `a second hand over that was let in before the first one began takes nothing from it`() = visitTest { run ->
    val reached = CompletableDeferred<Unit>()
    val go = java.util.concurrent.CountDownLatch(1)
    // The second one has seen a thread that can go, and stands before the lock.
    run.link.atCanGo = { run.link.atCanGo = {}; reached.complete(Unit); go.await(10, java.util.concurrent.TimeUnit.SECONDS) }
    val second = async { run.go() }
    reached.await()
    assertEquals(HandOver.InTerminal, run.go())
    val visit = run.thread.visit
    go.countDown()
    assertEquals(HandOver.Refused(VisitRefusal.AWAY), second.await())
    assertEquals(visit, run.thread.visit)
    assertEquals(visit!!.id, run.link.runs[run.id]?.visitId, "the program that runs is still known")
  }

  @Test
  fun `the agent of a session that was closed is waited for by the next one, too`() = visitTest { run ->
    val old = run.agents.made.single()
    old.plan.endsAtClose = false
    run.session.close()
    val again = Run(run.scope, run.store, run.id, run.agents, run.link, run.ending)
    again.session.closingWaitMs = 200
    assertEquals(HandOver.NotClosed, again.go())
    assertEquals(emptyList<TerminalVisit>(), again.begun)
    assertNull(again.thread.visit)
    old.ended.complete(AgentEnd())
    assertEquals(HandOver.InTerminal, again.go())
  }

  @Test
  fun `an end of the program that is not told as one is an end`() {
    for (cancelled in listOf(false, true)) visitTest { run ->
      run.go()
      if (cancelled) run.program.cancel() else run.program.completeExceptionally(java.io.IOException("lost"))
      run.back()
      assertEquals(1, run.visits().size)
    }
  }

  @Test
  fun `a conversation that did not open again waits for the user after a restart, too`() = visitTest { run ->
    run.go()
    run.program.complete(0)
    run.back()
    run.agents.next = SwitchAgents.Plan().also { it.onStart = { throw SessionInUse("in use") } }
    run.says("Go on")
    run.hears("From the other")
    run.await("it is on the disk") { ThreadWaitingMessages.read(run.store, run.id).isNotEmpty() }
    val after = run.restart()
    after.session.takeUpWaiting({}) { null }
    delay(100)
    assertEquals(VisitState.CANNOT_RETURN to true, after.thread.visit!!.let { it.state to it.elsewhere })
    assertEquals(2, after.agents.made.size, "nothing starts by itself")
    after.agents.next = SwitchAgents.Plan()
    after.session.tryReturnAgain()
    after.await("the message went") { after.sent().size == 2 && !after.session.busy }
    assertTrue(after.agents.made.last().onlyResume)
  }

  @Test
  fun `the thread is closed and opened again while it is read back - one return, and what waits goes on`() = visitTest { run ->
    val reached = CompletableDeferred<Unit>()
    val go = CompletableDeferred<Unit>()
    run.link.after = { reached.complete(Unit); go.await(); SessionRead(listOf(SaidMessage("m2", true, "There")), ReadPlace("c2", "m2")) }
    run.go()
    run.program.complete(0)
    reached.await()
    run.session.close()
    val again = Run(run.scope, run.store, run.id, run.agents, run.link)
    again.hears("From the other")
    delay(100)
    assertEquals(2, run.link.asked.size, "it is not read twice at a time")
    go.complete(Unit)
    again.await("the message went") { again.sent().size == 2 }
    assertEquals(listOf(VisitMessage(true, "There")), again.visits().single().messages)
    assertEquals(2, run.link.asked.size)
  }

  @Test
  fun `the thread is deleted while it is read back - nothing is written for it, and one that stays comes back`() {
    for (stays in listOf(false, true)) visitTest { run ->
      val reached = CompletableDeferred<Unit>()
      run.link.after = { reached.complete(Unit); CompletableDeferred<Unit>().await(); null }
      run.go()
      run.program.complete(0)
      reached.await()
      assertTrue(run.session.retire(2_000), "the deletion does not wait for the record")
      assertEquals(emptyList<TranscriptItem.Visit>(), run.visits())
      if (stays) {
        run.link.after = { null }
        run.session.revive()
        run.back()
        assertEquals(1, run.visits().size)
      }
    }
  }

  @Test
  fun `the agent is not changed while the thread is away, and the next one gets what was said there`() = visitTest { run ->
    run.link.after = { SessionRead(listOf(SaidMessage("m2", true, "Fix the tax line too."), SaidMessage("m3", false, "The tax line is fixed.")), ReadPlace("c2", "m3")) }
    val seen = run.session.switchSeen(run.agents.codex)!!
    run.go()
    assertEquals(SwitchResult.Refused("This thread is not back from the terminal yet."), run.session.switchAgent(run.agents.codex, seen))
    assertNull(run.session.switchSeen(run.agents.codex))
    assertEquals("claude-test", run.thread.agentId)
    run.program.complete(0)
    run.back()
    assertFalse(seen.sent.terminal)
    assertTrue(run.session.switchSeen(run.agents.codex)!!.sent.terminal)
    assertEquals(SwitchResult.Done, run.session.switchAgent(run.agents.codex, run.session.switchSeen(run.agents.codex)!!))
    run.says("Go on")
    assertFalse(run.agents.made.last().onlyResume, "it is another conversation")
    val sent = run.sent().last()
    assertTrue("Fix the tax line too." in sent && "The tax line is fixed." in sent, sent)
  }

  @Test
  fun `Codex that gets to Plan while the terminal is prepared does not go`() = visitTest { run ->
    run.store.update(run.id) { it.copy(agentId = "codex-test") }
    val session = ThreadSession(run.id, run.store, run.agents.codex, run.scope, currentAgent = run.agents::byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") }, visits = run.link)
    run.link.before = { run.store.update(run.id) { it.copy(permissionMode = j3.permissions.PermissionMode.PLAN) }; null }
    var started = false
    assertEquals(HandOver.Refused(VisitRefusal.PLAN), session.handOver { _, _ -> started = true; VisitStart(run.program) })
    assertFalse(started)
    assertNull(run.thread.visit)
  }

  @Test
  fun `End and return before the terminal is there takes the hand over back, with no complaint`() = visitTest { run ->
    val result = run.go { assertFalse(run.link.launchOver(run.id)); run.link.askEnd(run.id); assertTrue(run.link.launchOver(run.id)); VisitStart(null) }
    assertEquals(HandOver.Ended, result)
    assertNull(run.thread.visit)
    assertNull(run.session.visitProblem.value)
    assertFalse(run.link.launchOver(run.id))
  }

  @Test
  fun `an agent whose stop is over and left a process, or could not tell, starts nothing`() = visitTest { run ->
    val old = run.agents.made.single()
    old.plan.endsAtClose = false
    run.session.close()
    // Its stop gave up while a process of it still ran.
    val left = ProcessBuilder("/bin/sh", "-c", "exec /bin/sleep 60").start()
    try {
      old.ended.complete(AgentEnd(listOf(left.toHandle())))
      val again = Run(run.scope, run.store, run.id, run.agents, run.link, run.ending)
      again.session.closingWaitMs = 200
      assertEquals(HandOver.NotClosed, again.go())
      assertEquals(HandOver.NotClosed, again.session.visitProblem.value)
      assertEquals(emptyList<TerminalVisit>(), again.begun)
      assertNull(again.thread.visit)
      // It went since.
      left.destroyForcibly().waitFor()
      assertEquals(HandOver.InTerminal, again.go())
    }
    finally {
      left.destroyForcibly()
    }
  }

  @Test
  fun `an agent whose stop could not tell or failed starts nothing, also when the thread moved to another folder`() {
    for (failed in listOf(false, true)) visitTest { run ->
      val old = run.agents.made.single()
      old.plan.endsAtClose = false
      run.session.close()
      if (failed) old.ended.completeExceptionally(java.io.IOException("the stop failed")) else old.ended.complete(AgentEnd(unsure = true))
      val moved = Files.createDirectories(j3.J3Paths.home().resolve("moved"))
      run.store.update(run.id) { it.copy(worktreePath = moved.toString()) }
      val again = Run(run.scope, run.store, run.id, run.agents, run.link, run.ending)
      again.session.closingWaitMs = 200
      assertEquals(HandOver.NotClosed, again.go(), "failed $failed")
      assertEquals(emptyList<TerminalVisit>(), again.begun)
    }
  }

  @Test
  fun `the agent of another thread in the same folder holds no hand over`() = visitTest { run ->
    val other = Run(run.scope, run.store, run.store.create(run.thread.projectPath, "claude-test", null, "Other").id, run.agents, run.link, run.ending)
    run.agents.next = SwitchAgents.Plan().also { it.endsAtClose = false }
    other.says("Hello")
    other.session.close()
    run.session.closingWaitMs = 200
    assertEquals(HandOver.InTerminal, run.go())
  }

  @Test
  fun `a new conversation is claimed before anything of the old one is ended`() = visitTest { run ->
    val agent = run.agents.made.single()
    run.store.update(run.id) { it.copy(visit = TerminalVisit("v1", "claude-test", it.sessionId!!, state = VisitState.CANNOT_RETURN)) }
    var atClose: Pair<TerminalVisit?, String?>? = null
    agent.ended.whenComplete { _, _ ->
      atClose = run.thread.visit to run.thread.sessionId
      // The other window tries again in this moment: it comes too late, and nothing goes to the agent that is ended.
      run.session.tryReturnAgain()
      run.hears("From the other")
    }
    assertTrue(run.session.startNewAfterVisit())
    assertEquals(null to null, atClose)
    run.await("the message went") { run.sent().size == 2 && !run.session.busy }
    assertEquals(null to false, run.agents.made.last().let { it.askedToResume to it.onlyResume })
    assertFalse(run.session.startNewAfterVisit(), "once")
  }

  @Test
  fun `a second try that came first keeps the conversation`() = visitTest { run ->
    val session = run.thread.sessionId!!
    run.store.update(run.id) { it.copy(visit = TerminalVisit("v1", "claude-test", session, state = VisitState.BACK)) }
    assertFalse(run.store.endVisit(run.id, "v1") { it.copy(sessionId = null) })
    assertEquals(VisitState.BACK to session, run.state to run.thread.sessionId)
  }

  @Test
  fun `a Stop while the terminal is being started reaches the start, and there is no complaint`() = visitTest { run ->
    val result = run.go {
      assertFalse(run.link.launchOver(run.id))
      run.session.stop()
      assertTrue(run.link.launchOver(run.id), "whoever launches the program is told")
      VisitStart(null, "it was stopped")
    }
    assertEquals(HandOver.Ended, result)
    assertNull(run.thread.visit)
    assertNull(run.session.visitProblem.value)
    // The tab is there already, and its program was not launched yet.
    assertEquals(HandOver.InTerminal, run.go())
    run.session.stop()
    assertTrue(run.link.launchOver(run.id))
    run.program.complete(null)
    run.await("it is as before") { run.thread.visit == null && run.link.runs.isEmpty() }
    assertNull(run.session.visitProblem.value)
    run.says("Again")
    assertEquals(listOf("Hello", "Again"), run.sent())
  }
}
