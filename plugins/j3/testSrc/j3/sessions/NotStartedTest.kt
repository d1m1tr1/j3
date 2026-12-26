package j3.sessions

import j3.agents.AgentEvent
import j3.agents.AgentStartProblem
import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.agents.Message
import j3.agents.ProgramProblem
import j3.agents.StartTooLong
import j3.agents.agentTest
import j3.sessions.SwitchProblem.Kind
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.usage.CONTINUE
import j3.usage.ContinueAtReset
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** Where a message goes when the agent of its thread does not start (#90, "When the agent does not start"). */
class NotStartedTest {
  private val failures = mapOf<Kind, () -> Exception>(
    Kind.NOT_INSTALLED to { ProgramProblem.notInstalled("claude-test", "Claude Code") },
    Kind.LOCATED_GONE to { ProgramProblem.locatedGone("claude-test", "Claude Code", "/Users/me/bin/claude", "/Users/me") },
    Kind.TOO_OLD to { ProgramProblem.tooOld("claude-test", "Claude Code", "2.1.290", "2.1.327") },
    Kind.START to { AgentStartProblem("Claude Code needs Node.js.") },
    Kind.IN_USE to { j3.agents.SessionInUse("The conversation is open somewhere else.") },
    Kind.TIME to { StartTooLong("Claude Code did not start within 120 s. Send the message again.", "120 s") },
  )

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents) {
    val thread get() = store.get(id)!!
    /** The messages that came back to their sender, and those of which the sender was told that they are gone. */
    val back = CopyOnWriteArrayList<String>()
    val dropped = CopyOnWriteArrayList<String>()
    fun items() = store.transcript(id)
    fun users() = items().filterIsInstance<TranscriptItem.UserMessage>().map { it.text }
    fun queue() = session.queued.value.map { it.text }
    fun sent() = agents.claimed.map { it.second }
    fun problem() = session.switchProblem.value
    fun fails(failure: suspend () -> Unit) { agents.next = SwitchAgents.Plan().also { it.onStart = failure } }
    fun works() { agents.next = SwitchAgents.Plan() }
    /** The agent ends between two turns: the next message has to start one. */
    fun ends() { agents.made.last().exited.complete(0) }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Sent ${sent()}, back $back, queue ${queue()}", e) }
    }
    suspend fun idle() = await("the session is idle") { !session.busy }
    fun submit(text: String, attachments: List<Attachment> = emptyList()) {
      session.submit(Message(text, attachments), onNotStarted = { back += text }, onDropped = { dropped += text })
    }
    suspend fun says(text: String) { submit(text); idle() }
  }

  private fun fixture(scope: CoroutineScope, folder: String = "/tmp"): Fixture {
    val agents = SwitchAgents()
    val store = ThreadStore()
    val id = store.create(folder, agents.claude.id, null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") }), agents)
  }

  /** A thread with one reply, whose agent has ended since. */
  private suspend fun withReply(scope: CoroutineScope): Fixture = fixture(scope).also {
    it.says("first")
    it.ends()
  }

  @Test
  fun `a message sent now comes back into the box with its attachments, and the chat shows nothing of it`() = withTempHome { home ->
    agentTest { scope ->
      val file = Files.writeString(home.resolve("notes.txt"), "a")
      for ((kind, failure) in failures) {
        val f = fixture(scope)
        val before = f.thread
        f.fails { throw failure() }
        val given = CopyOnWriteArrayList<String>()
        f.session.submit(Message("go on", listOf(Attachment(file.toString(), "notes.txt", AttachmentKind.FILE))), onNotStarted = { given += "back" }, onDropped = { given += "dropped" }, onWaiting = { given += "waits" })
        f.idle()
        // Back first; that it was not sent is said after it, as for a change of agent.
        assertEquals("back", given.first(), "$kind")
        assertEquals(listOf("back", "dropped"), given.toList(), "$kind")
        assertEquals(emptyList<TranscriptItem>(), f.items(), "$kind")
        assertEquals(emptyList<String>(), f.queue(), "$kind")
        assertEquals(kind to false, f.problem()?.let { it.kind to it.inQueue })
        assertEquals("claude-test", f.problem()!!.agentId)
        assertEquals(before, f.thread.copy(updatedAt = before.updatedAt), "$kind")
        assertEquals(emptyList<String>(), f.sent())
      }
    }
  }

  @Test
  fun `the same in a thread with replies - the title, the outcome, the turns and the snapshot are as before`() = withTempHome {
    agentTest { scope ->
      for ((kind, failure) in failures) {
        val f = withReply(scope)
        val (items, before) = f.items() to f.thread
        f.fails { throw failure() }
        f.says("go on")
        assertEquals(listOf("go on"), f.back.toList(), "$kind")
        assertEquals(items, f.items(), "$kind")
        assertEquals(before, f.thread.copy(updatedAt = before.updatedAt), "$kind")
        assertEquals(kind, f.problem()?.kind)
        assertEquals(TurnOutcome.DONE to ThreadState.IDLE, f.thread.outcome to f.thread.state)
      }
    }
  }

  @Test
  fun `the sentence of a program is kept with the problem, and the words of an agent are not`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.fails { throw failures.getValue(Kind.TOO_OLD)() }
      f.says("go on")
      assertEquals("Claude Code 2.1.290 is too old for j3, which needs 2.1.327.", f.problem()!!.detail)
      f.fails { throw failures.getValue(Kind.LOCATED_GONE)() }
      f.says("go on")
      assertEquals("Claude Code was not found at ~/bin/claude.", f.problem()!!.detail)
      f.fails { throw IllegalStateException("the adapter says sk-live-1234567890abcdef") }
      f.says("go on")
      assertEquals(SwitchProblem(Kind.START, "claude-test"), f.problem())
    }
  }

  @Test
  fun `a message from the queue goes back to its place, and those behind it wait`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.agents.next.answer = { if (it == "first") listOf(AgentEvent.MessageChunk("on it")) else listOf(AgentEvent.TurnEnded("end_turn")) }
      f.agents.next.holds = { it == "first" }
      f.submit("first")
      f.await("the turn runs") { f.agents.made.lastOrNull()?.holding?.isCompleted == true }
      f.submit("second")
      f.submit("third")
      f.fails { throw failures.getValue(Kind.NOT_INSTALLED)() }
      f.session.betweenTurns = { f.ends() }
      f.agents.made.last().finish()
      f.idle()
      f.session.betweenTurns = null
      assertEquals(listOf("second", "third"), f.queue())
      assertEquals(emptyList<String>(), f.back.toList())
      assertEquals(listOf("first"), f.users())
      assertEquals(SwitchProblem(Kind.NOT_INSTALLED, "claude-test", "Claude Code was not found on this computer.", inQueue = true, messageId = f.session.queued.value.first().id), f.problem())
      assertTrue(f.items().none { it is TranscriptItem.Notice && it.isError }, "${f.items()}")
      // It stays one of the queue at the next try.
      f.session.sendNow(f.session.queued.value.first().id).join()
      f.idle()
      assertEquals(listOf("second", "third") to emptyList<String>(), f.queue() to f.back.toList())
      f.works()
      f.session.sendNow(f.session.queued.value.first().id).join()
      f.idle()
      assertEquals(listOf("first", "second\n\nthird"), f.sent())
      assertNull(f.problem())
    }
  }

  @Test
  fun `Send now on another message goes before the one whose agent has just not started, and nothing goes when that one is removed`() = withTempHome {
    agentTest { scope ->
      for (removed in listOf(false, true)) {
      val f = fixture(scope)
      f.agents.next.answer = { if (it == "first") listOf(AgentEvent.MessageChunk("on it")) else listOf(AgentEvent.TurnEnded("end_turn")) }
      f.agents.next.holds = { it == "first" }
      f.submit("first")
      f.await("the turn runs") { f.agents.made.lastOrNull()?.holding?.isCompleted == true }
      // A command goes alone, so the others wait behind it.
      for (text in listOf("/a", "b", "c")) f.submit(text)
      f.fails { throw failures.getValue(Kind.START)() }
      f.session.betweenTurns = { f.session.betweenTurns = null; f.ends() }
      f.session.beforeTurnEnds = {
        if (f.queue() == listOf("b", "c")) {
          f.session.beforeTurnEnds = null
          f.works()
          f.session.sendNow(f.session.queued.value.last().id)
          val until = System.currentTimeMillis() + 5_000
          while (f.queue().first() != "c" && System.currentTimeMillis() < until) Thread.sleep(5)
          if (removed) f.session.removeQueued(f.session.queued.value.first().id)
        }
      }
      f.agents.made.last().finish()
      f.await("the agent did not start") { f.session.beforeTurnEnds == null }
      f.idle()
      assertEquals(if (removed) listOf("first") to listOf("/a", "b") else listOf("first", "c", "/a", "b") to emptyList(), f.sent() to f.queue())
      }
    }
  }

  @Test
  fun `a steered message that fell back into the queue stays in the queue`() = withTempHome {
    agentTest { scope ->
      val f = withReply(scope)
      f.fails { throw failures.getValue(Kind.START)() }
      // No turn runs: the agent does not have it, and it is sent the ordinary way.
      f.session.steer(Message("psst"), onNotStarted = { f.back += "psst" }).join()
      f.await("it is in the queue") { f.queue() == listOf("psst") }
      f.idle()
      assertEquals(emptyList<String>(), f.back.toList())
      assertEquals(true, f.problem()?.inQueue)
    }
  }

  @Test
  fun `a message of another thread and a note stay in the queue`() = withTempHome {
    agentTest { scope ->
      for (note in listOf(false, true)) {
        val f = withReply(scope)
        val items = f.items()
        f.fails { throw failures.getValue(Kind.NOT_INSTALLED)() }
        var held = 0
        f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Plan the release", "Codex", "/tmp", ThreadState.IDLE, null, false), "Are the totals right?", onDropped = { f.dropped += "x" }, note = note, onHeld = { held++ })
        f.idle()
        assertEquals(listOf("Are the totals right?"), f.queue())
        assertEquals(1 to emptyList<String>(), held to f.dropped.toList())
        assertEquals(items, f.items())
        assertEquals(true, f.problem()?.inQueue)
        f.works()
        f.session.sendNow(f.session.queued.value.single().id).join()
        f.idle()
        assertEquals(2, f.sent().size)
        assertEquals(emptyList<String>(), f.queue())
      }
    }
  }

  /** A thread that a limit stopped and that is to go on by itself, and the schedule that looks after it. */
  private suspend fun limited(scope: CoroutineScope): Pair<Fixture, ContinueAtReset> {
    val f = withReply(scope)
    f.store.update(f.id) { it.copy(outcome = TurnOutcome.LIMITED, limitedUntil = 1_000) }
    f.store.setContinueAt(f.id, 1_000)
    assertEquals(1_000L, f.thread.continueAt)
    return f to ContinueAtReset(f.store, now = { 2_000 }) { id, asFound, dropped -> f.session.submitIfIdle(CONTINUE, asFound, { f.dropped += CONTINUE; dropped() }).also { assertEquals(f.id, id) } }
  }

  @Test
  fun `an automatic message is in the queue once, its thread is not asked again at the next look, and it goes after the next message of the user`() = withTempHome {
    agentTest { scope ->
      val (f, schedule) = limited(scope)
      f.fails { throw failures.getValue(Kind.NOT_INSTALLED)() }
      schedule.tick()
      f.idle()
      assertEquals(listOf(CONTINUE), f.queue())
      assertNull(f.store.continueTaken(f.id))
      assertNull(f.thread.continueAt)
      assertEquals(listOf("first"), f.users())
      assertEquals(true, f.problem()?.inQueue)
      val started = f.agents.made.size
      schedule.tick()
      f.idle()
      assertEquals(listOf(CONTINUE) to started, f.queue() to f.agents.made.size)
      f.works()
      // A note of j3's does not send it: it waits for the user.
      f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Plan the release", "Codex", "/tmp", ThreadState.IDLE, null, false), "It has ended.", onDropped = {}, note = true)
      f.idle()
      assertEquals(listOf(CONTINUE), f.queue())
      f.says("go on")
      assertEquals(listOf("go on", CONTINUE), f.sent().takeLast(2))
      assertEquals(emptyList<String>() to emptyList<String>(), f.queue() to f.dropped.toList())
    }
  }

  @Test
  fun `an automatic message goes after what the user sends while a note's turn runs`() = withTempHome {
    agentTest { scope ->
      val (f, schedule) = limited(scope)
      f.fails { throw failures.getValue(Kind.NOT_INSTALLED)() }
      schedule.tick()
      f.idle()
      f.works()
      f.agents.next.answer = { if ("It has ended." in it) listOf(AgentEvent.MessageChunk("so")) else listOf(AgentEvent.TurnEnded("end_turn")) }
      f.agents.next.holds = { "It has ended." in it }
      f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Plan the release", "Codex", "/tmp", ThreadState.IDLE, null, false), "It has ended.", onDropped = {}, note = true)
      f.await("the note's turn runs") { f.agents.made.last().holding.isCompleted }
      f.submit("go on")
      f.await("it waits") { f.queue().size == 2 }
      assertEquals(listOf("go on", CONTINUE), f.queue())
      f.agents.made.last().finish()
      f.await("both went") { f.sent().size == 4 }
      assertEquals(listOf("go on", CONTINUE), f.sent().takeLast(2))
    }
  }

  @Test
  fun `Send now on an automatic message holds against what the user sends right after it`() = withTempHome {
    agentTest { scope ->
      val (f, schedule) = limited(scope)
      f.fails { throw failures.getValue(Kind.NOT_INSTALLED)() }
      schedule.tick()
      f.idle()
      f.works()
      f.agents.next.answer = { if ("It has ended." in it) listOf(AgentEvent.MessageChunk("so")) else listOf(AgentEvent.TurnEnded("end_turn")) }
      f.agents.next.holds = { "It has ended." in it }
      f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Plan the release", "Codex", "/tmp", ThreadState.IDLE, null, false), "It has ended.", onDropped = {}, note = true)
      f.await("the note's turn runs") { f.agents.made.last().holding.isCompleted }
      f.submit("a")
      f.await("it waits") { f.queue() == listOf("a", CONTINUE) }
      f.session.beforeTurnEnds = { f.session.beforeTurnEnds = null; f.submit("b") }
      f.session.sendNow(f.session.queued.value.last().id).join()
      f.await("all went") { f.sent().size == 4 }
      assertEquals(listOf(CONTINUE, "a\n\nb"), f.sent().takeLast(2))
    }
  }

  @Test
  fun `an automatic message stays when the user takes back what was to go before it`() = withTempHome {
    agentTest { scope ->
      val (f, schedule) = limited(scope)
      f.fails { throw failures.getValue(Kind.NOT_INSTALLED)() }
      schedule.tick()
      f.idle()
      f.works()
      f.agents.next.answer = { if ("It has ended." in it) listOf(AgentEvent.MessageChunk("so")) else listOf(AgentEvent.TurnEnded("end_turn")) }
      f.agents.next.holds = { "It has ended." in it }
      f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Plan the release", "Codex", "/tmp", ThreadState.IDLE, null, false), "It has ended.", onDropped = {}, note = true)
      f.await("the note's turn runs") { f.agents.made.last().holding.isCompleted }
      f.submit("go on")
      f.await("it waits") { f.queue().size == 2 }
      assertTrue(f.session.removeQueued(f.session.queued.value.first().id))
      f.agents.made.last().finish()
      f.idle()
      assertEquals(listOf(CONTINUE), f.queue())
      assertEquals(2, f.sent().size)
      // Into a turn that runs is sent, too.
      f.agents.next = SwitchAgents.Plan()
      f.agents.made.last().plan.answer = { listOf(AgentEvent.MessageChunk("so")) }
      f.agents.made.last().plan.holds = { it == "more" }
      f.submit("more")
      f.await("it goes after it") { CONTINUE in f.queue() && f.sent().last() == "more" }
      f.agents.made.last().finish()
      f.await("it went") { f.sent().last() == CONTINUE }
    }
  }

  @Test
  fun `Send now on an automatic message goes, and Remove takes it away for good`() = withTempHome {
    agentTest { scope ->
      for (send in listOf(true, false)) {
        val (f, schedule) = limited(scope)
        f.fails { throw failures.getValue(Kind.TOO_OLD)() }
        schedule.tick()
        f.idle()
        f.works()
        val waiting = f.session.queued.value.single().id
        if (send) f.session.sendNow(waiting).join() else assertTrue(f.session.removeQueued(waiting))
        f.idle()
        assertEquals(if (send) listOf("first", CONTINUE) else listOf("first"), f.sent())
        schedule.tick()
        f.says("more")
        assertEquals(if (send) 1 else 0, f.sent().count { it == CONTINUE })
        assertEquals(emptyList<String>(), f.queue())
      }
    }
  }

  @Test
  fun `a Stop's message is dropped`() = withTempHome {
    agentTest { scope ->
      val f = withReply(scope)
      val items = f.items()
      f.fails { throw failures.getValue(Kind.NOT_INSTALLED)() }
      f.session.submitIfIdle("Stop the command.", onDropped = { f.dropped += "stop" }, control = true)
      f.idle()
      assertEquals(listOf("stop") to emptyList<String>(), f.dropped.toList() to f.queue())
      assertEquals(items, f.items())
      assertNull(f.problem())
    }
  }

  @Test
  fun `after the program is there the next message starts the thread, the line is gone and the chat says nothing`() = withTempHome {
    agentTest { scope ->
      for (replies in listOf(false, true)) {
        val f = if (replies) withReply(scope) else fixture(scope)
        val notices = f.items().filterIsInstance<TranscriptItem.Notice>()
        f.fails { throw failures.getValue(Kind.NOT_INSTALLED)() }
        f.says("go on")
        f.works()
        f.says("go on")
        assertEquals("go on", f.sent().last())
        assertNull(f.problem())
        assertEquals(notices, f.items().filterIsInstance<TranscriptItem.Notice>())
        assertEquals(if (replies) listOf("first", "go on") else listOf("go on"), f.users())
        assertEquals(if (replies) "first" else "go on", f.thread.title)
      }
    }
  }

  @Test
  fun `a sign-in is asked for as today`() = withTempHome {
    agentTest { scope ->
      val f = withReply(scope)
      f.fails { throw com.agentclientprotocol.protocol.JsonRpcException(j3.agents.AUTH_REQUIRED_CODE, "Authentication required") }
      f.says("go on")
      val said = f.items().last() as TranscriptItem.Notice
      assertEquals(j3.agents.SIGN_IN_NEEDED to true, said.text to said.signIn)
      assertEquals(listOf("first", "go on") to TurnOutcome.FAILED, f.users() to f.thread.outcome)
      assertNull(f.problem())
      assertEquals(emptyList<String>(), f.back.toList())
    }
  }

  @Test
  fun `a Stop while the agent starts says so in the chat, as today`() = withTempHome {
    agentTest { scope ->
      val f = withReply(scope)
      val starts = CompletableDeferred<Unit>()
      f.fails { starts.complete(Unit); delay(100); throw failures.getValue(Kind.START)() }
      f.submit("go on")
      starts.await()
      f.session.stop()
      f.idle()
      assertEquals("Stopped.", (f.items().last() as TranscriptItem.Notice).text)
      assertNull(f.problem())
    }
  }

  @Test
  fun `another agent picked for a thread that has not started takes the line away`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.fails { throw failures.getValue(Kind.NOT_INSTALLED)() }
      f.says("go on")
      assertTrue(f.session.useAgent(f.agents.codex))
      assertNull(f.problem())
    }
  }

  /** A repository with one commit in [folder], and git in it. */
  private fun repository(folder: Path): (List<String>) -> String {
    Files.createDirectories(folder)
    val git = { args: List<String> ->
      val process = ProcessBuilder(listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.com") + args).directory(folder.toFile()).redirectErrorStream(true).start()
      process.inputStream.readAllBytes().decodeToString().also { assertEquals(0, process.waitFor(), it) }.trim()
    }
    git(listOf("init", "-q"))
    git(listOf("commit", "-q", "--allow-empty", "-m", "one"))
    return git
  }

  @Test
  fun `the worktree of a first message stays with what was said of it, and the second try works in it`() = withTempHome { home ->
    agentTest { scope ->
      repository(home.resolve("repo"))
      val f = fixture(scope, home.resolve("repo").toString())
      f.store.update(f.id) { it.copy(wantsWorktree = true) }
      f.fails { throw failures.getValue(Kind.NOT_INSTALLED)() }
      f.says("go on")
      val made = f.thread.worktreePath
      val said = listOf("Working in a new worktree on branch j3/go-on.")
      fun notices() = f.items().map { (it as? TranscriptItem.Notice)?.text }
      assertEquals(said, notices())
      assertTrue(made != null && Files.isDirectory(Path.of(made)))
      assertEquals("New thread", f.thread.title)
      f.says("go on")
      assertEquals(said, notices())
      f.works()
      f.says("go on")
      assertEquals(made to listOf("go on"), f.thread.worktreePath to f.users())
      assertEquals("go on", f.thread.title)
    }
  }

  @Test
  fun `what was changed in the project before the second try is not counted as the thread's`() = withTempHome { home ->
    agentTest { scope ->
      val git = repository(home.resolve("repo"))
      val f = fixture(scope, home.resolve("repo").toString())
      f.fails { throw failures.getValue(Kind.NOT_INSTALLED)() }
      f.says("go on")
      git(listOf("commit", "-q", "--allow-empty", "-m", "two"))
      f.works()
      f.says("go on")
      assertEquals(git(listOf("rev-parse", "HEAD")), f.thread.baseCommit)
    }
  }
}
