package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.agents.Message
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.talk.ThreadFacts
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import java.util.concurrent.CopyOnWriteArrayList

/** After the user confirmed a change of agent no message reaches the old one (ruling 10 of #82). */
class SwitchQueueTest {
  private val said = AgentEvent.MessageChunk("done")
  private val ended = AgentEvent.TurnEnded("end_turn")

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents) {
    val told = CopyOnWriteArrayList<String>()
    val thread get() = store.get(id)!!
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>()
    fun waiting() = session.queued.value.map { it.text }
    /** What went out, to whom, without the conversation in front of it. */
    fun sent() = agents.claimed.map { (agent, text) -> agent.removeSuffix("-test") to text.substringAfter("$HANDOFF_END\n\n") }
    fun toCodex() = sent().filter { it.first == "codex" }.map { it.second }
    fun toClaude() = sent().filter { it.first == "claude" }.map { it.second }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Sent ${sent()}, waiting ${waiting()}, told $told", e) }
    }
    suspend fun idle() = await("the session is idle") { !session.busy }
    fun submit(text: String) = session.submit(Message(text), onAccepted = { told += "accepted $text" }, onDropped = { told += "dropped $text" }, onWaiting = { told += "waiting $text" })!!
    fun id(text: String) = session.queued.value.first { it.text == text }.id
    /** The change of the thread itself, as the change of agent makes it. */
    fun change(reservation: Long, from: String = "claude", to: String = "codex") {
      val (old, new) = agents.byId("$from-test")!! to agents.byId("$to-test")!!
      store.update(id) { switched(it, old, new, PermissionMode.SUPERVISED, emptyList()) { 1L } }
      session.takeAgent(new)
      session.endSwitch(reservation, changed = true)
    }
    suspend fun switch() {
      val reservation = session.beginSwitch()!!
      session.stop()
      idle()
      change(reservation)
    }
  }

  /** The definition of an agent as the settings have it now; null for the one that it began with. */
  private var settings: AgentDefinition? = null

  private fun fixture(scope: CoroutineScope): Fixture {
    val store = ThreadStore()
    val agents = SwitchAgents()
    val id = store.create("/tmp", agents.claude.id, null, "Totals").id
    agents.next.answer = { listOf(said) }
    agents.next.holds = { it == "first" }
    agents.next.answer = { if (it == "first") listOf(said) else listOf(said, ended) }
    val session = ThreadSession(id, store, agents.claude, scope, currentAgent = { settings?.takeIf { now -> now.id == it } ?: agents.byId(it) }, claudeConfig = { Path.of("/nonexistent-j3-test-config") })
    return Fixture(store, id, session, agents)
  }

  /** The turn `first` of Claude Code runs and is held open. */
  private suspend fun running(scope: CoroutineScope): Fixture {
    val f = fixture(scope)
    f.submit("first")
    f.await("the turn runs") { f.agents.made.isNotEmpty() && f.agents.made[0].holding.isCompleted }
    f.told.clear()
    return f
  }

  private fun facts() = ThreadFacts("other", "Tidy routes", "Claude Code", "/tmp", ThreadState.IDLE, null, false)

  @Test
  fun `a queued message that a turn held by a subagent is about to take goes back to the queue`() = withTempHome {
    agentTest { scope ->
      for (step in ThreadSession.HeldStep.entries.filter { it != ThreadSession.HeldStep.LOOKED }) {
        val f = fixture(scope)
        f.agents.next.answer = { if (it == "first") OPEN_SUBAGENT + said else listOf(said, ended) }
        f.session.heldQuietMs = 10
        f.session.heldPollMs = 10
        var reservation: Long? = null
        f.session.heldStep = { if (it == step && reservation == null) reservation = f.session.beginSwitch() }
        f.submit("first")
        f.await("the turn runs") { f.agents.made.isNotEmpty() && f.agents.made[0].holding.isCompleted }
        f.submit("second")
        f.await("the switch is pressed at $step") { reservation != null }
        delay(100)
        assertEquals(listOf("first"), f.toClaude(), "$step")
        assertEquals(listOf("second"), f.waiting(), "$step")
        f.session.stop()
        f.idle()
        f.change(reservation!!)
        assertEquals(listOf("first"), f.toClaude(), "$step")
        assertEquals(listOf("second"), f.waiting(), "$step")
      }
    }
  }

  @Test
  fun `a thread's message that a held turn is about to take goes to no other agent and to no other program`() = withTempHome {
    agentTest { scope ->
      for (step in listOf("JUDGED", "TAKEN", "CLAIMING")) for (what in listOf("switch", "program")) {
        settings = null
        val f = fixture(scope)
        f.agents.next.answer = { if (it == "first") OPEN_SUBAGENT + said else listOf(said, ended) }
        f.session.heldQuietMs = 10
        f.session.heldPollMs = 10
        var reservation: Long? = null
        var changed = false
        fun change() {
          if (changed) return
          changed = true
          if (what == "switch") reservation = f.session.beginSwitch()
          else settings = AgentDefinition("claude-test", "Claude Code", custom = j3.settings.CustomAgent("claude-test", "Claude Code", listOf("/another/claude"))) { error("started") }
        }
        f.submit("first")
        f.await("the turn runs") { f.agents.made.isNotEmpty() && f.agents.made[0].holding.isCompleted }
        if (step == "CLAIMING") f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) change() }
        else f.session.heldStep = { if (it.name == step) change() }
        f.session.deliverFromThread(facts(), "Which file?", onDropped = { f.told += "dropped" }, onAccepted = { f.told += "accepted" })
        f.await("it is changed at $step") { changed }
        delay(100)
        assertEquals(listOf("first"), f.toClaude(), "$step $what")
        assertEquals(listOf("Which file?"), f.waiting(), "$step $what")
        assertEquals(0, f.store.transcript(f.id).count { it is TranscriptItem.FromThread }, "$step $what")
        assertEquals(emptyList<String>(), f.told.filter { "Which" in it || it == "accepted" || it == "dropped" })
        if (what == "switch") {
          f.session.stop()
          f.idle()
          f.change(reservation!!)
          delay(50)
          assertEquals(emptyList<String>(), f.toCodex(), step)
          assertEquals(listOf("Which file?"), f.waiting(), step)
        }
        else {
          f.session.stop()
          f.idle()
        }
      }
    }
  }

  /** A turn that a subagent holds, quiet: what waits goes into it. */
  private suspend fun heldBySubagent(scope: CoroutineScope, step: (Fixture) -> Unit): Fixture {
    settings = null
    val f = fixture(scope)
    f.agents.next.answer = { if (it == "first") OPEN_SUBAGENT + said else listOf(said, ended) }
    f.session.heldQuietMs = 10
    f.session.heldPollMs = 10
    f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) step(f) }
    f.submit("first")
    f.await("the turn runs") { f.agents.made.isNotEmpty() && f.agents.made[0].holding.isCompleted }
    return f
  }

  @Test
  fun `Codex on 2124353e84ff - a message that was approved for the new program does not go to the old one that still runs`() = withTempHome {
    agentTest { scope ->
      val f = heldBySubagent(scope) {}
      settings = AgentDefinition("claude-test", "Claude Code", custom = j3.settings.CustomAgent("claude-test", "Claude Code", listOf("/another/claude"))) { error("started") }
      f.session.deliverFromThread(facts(), "Which file?", onDropped = { f.told += "dropped" }, onAccepted = { f.told += "accepted" })
      delay(200)
      assertEquals(emptyList<String>(), f.agents.made[0].steered.toList())
      assertEquals(listOf("Which file?"), f.waiting())
      f.session.stop()
      f.idle()
      assertEquals(emptyList<String>(), f.told.filter { it == "accepted" || it == "dropped" })
    }
  }

  @Test
  fun `Codex on 2124353e84ff - a message whose turn ends while it is made ready goes as the next prompt, and not into a turn that is over`() = withTempHome {
    agentTest { scope ->
      for (own in listOf(true, false)) {
        var over = false
        val f = heldBySubagent(scope) { f ->
          // The claim of `first` comes by here too.
          if (!over && f.agents.made[0].holding.isCompleted) {
            over = true
            f.agents.made[0].finish()
            while (f.thread.state != ThreadState.IDLE) Thread.sleep(5)
          }
        }
        if (own) f.submit("second") else f.session.deliverFromThread(facts(), "second", onDropped = {})
        f.await("it is prompted") { f.agents.made[0].prompts.size == 2 }
        f.idle()
        assertEquals(emptyList<String>(), f.agents.made[0].steered.toList())
        assertEquals(emptyList<String>(), f.waiting())
      }
    }
  }

  @Test
  fun `Codex on 2124353e84ff - a command as the first message of a new agent does not promise that what waits goes after it`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.switch()
      f.session.deliverFromThread(facts(), "Which file?", onDropped = {})
      assertEquals(QueueHold.NEW_AGENT, f.session.queue.value.hold)
      f.agents.next = SwitchAgents.Plan().apply { answer = { if (it == "/status") listOf(said) else listOf(said, ended) }; holds = { it == "/status" } }
      f.submit("/status")
      f.await("the command runs") { f.agents.of("codex-test").any { it.holding.isCompleted } }
      assertEquals(QueueHold.NEW_AGENT, f.session.queue.value.hold)
      f.agents.of("codex-test").single().finish()
      f.idle()
      assertEquals(listOf("Which file?") to QueueHold.NEW_AGENT, f.waiting() to f.session.queue.value.hold)
    }
  }

  @Test
  fun `Send now that looked before the switch gives nothing to the old agent`() = withTempHome {
    agentTest { scope ->
      for (subagent in listOf(false, true)) {
        val f = fixture(scope)
        if (subagent) f.agents.next.answer = { if (it == "first") OPEN_SUBAGENT + said else listOf(said, ended) }
        f.submit("first")
        f.await("the turn runs") { f.agents.made.isNotEmpty() && f.agents.made[0].holding.isCompleted }
        f.submit("second")
        var reservation: Long? = null
        f.session.heldStep = { if (it == ThreadSession.HeldStep.LOOKED) reservation = f.session.beginSwitch() }
        f.session.sendNow(f.id("second")).join()
        f.session.heldStep = null
        assertEquals(listOf("first") to listOf("second"), f.toClaude() to f.waiting())
        // The turn that ran was not stopped by it either: the switch stops it.
        assertEquals(0, f.agents.made[0].cancels.get())
        f.session.stop()
        f.idle()
        f.change(reservation!!)
        assertEquals(listOf("first") to listOf("second"), f.toClaude() to f.waiting())
      }
    }
  }

  @Test
  fun `the message that the worker picked and has not sent goes back as the first, and its row leaves the chat`() = withTempHome {
    agentTest { scope ->
      // Held at the claim, and held while the agent starts.
      for (starting in listOf(false, true)) {
        val f = fixture(scope)
        val before = f.thread
        var reservation: Long? = null
        val press: suspend () -> Unit = {
          reservation = f.session.beginSwitch()
          f.submit("later")
          if (starting) f.session.stop()
        }
        if (starting) f.agents.next.onStart = press
        else f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) press() }
        f.submit("second")
        f.idle()
        f.session.switchSeams.at = null
        f.agents.next.onStart = {}
        assertEquals(emptyList<String>(), f.toClaude())
        assertEquals(listOf("second", "later"), f.waiting())
        assertEquals(emptyList<TranscriptItem>(), f.store.transcript(f.id))
        // A turn that is taken back leaves the thread as it was, and tells its sender once that the message waits.
        assertEquals(listOf(before.title, null, null, ThreadState.IDLE, null), f.thread.let { listOf(it.title, it.outcome, it.turnStartedAt, it.state, it.finishedAt) })
        assertEquals(listOf("waiting second"), f.told.toList())
        assertNull(f.session.liveWork.value.openTurn)
        f.change(reservation!!)
        // It was typed for the old agent and starts nothing by itself. The one typed after the press does.
        f.await("the new agent got it") { f.toCodex().size == 2 }
        assertEquals(listOf("later", "second"), f.toCodex())
        f.idle()
        assertEquals(listOf("waiting second", "accepted later", "accepted second"), f.told.toList())
      }
    }
  }

  @Test
  fun `a direct steer after the press is not sent, and waits`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      var reservation: Long? = null
      f.agents.next.onSteer = { if (reservation == null) reservation = f.session.beginSwitch() }
      f.session.steer(Message("second")).join()
      f.session.steer(Message("third")).join()
      assertEquals(listOf("first") to listOf("second", "third"), f.toClaude() to f.waiting())
      f.session.stop()
      f.idle()
      f.change(reservation!!)
      // The first was typed for the old agent, and waits for the user. The second was typed after the user confirmed.
      f.await("the new agent has the second") { f.toCodex().firstOrNull() == "third" }
      f.idle()
      assertEquals(listOf("first"), f.toClaude())
    }
  }

  @Test
  fun `Send now that waited over a whole change of agent sends nothing to another agent`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.submit("second")
      f.switch()
      // Pressed for Codex, and held while the user goes on to a third agent.
      val (looked, goOn) = CompletableDeferred<Unit>() to CompletableDeferred<Unit>()
      f.session.heldStep = { if (it == ThreadSession.HeldStep.LOOKED) { looked.complete(Unit); goOn.await() } }
      val press = f.session.sendNow(f.id("second"))
      looked.await()
      f.change(f.session.beginSwitch()!!, from = "codex", to = "claude")
      goOn.complete(Unit)
      press.join()
      delay(50)
      assertEquals(listOf("claude" to "first") to listOf("second"), f.sent() to f.waiting())
    }
  }

  @Test
  fun `a steer that was pressed before a whole change of agent starts nothing after it`() = withTempHome {
    agentTest { scope ->
      // The scope runs nothing until the test says so: the press is made, and its work has not begun.
      val late = java.util.concurrent.LinkedBlockingQueue<Runnable>()
      var holds = false
      val slow = object : kotlinx.coroutines.CoroutineDispatcher() {
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
          if (holds) late += block else kotlinx.coroutines.Dispatchers.Default.dispatch(context, block)
        }
      }
      val f = running(CoroutineScope(scope.coroutineContext + slow))
      holds = true
      val press = f.session.steer(Message("second"))
      holds = false
      f.switch()
      while (late.isNotEmpty()) late.poll().let { kotlinx.coroutines.Dispatchers.Default.dispatch(kotlin.coroutines.EmptyCoroutineContext, it) }
      press.join()
      delay(50)
      assertFalse(f.session.busy)
      assertEquals(listOf("claude" to "first") to listOf("second"), f.sent() to f.waiting())
    }
  }

  @Test
  fun `a stop message that waited when the user confirmed is dropped`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.agents.made[0].finish()
      f.idle()
      val between = CompletableDeferred<Unit>()
      // An own turn is there, and its signal is not: the worker of the stop message finds it, and picks it first.
      f.agents.made[0].wakes(signals = false, turn = object : j3.agents.OwnTurn {
        override val startedAt = System.currentTimeMillis()
        override val events = kotlinx.coroutines.flow.flow { between.await(); emit(ended) }
        override val endedBy: String? = null
        override fun end(reason: String) {}
      })
      var dropped = 0
      assertTrue(f.session.submitIfIdle("Stop it.", onDropped = { dropped++ }, control = true))
      f.await("the message waits") { f.waiting() == listOf("Stop it.") }
      val reservation = f.session.beginSwitch()!!
      f.await("it is dropped") { dropped == 1 }
      between.complete(Unit)
      f.idle()
      f.change(reservation)
      f.submit("go on")
      f.idle()
      assertEquals(listOf("go on") to emptyList<String>(), f.toCodex() to f.waiting())
    }
  }

  @Test
  fun `a switch that is given up while the agent still starts keeps the message that was picked`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val (starts, goOn) = CompletableDeferred<Unit>() to CompletableDeferred<Unit>()
      f.agents.next.onStart = { starts.complete(Unit); goOn.await() }
      f.submit("second")
      starts.await()
      val reservation = f.session.beginSwitch()!!
      f.session.stop()
      f.session.endSwitch(reservation, changed = false)
      goOn.complete(Unit)
      f.idle()
      assertEquals(listOf("second"), f.waiting())
      assertEquals(listOf("waiting second"), f.told.toList())
      assertEquals(emptyList<TranscriptItem>(), f.store.transcript(f.id))
      assertEquals(emptyList<Pair<String, String>>(), f.sent())
    }
  }

  @Test
  fun `a message for an agent before does not keep the others from a turn that subagents hold`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.session.deliverFromThread(facts(), "for Claude", onDropped = {})
      f.switch()
      f.agents.next = SwitchAgents.Plan().apply { answer = { if (it.endsWith("go on")) OPEN_SUBAGENT + said else listOf(said, ended) }; holds = { it.endsWith("go on") } }
      f.session.heldQuietMs = 10
      f.session.heldPollMs = 10
      f.submit("go on")
      f.await("the turn is held open") { f.agents.of("codex-test").singleOrNull()?.holding?.isCompleted == true }
      f.submit("third")
      f.await("it goes into the turn") { f.toCodex() == listOf("go on", "third") }
      assertEquals(listOf("for Claude"), f.waiting())
    }
  }

  @Test
  fun `a message for a turn that subagents hold goes when the agent of the review is back in its mode`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.store.update(f.id) { it.copy(reviewOf = j3.review.ReviewOf("reviewed", "Totals", "")) }
      f.switch()
      f.agents.next = SwitchAgents.Plan().apply { answer = { if (it.endsWith("go on")) OPEN_SUBAGENT + said else listOf(said, ended) }; holds = { it.endsWith("go on") } }
      f.session.heldQuietMs = 10
      f.session.heldPollMs = 10
      f.submit("go on")
      f.await("the turn is held open") { f.agents.of("codex-test").singleOrNull()?.holding?.isCompleted == true }
      val codex = f.agents.of("codex-test").single()
      val asked = java.util.concurrent.CountDownLatch(1)
      val answers = java.util.concurrent.CountDownLatch(1)
      codex.plan.takesMode = { asked.countDown(); answers.await(); true }
      // The message is on its way when the agent leaves its mode, and the claim finds it out.
      val steers = java.util.concurrent.atomic.AtomicInteger()
      codex.plan.onSteer = { if (steers.incrementAndGet() == 1) { codex.saysMode("agent"); while (asked.count > 0) delay(5) } }
      f.submit("third")
      f.await("it was asked once") { steers.get() == 1 && f.waiting() == listOf("third") }
      delay(100)
      assertEquals(1, steers.get())
      answers.countDown()
      f.await("it goes into the turn") { f.toCodex() == listOf("go on", "third") }
    }
  }

  @Test
  fun `a steer that was admitted before the press is recorded once and not sent again`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.session.steer(Message("second")).join()
      f.switch()
      assertEquals(listOf("first", "second"), f.toClaude())
      assertEquals(listOf("first" to false, "second" to true), f.users().map { it.text to it.steer })
      assertEquals(emptyList<String>(), f.waiting())
    }
  }

  @Test
  fun `after the switch the queue waits in its order, the next message goes first and the queue follows once the agent has taken it`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.submit("second")
      f.submit("third")
      f.switch()
      delay(50)
      assertFalse(f.session.busy)
      assertEquals(emptyList<String>() to listOf("second", "third"), f.toCodex() to f.waiting())
      f.submit("fourth")
      f.await("all went") { f.toCodex().size == 2 }
      assertEquals(listOf("fourth", "second\n\nthird"), f.toCodex())
      assertEquals(1, f.agents.claimed.count { HANDOFF_START in it.second })
      assertEquals(listOf("first"), f.toClaude())
    }
  }

  @Test
  fun `Send now on a queued message of the user starts the new agent`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.submit("second")
      f.submit("third")
      f.switch()
      f.session.sendNow(f.id("third")).join()
      f.await("all went") { f.toCodex().size == 2 }
      assertEquals(listOf("third", "second"), f.toCodex())
    }
  }

  @Test
  fun `a message or a note of another thread, Continue at reset and a stop message start nothing`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.session.deliverFromThread(facts(), "for Claude", onDropped = {})
      f.switch()
      assertEquals(true, f.session.deliverFromThread(facts(), "Which file?", onDropped = {}))
      assertEquals(true, f.session.deliverFromThread(facts(), "It ended.", onDropped = {}, note = true))
      assertFalse(f.session.submitIfIdle("continue"))
      assertFalse(f.session.submitIfIdle("Stop it.", control = true))
      f.session.sendNow(f.id("Which file?")).join()
      delay(50)
      assertFalse(f.session.busy)
      assertEquals(emptyList<String>() to listOf("for Claude", "Which file?", "It ended."), f.toCodex() to f.waiting())
      f.submit("go on")
      f.await("the rest follows") { f.toCodex().size == 2 }
      f.idle()
      assertEquals("go on", f.toCodex()[0])
      assertTrue("Which file?" in f.toCodex()[1] && "It ended." in f.toCodex()[1])
      // It was meant for Claude Code: it is passed over and holds up nobody.
      assertEquals(listOf("for Claude"), f.waiting())
      f.session.sendNow(f.id("for Claude")).join()
      assertEquals(listOf("for Claude"), f.waiting())
      // Also not while the agent changes.
      f.session.beginSwitch()
      assertFalse(f.session.submitIfIdle("continue"))
      assertEquals(listOf("first"), f.toClaude())
    }
  }

  @Test
  fun `an attachment that is gone keeps its message in the queue, and the switch stays`() = withTempHome { home ->
    agentTest { scope ->
      val f = running(scope)
      f.switch()
      val file = Files.writeString(home.resolve("a.txt"), "x")
      val attachment = Attachment(file.toString(), "a.txt", AttachmentKind.FILE)
      Files.delete(file)
      f.session.submit(Message("look", listOf(attachment)))
      f.await("it is back") { f.waiting() == listOf("look") && !f.session.busy }
      assertTrue(f.thread.opening && f.thread.previous != null)
      assertEquals(emptyList<String>(), f.toCodex())
      Files.writeString(file, "x")
      delay(50)
      assertEquals(emptyList<String>(), f.toCodex())
      f.session.sendNow(f.id("look")).join()
      f.await("it went") { f.toCodex() == listOf("look") }
    }
  }

  @Test
  fun `after a slash command, and after an uncertain send, still only the user's message starts a turn`() = withTempHome {
    agentTest { scope ->
      for (dies in listOf(false, true)) {
        val f = running(scope)
        f.submit("second")
        f.switch()
        f.agents.next = SwitchAgents.Plan().apply { if (dies) answer = { emptyList() } }
        f.submit(if (dies) "go on" else "/status")
        f.idle()
        assertTrue(f.thread.opening)
        delay(50)
        assertEquals(1 to listOf("second"), f.toCodex().size to f.waiting())
        f.agents.next = SwitchAgents.Plan()
        f.agents.made.last().plan.answer = { listOf(said, ended) }
        f.submit("again")
        f.await("the queue follows") { f.toCodex().size == 3 }
        assertEquals(listOf("again", "second"), f.toCodex().drop(1))
        f.idle()
      }
    }
  }

  @Test
  fun `Send now for Codex does not count after a second switch to a third agent`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.submit("second")
      f.switch()
      var reservation: Long? = null
      // Pressed for Codex; the second change comes while Codex starts.
      f.agents.next = SwitchAgents.Plan().apply { onStart = { reservation = f.session.beginSwitch(); f.session.stop() } }
      f.session.sendNow(f.id("second")).join()
      f.await("the second change is pressed") { reservation != null }
      f.idle()
      f.agents.next = SwitchAgents.Plan()
      f.change(reservation!!, from = "codex", to = "claude")
      delay(50)
      assertFalse(f.session.busy)
      assertEquals(listOf("second"), f.waiting())
      assertEquals(listOf("claude" to "first"), f.sent())
    }
  }

  @Test
  fun `Send now while the new agent starts does not stop its first turn`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.submit("second")
      f.submit("third")
      f.switch()
      val held = CompletableDeferred<Unit>()
      f.agents.next = SwitchAgents.Plan().apply { onStart = { held.await() } }
      f.submit("go on")
      f.await("the new agent starts") { f.agents.of("codex-test").isNotEmpty() }
      f.session.sendNow(f.id("third")).join()
      held.complete(Unit)
      f.await("all went") { f.toCodex().size == 2 }
      assertEquals(listOf("go on", "third\n\nsecond"), f.toCodex())
      assertEquals(0, f.agents.of("codex-test").single().cancels.get())
    }
  }

  @Test
  fun `a switch that is given up holds the queue, and what was typed meanwhile waits with it`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.submit("second")
      val reservation = f.session.beginSwitch()!!
      assertNull(f.session.beginSwitch())
      f.submit("typed meanwhile")
      f.agents.made[0].finish()
      f.idle()
      f.session.endSwitch(reservation, changed = false)
      // An older end does nothing.
      f.session.endSwitch(reservation, changed = true)
      delay(50)
      assertFalse(f.session.busy)
      assertEquals(listOf("second", "typed meanwhile"), f.waiting())
      f.submit("go on")
      f.await("all went") { f.toClaude().size == 3 }
      assertEquals(listOf("first", "go on", "second\n\ntyped meanwhile"), f.toClaude())
      assertNotNull(f.session.beginSwitch())
    }
  }

  @Test
  fun `Send now that was pressed during a switch that is given up does not start the old agent`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.session.submit("first")
      f.await("the turn runs") { f.agents.of("claude-test").firstOrNull()?.holding?.isCompleted == true }
      f.submit("second")
      val reservation = f.session.beginSwitch()!!
      f.session.stop()
      f.idle()
      val looked = kotlinx.coroutines.CompletableDeferred<Unit>()
      f.session.steerPicked = { looked.await() }
      val press = f.session.sendNow(f.id("second"))
      f.session.endSwitch(reservation, changed = false)
      looked.complete(Unit)
      press.join()
      delay(100)
      assertEquals(listOf("first") to listOf("second"), f.toClaude() to f.waiting())
      // A press from after it does what it says.
      f.session.steerPicked = null
      f.session.sendNow(f.id("second")).join()
      f.await("it goes") { f.toClaude() == listOf("first", "second") }
    }
  }

  @Test
  fun `a steer that was pressed during a switch that is given up does not start the old agent`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.session.send("hello")
      val sent = f.agents.claimed.size
      val looked = kotlinx.coroutines.CompletableDeferred<Unit>()
      f.session.steerPicked = { looked.await() }
      val reservation = f.session.beginSwitch()!!
      val job = f.session.steer(j3.agents.Message("for the new one"))
      f.session.endSwitch(reservation, changed = false)
      looked.complete(Unit)
      job.join()
      delay(100)
      assertEquals(sent, f.agents.claimed.size)
      assertEquals(listOf("for the new one"), f.session.queued.value.map { it.text })
    }
  }

  @Test
  fun `an own turn that opens during the switch starts no worker, and is read when the switch is given up`() = withTempHome {
    agentTest { scope ->
      val f = running(scope)
      f.agents.made[0].finish()
      f.idle()
      val reservation = f.session.beginSwitch()!!
      f.agents.made[0].wakes(OwnWork())
      delay(100)
      assertFalse(f.session.busy)
      f.session.endSwitch(reservation, changed = false)
      f.await("it was read") { f.store.transcript(f.id).any { it is TranscriptItem.AgentMessage && it.text == "by myself" } }
      f.idle()
    }
  }

  private class OwnWork : j3.agents.OwnTurn {
    override val startedAt = System.currentTimeMillis()
    override val events = kotlinx.coroutines.flow.flow {
      emit(AgentEvent.MessageChunk("by myself"))
      emit(AgentEvent.TurnEnded("end_turn"))
    }
    override val endedBy: String? = null
    override fun end(reason: String) {}
  }

  @Test
  fun `picks, a Stop, sends and deliveries that contend with the press do not lock up and lose nothing`() = withTempHome {
    // Each round has the time limit of a test of its own: a lock is seen by the limit of each wait, and a busy computer is none.
    repeat(20) { round ->
      agentTest { scope ->
        val f = running(scope)
        val all = (1..6).map { "m$it" }
        var reservation: Long? = null
        val work = all.map { text -> scope.async { delay((0..3L).random()); if (text.last() in "123") f.submit(text) else f.session.steer(Message(text)).join() } } +
                   listOf(
                     scope.async { delay((0..3L).random()); reservation = f.session.beginSwitch() },
                     scope.async { f.session.selectPermissionMode(PermissionMode.AUTO) }, scope.async { f.session.selectModel("m") }, scope.async { f.session.stop() },
                     scope.async { f.session.queued.value.firstOrNull()?.let { f.session.sendNow(it.id).join() } },
                   )
        withTimeout(10_000) { work.awaitAll() }
        val pressed = f.toClaude().toList()
        f.session.stop()
        f.idle()
        assertEquals(pressed, f.toClaude(), "round $round: nothing went to the old agent after the press")
        // Each message is with the old agent, or waits; never both, never neither.
        assertEquals(all.sorted(), (f.toClaude().flatMap { it.split("\n\n") }.filter { it != "first" } + f.waiting()).sorted(), "round $round")
        f.change(reservation!!)
        if (f.waiting().isNotEmpty()) f.submit("go on")
        f.await("the rest went in round $round") { f.waiting().isEmpty() && !f.session.busy }
        assertEquals(all.sorted(), f.sent().flatMap { it.second.split("\n\n") }.filter { it in all }.sorted(), "round $round")
      }
    }
  }
}
