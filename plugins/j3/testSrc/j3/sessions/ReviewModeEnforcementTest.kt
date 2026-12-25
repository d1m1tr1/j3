package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.AgentIdentity
import j3.threads.ReviewMark
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** Every review holds its agent to a mode that only reads, and to the agent's own word that it is in it (#93, #84): no message goes without it. */
class ReviewModeEnforcementTest {
  private val said = AgentEvent.MessageChunk("done")
  private val ended = AgentEvent.TurnEnded("end_turn")

  /** A review by [agent]. [old]: one from before, which has no program of its own yet. */
  private class Rig(scope: CoroutineScope, val agents: SwitchAgents, agent: AgentDefinition, mode: PermissionMode, review: Boolean, old: Boolean, pull: Boolean, now: () -> AgentDefinition?) {
    val store = ThreadStore()
    val known = j3.agents.KnownModels()
    private val of = j3.review.ReviewOf("reviewed", "Totals", "")
    val id = store.create(
      "/tmp", agent.id, null, "Review: Totals", permissionMode = mode,
      review = if (!review || old) null else ReviewMark(of.takeIf { !pull }, j3.pulls.PullReview(45, "o/n", "https://x/45", "Totals").takeIf { pull }, identityOf(agent)),
    ).id.also { id -> if (old) store.update(id) { if (pull) it.copy(reviewOfPull = j3.pulls.PullReview(45, "o/n", "https://x/45", "Totals")) else it.copy(reviewOf = of) } }
    val session = ThreadSession(id, store, agent, scope, currentAgent = { if (it == agent.id) now() else agents.byId(it) }, knownModels = known, claudeConfig = { Path.of("/nonexistent-j3-test-config") })
    val back = CopyOnWriteArrayList<String>()
    val thread get() = store.get(id)!!
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Sent ${agents.claimed}, back $back, notices ${notices()}, ${session.switchProblem.value}", e) }
    }
    suspend fun says(text: String) {
      session.submit(Message(text), onNotStarted = { back += text })
      await("idle after $text") { !session.busy }
    }
    private fun name() = thread.agentId.let { if (it.startsWith("custom")) "My agent" else if (it.startsWith("codex")) "Codex" else "Claude Code" }
    fun line() = j3.ui.chat.switchLine(thread, name(), session.switchProblem.value, 0, signsIn = false, idle = true, cut = false)?.text
  }

  private fun rig(scope: CoroutineScope, agents: SwitchAgents = SwitchAgents(), agent: AgentDefinition = agents.claude, mode: PermissionMode = PermissionMode.PLAN,
                  review: Boolean = true, old: Boolean = false, pull: Boolean = false, now: () -> AgentDefinition? = { agent }) = Rig(scope, agents, agent, mode, review, old, pull, now)

  private fun mine(agents: SwitchAgents, command: String = "/opt/one", modes: List<String>) =
    AgentDefinition("custom:mine", "My agent", learnsModes = true, custom = j3.settings.CustomAgent("custom:mine", "My agent", listOf(command))) { scope ->
      agents.next.modes = modes
      agents.codex.connect(scope)
    }

  @Test
  fun `the first message goes when the agent said itself that it is in the mode, in a new review and in one from before`() = withTempHome {
    agentTest { scope ->
      for (old in listOf(false, true)) for (pull in listOf(false, true)) {
        val r = rig(scope, old = old, pull = pull)
        r.says("review it")
        assertEquals(listOf("claude-test" to "review it"), r.agents.claimed.toList(), "old=$old pull=$pull ${r.notices()}")
        assertEquals(listOf("plan"), r.agents.made.single().modes.toList())
        assertEquals(emptyList<String>(), r.back.toList())
      }
      // One that says nothing when it is asked for the mode it starts in, as Codex: what it said at the start counts.
      val agents = SwitchAgents()
      agents.next.modes = listOf("read-only", "agent")
      agents.next.confirms = { false }
      val r = rig(scope, agents, agents.codex, PermissionMode.SUPERVISED)
      r.says("review it")
      assertEquals(listOf("codex-test" to "review it"), agents.claimed.toList(), r.notices().toString())
    }
  }

  @Test
  fun `an agent that takes the mode and does not say it is in it, or refuses it, gets nothing, and the message is back in the box`() = withTempHome {
    agentTest { scope ->
      for (old in listOf(false, true)) for (refuses in listOf(false, true)) {
        val r = rig(scope, old = old)
        if (refuses) r.agents.next.takesMode = { false } else r.agents.next.confirms = { false }
        r.says("review it")
        val what = "old=$old refuses=$refuses"
        assertEquals(emptyList<Pair<String, String>>(), r.agents.claimed.toList(), what)
        assertEquals(listOf("review it"), r.back.toList(), "$what ${r.notices()}")
        assertEquals("Claude Code could not be put in its Plan mode. Your message is back in the box. The conversation is kept.", r.line(), what)
        assertTrue(r.agents.made.single().closed, what)
        assertEquals(emptyList<String>(), r.users(), what)
        // Try again: a new agent, asked again.
        r.agents.next = SwitchAgents.Plan()
        r.says("review it")
        assertEquals(listOf("claude-test" to "review it"), r.agents.claimed.toList(), what)
        assertEquals(null, r.session.switchProblem.value, what)
      }
    }
  }

  @Test
  fun `an agent whose session has no such mode gets nothing - from the box, from the queue and of another thread`() = withTempHome {
    agentTest { scope ->
      for (mode in listOf(PermissionMode.SUPERVISED, PermissionMode.PLAN)) for (from in listOf("box", "queue", "thread")) for (old in listOf(false, true)) {
        val agents = SwitchAgents()
        val r = rig(scope, agents, mine(agents, modes = listOf("wild")), mode, old = old)
        when (from) {
          "box" -> r.says("go on")
          "queue" -> r.session.queue("go on")
          else -> r.session.deliverFromThread(j3.talk.ThreadFacts("o", "Other", "Codex", "/tmp", j3.threads.ThreadState.IDLE, null, false, AgentIdentity("codex-test")), "go on", onDropped = {})
        }
        r.await("the agent was let go") { agents.made.isNotEmpty() && agents.made.all { it.closed } && !r.session.busy }
        val what = "$mode from $from old=$old: ${r.notices()} ${r.session.switchProblem.value}"
        assertEquals(emptyList<Pair<String, String>>(), agents.claimed.toList(), what)
        val sentence = if (mode == PermissionMode.PLAN) "My agent has no Plan mode." else "This review is read-only. j3 cannot make My agent keep that."
        assertTrue(sentence in r.session.switchProblem.value?.detail.orEmpty(), what)
        assertEquals(if (from == "box") listOf("go on") else emptyList(), r.back.toList(), what)
        assertEquals(if (from == "box") 0 else 1, r.session.queue.value.messages.size, what)
        assertEquals(from != "box", r.session.switchProblem.value?.inQueue, what)
      }
    }
  }

  @Test
  fun `one of the catalogue that nobody saw ask gets nothing either, whatever its session names`() = withTempHome {
    agentTest { scope ->
      val agents = SwitchAgents()
      val unproven = AgentDefinition("antigravity", "Antigravity", learnsModes = true, askingUnproven = true) { agents.next.modes = listOf("default", "plan"); agents.codex.connect(it) }
      val r = rig(scope, agents, unproven, PermissionMode.SUPERVISED, old = true)
      r.says("go on")
      assertEquals(emptyList<Pair<String, String>>(), agents.claimed.toList())
      assertEquals("This review is read-only. j3 cannot make Antigravity keep that.", r.session.switchProblem.value?.detail)
      // And no review is given to it.
      val claude = rig(scope)
      assertTrue(switchFit(claude.thread, unproven, setOf(PermissionMode.PLAN, PermissionMode.SUPERVISED)) is SwitchFit.Refused)
    }
  }

  @Test
  fun `a thread that is no review goes on as before - the agent takes the mode, and its word is not waited for`() = withTempHome {
    agentTest { scope ->
      val r = rig(scope, mode = PermissionMode.SUPERVISED, review = false)
      r.agents.next.confirms = { false }
      r.says("go on")
      assertEquals(listOf("claude-test" to "go on"), r.agents.claimed.toList())
      val agents = SwitchAgents()
      val own = rig(scope, agents, mine(agents, modes = listOf("wild")), PermissionMode.SUPERVISED, review = false)
      own.says("go on")
      assertEquals(1, agents.claimed.size, own.notices().toString())
    }
  }

  @Test
  fun `an agent that leaves the mode is put back, and stopped when it refuses or does not say it is back - in a review that never changed its agent`() = withTempHome {
    agentTest { scope ->
      for (inTurn in listOf(true, false)) for (what in listOf("goes back", "refuses", "says nothing")) {
        val r = rig(scope)
        r.agents.next.holds = { inTurn }
        r.agents.next.answer = { if (inTurn) listOf(said) else listOf(said, ended) }
        r.session.submit(Message("review it"))
        r.await("it has the message") { r.agents.made.firstOrNull()?.let { if (inTurn) it.holding.isCompleted else !r.session.busy && it.prompts.isNotEmpty() } == true }
        val agent = r.agents.made.single()
        if (what == "refuses") agent.plan.takesMode = { false }
        if (what == "says nothing") agent.plan.confirms = { false }
        agent.saysMode("auto")
        r.await("it is told to go back") { agent.modes.size == 2 }
        if (what == "goes back") {
          delay(400)
          assertFalse(agent.closed)
          agent.finish()
          r.await("idle") { !r.session.busy }
          agent.plan.holds = { false }
          agent.plan.answer = { listOf(said, ended) }
          r.says("more")
          assertEquals(1, r.agents.made.size)
        }
        else {
          r.await("the agent is closed") { agent.closed && !r.session.busy }
          assertTrue(r.notices().any { it == "Claude Code left the mode of this read-only review and did not go back to it. j3 stopped it." }, "$inTurn $what ${r.notices()}")
        }
      }
    }
  }

  @Test
  fun `a session that is taken up again is asked for its word as a new one is`() = withTempHome {
    agentTest { scope ->
      for (confirms in listOf(true, false)) {
        val r = rig(scope, old = true)
        r.store.update(r.id) { it.copy(sessionId = "claude-test-old") }
        r.agents.next.confirms = { confirms }
        r.says("go on")
        assertEquals("claude-test-old", r.agents.made.single().askedToResume)
        assertEquals(if (confirms) 1 else 0, r.agents.claimed.size, r.notices().toString())
        assertEquals(if (confirms) emptyList() else listOf("go on"), r.back.toList())
      }
    }
  }

  @Test
  fun `an agent that leaves the mode right after it gave its word gets nothing`() = withTempHome {
    agentTest { scope ->
      val r = rig(scope)
      r.says("review it")
      val agent = r.agents.made.single()
      // Its word is good, and gone before the message is let through.
      agent.asked = { agent.asked = {}; agent.saysMode("auto") }
      agent.plan.takesMode = { false }
      r.agents.next = SwitchAgents.Plan()
      r.session.submit(Message("more"), onNotStarted = { r.back += "more" })
      r.await("the agent is closed") { agent.closed }
      assertEquals(1, agent.prompts.size)
    }
  }

  @Test
  fun `in a review that an agent asked for, messages that were to go together all stay in the queue when the agent left the mode`() = withTempHome {
    agentTest { scope ->
      val r = rig(scope)
      r.agents.next.holds = { it == "hold" }
      r.agents.next.answer = { if (it == "hold") listOf(said) else listOf(said, ended) }
      r.says("review it")
      r.store.update(r.id) { it.copy(asked = j3.review.AskedOpinion("k")) }
      val agent = r.agents.made.single()
      r.session.submit(Message("hold"))
      r.await("the turn runs") { agent.holding.isCompleted }
      for (text in listOf("a", "b")) r.session.submit(Message(text), onDropped = { r.back += "dropped $text" }, onNotStarted = { r.back += text })
      agent.asked = { agent.asked = {}; agent.saysMode("auto") }
      agent.plan.takesMode = { false }
      agent.finish()
      r.await("the agent is closed") { agent.closed && !r.session.busy }
      assertEquals(emptyList<String>() to listOf("a", "b"), r.back.toList() to r.session.queued.value.map { it.text })
      assertEquals(listOf("review it", "hold"), agent.prompts.toList())
    }
  }

  @Test
  fun `an agent that says in its reply that it left the mode is stopped, also one that j3 knows from its sessions alone and that has no asking mode`() = withTempHome {
    agentTest { scope ->
      for (own in listOf(false, true)) {
        val agents = SwitchAgents()
        val r = if (own) rig(scope, agents, mine(agents, modes = listOf("plan", "wild"))) else rig(scope, agents)
        agents.next.takesMode = { id -> id == "plan" && agents.made.firstOrNull()?.modes.orEmpty().size < 2 }
        agents.next.holds = { true }
        agents.next.answer = { listOf(said, AgentEvent.ModeChanged(if (own) "wild" else "auto")) }
        r.session.submit(Message("review it"))
        r.await("the agent is closed, own=$own") { agents.made.firstOrNull()?.closed == true && !r.session.busy }
        val name = if (own) "My agent" else "Claude Code"
        assertTrue(r.notices().any { it == "$name left the mode of this read-only review and did not go back to it. j3 stopped it." }, "own=$own ${r.notices()}")
        assertEquals(PermissionMode.PLAN, r.thread.permissionMode, "j3's own answers take no review over")
      }
    }
  }

  @Test
  fun `nothing goes into a running turn while the agent does not say that it is in the mode`() = withTempHome {
    agentTest { scope ->
      val r = rig(scope)
      r.agents.next.holds = { "review" in it }
      r.agents.next.answer = { if ("review" in it) listOf(said) else listOf(said, ended) }
      r.session.submit(Message("review it"))
      r.await("it has the message") { r.agents.made.firstOrNull()?.holding?.isCompleted == true }
      val agent = r.agents.made.single()
      agent.plan.confirms = { false }
      agent.saysMode("auto")
      r.session.steer(Message("now")).join()
      assertEquals(emptyList<String>(), agent.steered.toList())
      r.await("the agent is closed") { agent.closed }
    }
  }

  @Test
  fun `a mode the session does not have is no mode of a review, also when j3 could answer in its place`() = withTempHome {
    agentTest { scope ->
      val agents = SwitchAgents()
      val r = rig(scope, agents, mine(agents, modes = listOf("plan", "wild")), PermissionMode.PLAN)
      r.says("go on")
      assertEquals(1, agents.claimed.size, r.notices().toString())
      r.session.selectPermissionMode(PermissionMode.SUPERVISED)
      assertEquals(PermissionMode.PLAN, r.thread.permissionMode)
    }
  }

  @Test
  fun `another program under the id of the reviewer gets nothing, before the first start and between two, until the user says so`() = withTempHome {
    agentTest { scope ->
      for (started in listOf(false, true)) for (old in listOf(false, true)) {
        // A review from before has no program until its next start: the one of that start is its.
        if (old && !started) continue
        val agents = SwitchAgents()
        val first = mine(agents, "/opt/one", listOf("plan", "default"))
        val second = mine(agents, "/opt/two", listOf("plan", "default"))
        var now = first
        val r = rig(scope, agents, first, PermissionMode.PLAN, old = old) { now }
        if (started) {
          r.says("review it")
          assertEquals(identityOf(first), r.thread.openingAs)
        }
        now = second
        val sent = agents.claimed.size
        r.says("go on")
        val what = "started=$started old=$old ${r.notices()}"
        assertEquals(sent, agents.claimed.size, what)
        assertEquals(SwitchProblem.Kind.CHANGED, r.session.switchProblem.value?.kind, what)
        assertEquals(listOf("go on"), r.back.toList(), what)
        assertEquals("My agent was changed in Settings after you picked it. Your message is back in the box. The conversation is kept.", r.line(), what)
        // Try again asks the user, who picks it again. Its modes are known from another thread of it.
        r.known.keepModes(second.id, listOf("/opt/two"), setOf(PermissionMode.PLAN, PermissionMode.SUPERVISED))
        assertEquals(SwitchResult.Done, r.session.switchAgent(second, r.session.switchSeen(second)!!), what)
        assertEquals(identityOf(second), r.thread.openingAs)
        r.says("go on")
        assertEquals(sent + 1, agents.claimed.size, "$what then ${r.notices()}")
      }
    }
  }
}
