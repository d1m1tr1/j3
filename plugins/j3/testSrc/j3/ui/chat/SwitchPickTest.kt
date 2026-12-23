package j3.ui.chat

import j3.agents.AgentDefinition
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.sessions.SwitchAgents
import j3.sessions.ThreadSession
import j3.settings.CustomAgent
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** A pick of another agent in the picker: what it asks, what it does, and which agents it is not offered for (#82, S1). */
class SwitchPickTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val model: ChatViewModel, val agents: SwitchAgents, val asked: List<String>, val requests: List<ComposerRequest>, val signedIn: List<String>) {
    val agent get() = store.get(id)!!.agentId
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. $agent, asked $asked, ${notices()}", e) }
    }
  }

  private suspend fun fixture(scope: CoroutineScope, talked: Boolean = true, extra: List<AgentDefinition> = emptyList(), mine: (() -> AgentDefinition)? = null, known: j3.agents.KnownModels? = null, drafts: Drafts = Drafts(), answer: suspend (SwitchAsking) -> Unit = { it.press(it.question.value!!); it.over.await() }): Fixture {
    val store = ThreadStore()
    val agents = SwitchAgents()
    fun all() = listOf(agents.claude, agents.codex) + extra + listOfNotNull(mine?.invoke())
    fun find(id: String) = all().firstOrNull { it.id == id }
    val signedIn = CopyOnWriteArrayList<String>()
    val id = store.create("/tmp", agents.claude.id, null, "Totals").id
    val session = ThreadSession(id, store, agents.claude, scope, currentAgent = { all().firstOrNull { a -> a.id == it } }, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
    if (talked) session.send("first")
    val asked = CopyOnWriteArrayList<String>()
    val requests = CopyOnWriteArrayList<ComposerRequest>()
    val listening = CompletableDeferred<Unit>()
    scope.launch { ComposerRequests.requests.onSubscription { listening.complete(Unit) }.collect { if (it.threadId == id) requests += ComposerRequests.takeLeft(id) ?: it } }
    listening.await()
    val model = ChatViewModel(id, store, session, "Claude Code", agents.claude.modes, scope, allAgents = ::all, known = known, drafts = drafts, signIns = j3.settings.SignIns(::find, { true }, { id, name -> signedIn += "$id $name" }), askSwitch = SwitchAsker { asking, _ -> asked += asking.question.value!!.title; answer(asking) }).loaded()
    // The picker shows its rows once the thread was read.
    withTimeout(10_000) { while (model.state.value.newThread?.locked != talked) delay(5) }
    return Fixture(store, id, session, model, agents, asked, requests, signedIn)
  }

  @Test
  fun `a pick in a thread with messages asks, and Switch changes the agent and puts the caret into the box`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      assertTrue(f.model.pickAgent("codex-test"))
      f.await("the agent is changed") { f.agent == "codex-test" && f.requests.any { it.focus } }
      assertEquals(listOf("Switch to Codex?"), f.asked)
      f.await("the view has it") { f.model.state.value.agentName == "Codex" }
    }
  }

  @Test
  fun `Cancel changes nothing and gives the focus back to the picker's button`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope, answer = { it.cancel() })
      assertTrue(f.model.pickAgent("codex-test"))
      f.await("the button has the focus") { f.requests.any { it.focusPicker } }
      assertEquals("claude-test" to emptyList<String>(), f.agent to f.notices())
      // It can be asked again.
      assertTrue(f.model.pickAgent("codex-test"))
      f.await("it asked again") { f.asked.size == 2 }
    }
  }

  @Test
  fun `the pick of the agent to go back to asks nothing, and an empty thread keeps its own way`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.model.pickAgent("codex-test")
      f.await("the agent is changed") { f.agent == "codex-test" && f.requests.any { it.focus } }
      assertTrue(f.model.pickAgent("claude-test"))
      f.await("it is back") { f.agent == "claude-test" && f.requests.count { it.focus } == 2 }
      assertEquals(1, f.asked.size)
      val g = fixture(scope, talked = false)
      assertFalse(g.model.pickAgent("codex-test"))
      g.await("the empty thread has it") { g.agent == "codex-test" }
      assertEquals(emptyList<String>() to 0, g.asked to g.store.get(g.id)!!.segment)
    }
  }

  @Test
  fun `a pick of the agent before while the new one has a message asks first`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope, answer = { if ("Codex" in it.question.value!!.title) it.press(it.question.value!!) else it.cancel(); it.over.await() })
      f.model.pickAgent("codex-test")
      f.await("the agent is changed") { f.agent == "codex-test" && f.requests.any { it.focus } }
      f.agents.next.holds = { true }
      f.agents.next.answer = { emptyList() }
      f.session.submit("go on")
      f.await("it has the message") { f.agents.of("codex-test").firstOrNull()?.holding?.isCompleted == true }
      f.await("the view knows") { f.model.state.value.running }
      f.model.switchBack()
      delay(200)
      f.model.pickAgent("claude-test")
      f.await("it asks") { f.asked.size == 2 }
      delay(50)
      assertEquals("codex-test" to true, f.agent to f.session.busy)
      f.agents.of("codex-test").single().finish()
    }
  }

  @Test
  fun `a message that was pressed for the agent before and is still being looked at does not go to the new one`() = withTempHome {
    agentTest { scope ->
      for (steer in listOf(false, true)) {
        val f = fixture(scope)
        // The files of a message are looked at after the press: the user changes the agent meanwhile.
        f.model.beforeSubmit = { kotlinx.coroutines.runBlocking { assertEquals(j3.sessions.SwitchResult.Done, f.session.switchAgent(f.agents.codex, f.session.switchSeen(f.agents.codex)!!)) } }
        val sent = if (steer) f.model.steer("for Claude Code") else f.model.send("for Claude Code")
        delay(200)
        f.await("nothing runs") { !f.session.busy }
        assertEquals(emptyList<SwitchAgents.Connection>(), f.agents.of("codex-test"))
        // It is in the box still: not gone, not sent, and not in the queue.
        assertFalse(sent)
        assertEquals(emptyList<String>(), f.session.queued.value.map { it.text })
      }
    }
  }

  @Test
  fun `a message that was pressed during a change that is given up stays in the box and does not start the old agent`() = withTempHome {
    agentTest { scope ->
      for (steer in listOf(false, true)) {
        val f = fixture(scope)
        val before = f.agents.claimed.size
        val reservation = f.session.beginSwitch()!!
        f.model.beforeSubmit = { f.session.endSwitch(reservation, changed = false) }
        assertFalse(if (steer) f.model.steer("for Codex") else f.model.send("for Codex"))
        delay(200)
        assertEquals(before, f.agents.claimed.size)
        assertEquals(emptyList<String>(), f.session.queued.value.map { it.text })
      }
    }
  }

  @Test
  fun `the focus that a change gives to the box keeps the words that wait for it`() {
    ComposerRequests.insertWhenShown("t-words", "some words", nowMs = 1_000)
    ComposerRequests.focusWhenShown("t-words", nowMs = 1_001)
    val left = ComposerRequests.takeLeft("t-words", nowMs = 1_002)!!
    assertEquals("some words" to true, left.insert to left.focus)
  }

  @Test
  fun `a changed command does not inherit the modes of the old one`() = withTempHome { home ->
    agentTest { scope ->
      var command = "/opt/one"
      fun mine() = AgentDefinition("custom:mine", "My agent", learnsModes = true, custom = CustomAgent("custom:mine", "My agent", listOf(command))) { error("not started") }
      val known = j3.agents.KnownModels(home.resolve("models.json"))
      known.keepModes("custom:mine", listOf(command), setOf(PermissionMode.SUPERVISED))
      val f = fixture(scope, mine = ::mine, known = known)
      f.store.update(f.id) { it.copy(reviewOf = j3.review.ReviewOf("x", "Totals", "")) }
      f.model.pickerOpened()
      delay(100)
      assertEquals(null, f.model.state.value.refusedAgents["custom:mine"])
      command = "/opt/two"
      f.store.update(f.id) { it.copy(title = "Totals 2") }
      f.await("it is off") { "custom:mine" in f.model.state.value.refusedAgents }
    }
  }

  @Test
  fun `a pick of a refused agent, of the thread's own, and a second pick while it asks do nothing`() = withTempHome {
    agentTest { scope ->
      val answered = CompletableDeferred<Unit>()
      val f = fixture(scope, answer = { answered.await(); it.cancel() })
      assertFalse(f.model.pickAgent("claude-test"))
      f.model.pickAgent("codex-test")
      f.await("it asks") { f.asked.size == 1 }
      f.model.pickAgent("codex-test")
      delay(50)
      assertEquals(1, f.asked.size)
      answered.complete(Unit)
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.PLAN) }
      f.await("the row is off") { f.model.state.value.refusedAgents.isNotEmpty() }
      assertFalse(f.model.pickAgent("codex-test"))
      assertEquals("claude-test", f.agent)
    }
  }

  @Test
  fun `an agent that cannot keep the thread's mode is refused with the reason, in Plan and in a review`() = withTempHome {
    agentTest { scope ->
      val mine = AgentDefinition("custom:mine", "My agent", learnsModes = true, custom = CustomAgent("custom:mine", "My agent", listOf("/opt/x"))) { error("not started") }
      val f = fixture(scope, extra = listOf(mine))
      assertEquals(emptyMap<String, String>(), f.model.state.value.refusedAgents)
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.PLAN) }
      f.await("both are off") { f.model.state.value.refusedAgents.size == 2 }
      assertEquals("Codex has no Plan mode. Leave Plan to switch.", f.model.state.value.refusedAgents["codex-test"])
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.SUPERVISED, reviewOf = j3.review.ReviewOf("x", "Totals", "")) }
      f.await("only the added one is off") { f.model.state.value.refusedAgents == mapOf("custom:mine" to "This review is read-only. j3 cannot make My agent keep that.") }
      f.store.update(f.id) { it.copy(reviewOf = null, state = ThreadState.SETTLED) }
      f.await("a settled thread changes to none") { f.model.state.value.refusedAgents["codex-test"] == "This thread is settled. Open it again to change its agent." }
    }
  }

  @Test
  fun `a change that is refused in the question is said in the thread`() = withTempHome {
    agentTest { scope ->
      lateinit var f: Fixture
      f = fixture(scope, answer = { f.store.update(f.id) { t -> t.copy(state = ThreadState.SETTLED) }; it.look() })
      f.model.pickAgent("codex-test")
      f.await("it is said") { "This thread is settled. Open it again to change its agent." in f.notices() }
      assertEquals("claude-test", f.agent)
    }
  }

  @Test
  fun `the line, the button and the row show the new agent at once, and Back asks nothing and takes the line away`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val blocks = f.model.state.value.blocks
      assertNull(f.model.state.value.switchLine)
      f.model.pickAgent("codex-test")
      f.await("the line is there") { f.model.state.value.switchLine != null }
      val state = f.model.state.value
      assertEquals("Codex answers from your next message. Nothing is sent to it yet.", state.switchLine!!.text)
      assertEquals(listOf("Codex", "codex-test", "X"), listOf(state.agentName, state.newThread!!.agentId, tabMarkOf(f.store.get(f.id)!!.copy(agentId = "codex"))!!.letter))
      // The chat is as it was before the first message.
      assertEquals(blocks, state.blocks)
      f.model.switchBack()
      f.await("it is gone") { f.model.state.value.switchLine == null }
      assertEquals("claude-test" to 1, f.agent to f.asked.size)
    }
  }

  @Test
  fun `Back that is pressed before the change is over takes effect after it, and once`() = withTempHome {
    agentTest { scope ->
      val closed = CompletableDeferred<Unit>()
      val f = fixture(scope, answer = { it.press(it.question.value!!); it.over.await(); closed.await() })
      f.model.pickAgent("codex-test")
      f.await("the line is there") { f.model.state.value.switchLine != null }
      f.model.switchBack()
      f.model.switchBack()
      delay(50)
      assertEquals("codex-test", f.agent)
      closed.complete(Unit)
      f.await("it is taken back") { f.agent == "claude-test" && f.model.state.value.switchLine == null }
      // The second press found nothing to take back, and says nothing.
      f.await("another agent can be picked") { f.model.pickAgent("codex-test") }
      f.await("it is changed again") { f.agent == "codex-test" }
      delay(50)
      assertEquals(Triple("codex-test", emptyList<String>(), 2), Triple(f.agent, f.notices(), f.asked.size))
    }
  }

  @Test
  fun `a message that goes after the press on Back stays with the new agent`() = withTempHome {
    agentTest { scope ->
      val closed = CompletableDeferred<Unit>()
      val f = fixture(scope, answer = { it.press(it.question.value!!); it.over.await(); closed.await() })
      f.model.pickAgent("codex-test")
      f.await("the line is there") { f.model.state.value.switchLine != null }
      f.model.switchBack()
      assertTrue(f.model.send("go on"))
      f.await("the message has gone") { f.store.get(f.id)!!.let { it.previous == null && it.state == ThreadState.IDLE } }
      closed.complete(Unit)
      delay(100)
      assertEquals("codex-test" to emptyList<String>(), f.agent to f.notices())
    }
  }

  @Test
  fun `a message of another thread says for whom it was approved, and Send to Codex gives it to Codex`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.agents.made.last().plan.holds = { true }
      f.agents.made.last().plan.answer = { listOf(j3.agents.AgentEvent.MessageChunk("so")) }
      f.session.submit("more")
      f.await("it runs") { f.agents.made.last().holding.isCompleted }
      f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Plan the release", "claude", "/tmp", ThreadState.IDLE, null, false), "Are the totals done?", onDropped = {})
      f.model.pickAgent("codex-test")
      f.await("the line is there") { f.model.state.value.switchLine != null && f.model.state.value.approvedForOther.isNotEmpty() }
      val id = f.session.queued.value.single().id
      assertEquals(mapOf(id to "Approved for Claude Code, not for Codex."), f.model.state.value.approvedForOther)
      // It is not counted: it does not go with the user's next message.
      assertEquals("Codex answers from your next message. Nothing is sent to it yet.", f.model.state.value.switchLine!!.text)
      f.model.sendToAgent(id, f.model.state.value.answers)
      f.await("it is Codex's") { f.model.state.value.approvedForOther.isEmpty() }
      delay(50)
      assertTrue(f.model.state.value.opening && f.agents.of("codex-test").isEmpty())
    }
  }

  @Test
  fun `a failure offers the sign-in of the new agent, and one whose command changed is asked about again`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.model.pickAgent("codex-test")
      f.await("the line is there") { f.model.state.value.switchLine != null }
      f.agents.next.answer = { listOf(j3.agents.AgentEvent.Failed("Sign in", signIn = true)) }
      assertTrue(f.model.send("go on"))
      f.await("it is refused") { f.model.state.value.switchLine?.warns == true }
      assertEquals(listOf(SwitchLink.SIGN_IN, SwitchLink.TRY_AGAIN, SwitchLink.BACK), f.model.state.value.switchLine!!.links)
      f.model.signInNew()
      assertEquals(listOf("codex-test Codex"), f.signedIn)
    }
  }

  @Test
  fun `N90 - the first message whose agent is not installed is the draft again, with the reason over the box`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope, talked = false)
      f.agents.next.onStart = { throw j3.agents.ProgramProblem.notInstalled("claude-test", "Claude Code") }
      assertTrue(f.model.send("go on"))
      f.await("it is back") { f.model.state.value.switchLine?.warns == true }
      assertEquals("Claude Code was not found on this computer. Your message is back in the box.", f.model.state.value.switchLine!!.text)
      assertEquals("go on", Drafts().readChecked(f.id)?.text)
      assertTrue(f.model.state.value.items.isEmpty() && f.model.state.value.queued.isEmpty())
      f.agents.next = SwitchAgents.Plan()
      assertTrue(f.model.send("go on"))
      f.await("it went") { f.agents.claimed.map { it.second } == listOf("go on") }
      f.await("the line is gone") { f.model.state.value.switchLine == null }
    }
  }

  @Test
  fun `N90 - a tab that closes keeps the message that came back, beside a paste that is on its way`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope, talked = false)
      f.agents.next.onStart = { throw j3.agents.ProgramProblem.notInstalled("claude-test", "Claude Code") }
      assertTrue(f.model.send("go on"))
      f.await("it is back") { f.model.state.value.switchLine?.warns == true }
      f.model.pastePending("pasted")
      f.model.closeDraft("typed")!!.join()
      assertEquals("go on\n\ntyped\npasted", Drafts().readChecked(f.id)?.text)
    }
  }

  @Test
  fun `N90 - a message that comes back while its tab closes is in the draft once`() = withTempHome {
    agentTest { scope ->
      lateinit var model: ChatViewModel
      var closes = false
      // The box goes in the moment in which the message that came back is put into the draft of the disk.
      val drafts = object : Drafts() {
        override fun readChecked(threadId: String): Draft? = super.readChecked(threadId).also { if (closes) { closes = false; model.closeDraft("typed since") } }
      }
      val f = fixture(scope, talked = false, drafts = drafts)
      model = f.model
      val starts = CompletableDeferred<Unit>()
      val fails = CompletableDeferred<Unit>()
      f.agents.next.onStart = { starts.complete(Unit); fails.await(); throw j3.agents.ProgramProblem.notInstalled("claude-test", "Claude Code") }
      assertTrue(f.model.send("go on"))
      f.model.boxEmptied()
      starts.await()
      f.model.closed()
      closes = true
      fails.complete(Unit)
      f.await("the turn is over") { !f.session.busy }
      DraftWrites.await(f.id)
      assertFalse(closes)
      assertEquals("go on\n\ntyped since", Drafts().readChecked(f.id)?.text)
    }
  }

  @Test
  fun `N90 - a message stays in the chat until the box that took it with it has written the draft`() = withTempHome {
    agentTest { scope ->
      lateinit var model: ChatViewModel
      val taken = java.util.concurrent.CountDownLatch(1)
      val writes = java.util.concurrent.CountDownLatch(1)
      // The box is asked for its files after it took the message, and before it hands its draft over.
      val files = object : AbstractList<j3.agents.Attachment>() {
        override val size: Int get() { taken.countDown(); writes.await(); return 0 }
        override fun get(index: Int): j3.agents.Attachment = throw IndexOutOfBoundsException()
      }
      val closes = java.util.concurrent.atomic.AtomicBoolean()
      val drafts = object : Drafts() {
        override fun readChecked(threadId: String): Draft? = super.readChecked(threadId).also {
          if (closes.compareAndSet(true, false)) {
            kotlin.concurrent.thread(isDaemon = true) { model.closeUnshown("typed since", files) }
            taken.await()
          }
        }
      }
      val f = fixture(scope, talked = false, drafts = drafts)
      model = f.model
      val starts = CompletableDeferred<Unit>()
      val fails = CompletableDeferred<Unit>()
      f.agents.next.onStart = { starts.complete(Unit); fails.await(); throw j3.agents.ProgramProblem.notInstalled("claude-test", "Claude Code") }
      assertTrue(f.model.send("go on"))
      f.model.boxEmptied()
      starts.await()
      f.model.closed()
      closes.set(true)
      fails.complete(Unit)
      try {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { taken.await() }
        delay(300)
        assertTrue(f.session.busy && f.store.transcript(f.id).any { (it as? TranscriptItem.UserMessage)?.text == "go on" }, "it is in the chat while it is in no draft")
      }
      finally {
        writes.countDown()
      }
      f.await("the turn is over") { !f.session.busy }
      DraftWrites.await(f.id)
      assertEquals("go on\n\ntyped since", Drafts().readChecked(f.id)?.text)
    }
  }

  @Test
  fun `N90 - a message that got no reply makes no conversation that is kept`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope, talked = false)
      f.agents.next.onStart = { throw com.agentclientprotocol.protocol.JsonRpcException(j3.agents.AUTH_REQUIRED_CODE, "Authentication required") }
      f.model.send("one")
      f.await("the sign-in is asked for") { f.model.state.value.items.any { (it as? TranscriptItem.Notice)?.signIn == true } && !f.session.busy }
      f.agents.next.onStart = { throw j3.agents.ProgramProblem.notInstalled("claude-test", "Claude Code") }
      f.model.send("two")
      f.await("it is back") { f.model.state.value.switchLine?.warns == true }
      assertEquals("Claude Code was not found on this computer. Your message is back in the box.", f.model.state.value.switchLine!!.text)
    }
  }

  @Test
  fun `an agent whose command changed after the pick can be confirmed again`() = withTempHome {
    agentTest { scope ->
      var command = "/opt/one"
      lateinit var agents: SwitchAgents
      fun mine() = AgentDefinition("custom:mine", "My agent", learnsModes = true, custom = CustomAgent("custom:mine", "My agent", listOf(command)), connect = { agents.codex.connect(it) })
      val f = fixture(scope, mine = ::mine)
      agents = f.agents
      f.agents.next.modes = listOf("default")
      f.model.pickAgent("custom:mine")
      f.await("the agent is changed") { f.agent == "custom:mine" }
      command = "/opt/two"
      assertTrue(f.model.send("go on"))
      f.await("it is not started") { f.model.state.value.switchLine?.warns == true }
      f.model.pickAgain()
      f.await("it was asked again, and the line is quiet") { f.asked.size == 2 && f.model.state.value.switchLine?.warns == false }
      assertTrue(f.model.send("go on"))
      f.await("it goes") { f.agents.claimed.size == 2 }
    }
  }

  @Test
  fun `before the first message to the new agent a picked model is a wish that asks nothing`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.model.pickAgent("codex-test")
      f.await("the agent is changed") { f.agent == "codex-test" }
      f.model.selectModel("gpt-x", forAgent = "codex-test")
      f.await("the wish is kept") { f.store.get(f.id)!!.modelId == "gpt-x" }
      assertEquals(1 to 1, f.asked.size to f.agents.made.size)
      assertNull(f.store.get(f.id)!!.sessionId)
    }
  }
}
