package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.AgentIdentity
import j3.threads.AgentSegment
import j3.threads.J3Thread
import j3.threads.LimitedState
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TurnOutcome
import j3.usage.ThreadUsage
import j3.usage.UsageLimit
import j3.usage.after
import j3.usage.asFound
import j3.usage.costsOf
import j3.usage.isLimited
import j3.usage.reportedLimits
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What a change of agent makes of a thread, and what the way back gives back (ruling 6 of #82). */
class SwitchStateTest {
  private val claude = AgentDefinitions.claude
  private val codex = AgentDefinitions.codex
  private val added = AgentDefinition("custom:mine", "My agent", learnsModes = true, custom = j3.settings.CustomAgent("custom:mine", "My agent", listOf("/opt/mine", "--key"))) { error("not started") }
  private val limits = listOf(UsageLimit("five_hour", "rejected", 100.0, 5_000))
  private val used = ThreadUsage(10, 100, cost = 0.5, currency = "USD", limits = limits, limitsAt = 900)

  private val thread = J3Thread(
    "id", "Totals", "/repo", "claude", "opus", ThreadState.IDLE, sessionId = "s-1", createdAt = 1, updatedAt = 7, permissionMode = PermissionMode.AUTO,
    effortId = "high", modelUnlisted = true, usage = used, modeBeforePlan = PermissionMode.AUTO_ACCEPT_EDITS, finishedAt = 6, outcome = TurnOutcome.DONE, lastSaid = "Done.",
  )
  private val limited = thread.copy(outcome = TurnOutcome.LIMITED, problem = "limit", limitedUntil = 5_000, continueAt = 5_000, continueAskedAt = 7, limitDismissed = true)

  private fun sw(from: J3Thread, a: AgentDefinition, b: AgentDefinition, mode: PermissionMode) =
    switched(from, a, b, mode, emptyList()) { (from.nameToSend?.number ?: 0L) + 1L }

  private fun toCodex(from: J3Thread = thread, mode: PermissionMode = PermissionMode.AUTO) = sw(from, claude, codex, mode)

  @Test
  fun `a switch clears the session, model, effort, usage and the mode after Plan`() {
    val now = toCodex(thread.copy(question = true, waitingOn = "q", notesTold = true, notesDue = "resume"))
    assertEquals(listOf<Any?>("codex", 1, true, true, false), listOf(now.agentId, now.segment, now.handoffDue, now.opening, now.handoffIfNew))
    assertEquals(listOf<Any?>(null, null, false, null, null, null), listOf(now.sessionId, now.modelId, now.modelUnlisted, now.effortId, now.usage, now.modeBeforePlan))
    assertEquals(listOf<Any?>(false, null, false, null), listOf(now.question, now.waitingOn, now.notesTold, now.notesDue))
    assertEquals(PermissionMode.AUTO to listOf<AgentSegment>(), now.permissionMode to now.segments)
    val back = now.previous!!
    assertEquals(AgentIdentity("claude"), back.agent)
    assertEquals(listOf<Any?>("Claude Code", 0, "s-1", "opus", true, "high", used), listOf(back.agentName, back.segment, back.sessionId, back.modelId, back.modelUnlisted, back.effortId, back.usage))
  }

  @Test
  fun `a thread that a limit ended is not limited after the switch, also when the reset time was unknown, and goes on by no wish`() {
    for (until in listOf(5_000L, null)) {
      val now = toCodex(limited.copy(limitedUntil = until))
      assertFalse(isLimited(now, 100))
      assertEquals(listOf<Any?>(null, null, null, null, null, false), listOf(now.outcome, now.problem, now.limitedUntil, now.continueAt, now.continueAskedAt, now.limitDismissed))
      assertEquals(LimitedState(until, true, "limit"), now.previous!!.limited)
      assertFalse(asFound(now, 7))
    }
  }

  @Test
  fun `a failed last turn still reads Failed`() {
    val now = toCodex(thread.copy(outcome = TurnOutcome.FAILED, problem = "broke"))
    assertEquals(TurnOutcome.FAILED to "broke", now.outcome to now.problem)
    assertNull(now.previous!!.limited)
  }

  @Test
  fun `the limits that Claude Code reported stay in the account's view after the switch, and never as the new agent's`() {
    val waiting = toCodex()
    val given = delivered(waiting, 1, carried = true, attempt = "a")
    for (now in listOf(waiting, given)) {
      assertEquals(limits to 900L, reportedLimits(listOf(now), "claude", "Claude")!!.let { it.limits to it.asOf })
      assertNull(reportedLimits(listOf(now), "codex", "Codex"))
    }
    // The newest report counts, whichever segment has it.
    val newer = given.copy(segments = given.segments + AgentSegment(2, AgentIdentity("claude"), "Claude Code", used.copy(limits = listOf(limits[0].copy(usedPercent = 3.0)), limitsAt = 950)))
    assertEquals(950L, reportedLimits(listOf(newer), "claude", "Claude")!!.asOf)
  }

  @Test
  fun `a second switch before anything was sent keeps the first agent as the way back`() {
    val now = sw(toCodex(), codex, added, PermissionMode.SUPERVISED)
    assertEquals(2 to "custom:mine", now.segment to now.agentId)
    assertEquals(AgentIdentity("claude") to PermissionMode.SUPERVISED, now.previous!!.let { it.agent to it.switchedMode })
    assertEquals(PermissionMode.AUTO, now.previous!!.permissionMode)
    assertEquals(emptyList<AgentSegment>(), now.segments)
  }

  @Test
  fun `the identity of an added agent has a fingerprint of its command, and nothing of the command`() {
    val back = sw(thread.copy(agentId = "custom:mine"), added, codex, PermissionMode.SUPERVISED).previous!!
    assertEquals(identityOf(added), back.agent)
    assertTrue(back.agent.command!!.matches(Regex("[0-9a-f]{64}")))
    assertFalse(identityOf(added.copyWith(listOf("/opt/other"))) == back.agent)
  }

  private fun AgentDefinition.copyWith(command: List<String>) = AgentDefinition(id, name, learnsModes = true, custom = custom!!.copy(command = command)) { error("not started") }

  @Test
  fun `the way back is to the program that the user confirmed, also when Settings has another one by now`() {
    val first = sw(thread, claude, added, PermissionMode.SUPERVISED)
    val answered = delivered(first, first.segment, carried = true, attempt = null)
    val before = sw(answered, added.copyWith(listOf("/opt/other")), codex, PermissionMode.SUPERVISED).previous!!
    assertEquals(identityOf(added), before.agent)
  }

  @Test
  fun `a return gives back session, model, effort, usage and limit, with a new segment number`() {
    val now = returned(toCodex(limited), claude)
    assertEquals(limited.copy(segment = 2, openingAs = identityOf(claude), handoffIfNew = true, continueAt = null, continueAskedAt = null), now)
    assertTrue(isLimited(now, 100))
    // A turn of the new agent that ended in its own way since is the last turn.
    assertEquals(TurnOutcome.FAILED, returned(toCodex(limited).copy(outcome = TurnOutcome.FAILED, problem = "x"), claude).outcome)
    assertSame(thread, returned(thread, claude))
  }

  @Test
  fun `a return to a learning agent that was in Plan keeps Plan instead of falling back to Supervised`() {
    val inPlan = thread.copy(agentId = added.id, permissionMode = PermissionMode.PLAN, modeBeforePlan = PermissionMode.AUTO_ACCEPT_EDITS)
    val away = sw(inPlan, added, claude, PermissionMode.SUPERVISED)
    val back = returned(away, added)
    assertEquals(PermissionMode.PLAN, back.permissionMode)
    assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, back.modeBeforePlan)
    // Also keeps modeBeforePlan when it is Plan.
    val planAfter = thread.copy(agentId = added.id, permissionMode = PermissionMode.SUPERVISED, modeBeforePlan = PermissionMode.PLAN)
    val away2 = sw(planAfter, added, claude, PermissionMode.SUPERVISED)
    assertEquals(PermissionMode.PLAN, returned(away2, added).modeBeforePlan)
  }

  @Test
  fun `a return keeps a mode that the user picked meanwhile, and gives Supervised when the old agent lacks it`() {
    val waiting = sw(thread.copy(agentId = "codex"), codex, claude, PermissionMode.AUTO)
    assertEquals(PermissionMode.FULL_ACCESS, returned(waiting.copy(permissionMode = PermissionMode.FULL_ACCESS), codex).permissionMode)
    val planned = returned(waiting.copy(permissionMode = PermissionMode.PLAN, modeBeforePlan = PermissionMode.AUTO), codex)
    assertEquals(PermissionMode.SUPERVISED, planned.permissionMode)
    // The mode that the switch changed comes back.
    val changed = sw(thread, claude, added, PermissionMode.SUPERVISED)
    assertEquals(PermissionMode.AUTO to PermissionMode.AUTO_ACCEPT_EDITS, returned(changed, claude).let { it.permissionMode to it.modeBeforePlan })
    // A mode after Plan that the agent has no more is none.
    assertNull(returned(changed.copy(previous = changed.previous!!.copy(modeBeforePlan = PermissionMode.AUTO)), AgentDefinition("claude", "Claude Code") { error("not started") }).modeBeforePlan)
  }

  @Test
  fun `a mode that the user picked between two switches is the mode of the return`() {
    val picked = toCodex().copy(permissionMode = PermissionMode.SUPERVISED)
    val again = sw(picked, codex, added, PermissionMode.SUPERVISED)
    assertEquals(PermissionMode.SUPERVISED to null, returned(again, claude).let { it.permissionMode to it.modeBeforePlan })
    // One that the agent does not have is Supervised there.
    val planned = sw(sw(thread.copy(agentId = "codex"), codex, claude, PermissionMode.AUTO).copy(permissionMode = PermissionMode.PLAN), claude, AgentDefinitions.replay, PermissionMode.PLAN)
    assertEquals(PermissionMode.SUPERVISED, returned(planned, codex).permissionMode)
  }

  @Test
  fun `an agent that itself waited for the conversation waits for it again after a return`() {
    val given = delivered(toCodex(), 1, carried = true, attempt = "a").copy(sessionId = "x-1", handoffDue = true)
    val now = returned(sw(given, codex, claude, PermissionMode.AUTO), codex)
    assertTrue(now.handoffDue && now.opening)
    // A thread that was only cut back has one agent, and others may start it as before.
    assertEquals(true to false, returned(toCodex(thread.copy(handoffDue = true)), claude).let { it.handoffDue to it.opening })
  }

  @Test
  fun `delivery closes the segment with its cost, once`() {
    val once = delivered(toCodex(), 1, carried = true, attempt = "a")
    assertEquals(listOf(AgentSegment(0, AgentIdentity("claude"), "Claude Code", used)), once.segments)
    assertSame(once, delivered(once, 1, carried = true, attempt = "a"))
    // For a segment that is over it does nothing.
    val again = sw(once, codex, claude, PermissionMode.AUTO)
    assertSame(again, delivered(again, 1, carried = true, attempt = "a"))
    assertSame(again, reached(again, 1))
  }

  @Test
  fun `a session that is over keeps its cost and the time of the limits, and an agent used twice has one sum`() {
    val over = used.afterSession()!!
    assertEquals(listOf<Any?>(0L, null, limits, 900L, mapOf("USD" to 0.5)), listOf(over.used, over.cost, over.limits, over.limitsAt, over.costs))
    // Done twice it is not counted twice.
    assertEquals(over, over.afterSession())
    assertNull(ThreadUsage(5, 10).afterSession())
    val next = ThreadUsage(1, 100, cost = 0.25, currency = "USD").after(over)
    assertEquals(mapOf("USD" to 0.75) to 0.25, next.costs to next.cost)
    val twice = thread.copy(usage = next, segments = listOf(AgentSegment(0, AgentIdentity("claude"), "Claude Code", ThreadUsage(1, 2, cost = 1.0)), AgentSegment(1, AgentIdentity("codex"), "Codex", ThreadUsage(1, 2, cost = 9.0, currency = "EUR"))))
    assertEquals(mapOf("USD" to 1.75), costsOf(twice, "claude"))
    assertEquals(mapOf("EUR" to 9.0), costsOf(twice, "codex"))
    assertEquals(emptyMap<String, Double>(), costsOf(twice, "gemini"))
  }

  @Test
  fun `a rewind and a session that could not be resumed keep the cost and the time of the limits`() = withTempHome {
    agentTest { scope ->
      val store = ThreadStore()
      val agents = SwitchAgents()
      val id = store.create("/tmp", agents.claude.id, null, "New thread").id
      agents.next.answer = { listOf(AgentEvent.Usage(used), AgentEvent.MessageChunk("done"), AgentEvent.TurnEnded("end_turn")) }
      val session = ThreadSession(id, store, agents.claude, scope)
      session.send("first")
      session.send("second")
      session.rewind("t2-u", restoreFiles = false)
      assertEquals(listOf<Any?>(null, limits, 900L, mapOf("USD" to 0.5)), store.get(id)!!.usage!!.let { listOf(it.cost, it.limits, it.limitsAt, it.costs) })
      session.send("third")
      assertEquals(mapOf("USD" to 1.0), costsOf(store.get(id)!!, agents.claude.id))
      agents.next = SwitchAgents.Plan().apply { resumes = { false } }
      ThreadSession(id, store, agents.claude, scope).send("fourth")
      assertEquals(mapOf("USD" to 1.0) to 900L, store.get(id)!!.usage!!.let { it.costs to it.limitsAt })
    }
  }

  @Test
  fun `the cost of a session is put aside in the write that has the new session`() = withTempHome {
    agentTest { scope ->
      val store = ThreadStore()
      val agents = SwitchAgents()
      val id = store.create("/tmp", agents.claude.id, null, "New thread").id
      store.update(id) { it.copy(sessionId = "old", usage = used) }
      store.append(id, j3.threads.TranscriptItem.UserMessage("t1-u", "first"))
      agents.next.resumes = { false }
      val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<String?, Boolean>>()
      store.onThread = { _, now -> seen += now.sessionId to (now.usage?.cost == null) }
      ThreadSession(id, store, agents.claude, scope).send("second")
      assertTrue(seen.none { (session, aside) -> session == "old" && aside }, seen.toString())
      assertEquals(mapOf("USD" to 0.5), store.get(id)!!.usage!!.costs)
    }
  }

  @Test
  fun `the scheduler sends nothing into a thread that changed its agent`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "claude", null, "Limited").id
    store.update(id) { it.copy(outcome = TurnOutcome.LIMITED, limitedUntil = 100) }
    store.setContinueAt(id, 100)
    store.update(id) { sw(it, claude, codex, PermissionMode.SUPERVISED) }
    j3.usage.ContinueAtReset(store, now = { 200 }) { _, _, _ -> error("sent") }.tick()
    assertNull(store.get(id)!!.continueAt)
  }

  @Test
  fun `a thread after a switch is not a draft`() {
    assertFalse(j3.ui.isDraft(toCodex(thread.copy(finishedAt = null, outcome = null))))
  }

  @Test
  fun `an agent that the user changed to does not stand in`() {
    assertFalse(toCodex(thread.copy(agentStandIn = true)).agentStandIn)
  }

  @Test
  fun `each field of a thread is either changed by a switch or named here as kept`() {
    val changed = setOf(
      "agentId", "modelId", "modelUnlisted", "sessionId", "permissionMode", "effortId", "usage", "outcome", "problem", "question", "modeBeforePlan", "limitedUntil", "continueAt",
      "continueAskedAt", "limitDismissed", "waitingOn", "handoffDue", "notesTold", "notesDue", "segment", "previous", "opening", "openingAs", "handoffIfNew", "agentStandIn",
    )
    val kept = setOf(
      "id", "title", "projectPath", "state", "createdAt", "updatedAt", "wantsWorktree", "worktreePath", "branch", "baseCommit", "readAt", "turnStartedAt", "turnDurationMs", "finishedAt", "lastSaid",
      "baseBranch", "baseRecorded", "linesAdded", "linesRemoved", "unreadWhenLeft", "pinned", "startedBy", "firstTurnNoted", "firstOutcome", "continues", "continuesTitle", "firstPrompt",
      "subagents", "subagentsRan", "checkedBy", "label", "reviewOf", "archivedAt", "pull", "pullAsked", "reviewOfPull", "talked", "live", "backgroundFinishedAt", "turnFinishedAt",
      // Closed at the delivery, and a record of the segments before.
      "segments", "handoffSettled", "ownName", "nameToSend", "reviewer", "lookDue", "asked",
      // Of the thread and its user, whichever agent it has (#92, #100).
      "turnArtifacts", "durableMessages", "autoContinueCount", "continueWaiting", "threadsHeld", "userStopped", "stopHeld", "waits", "questionsEndedAt",
      "issueChanges", "issueRequests", "issueAutoGrant", "boardAsk", "boardLater",
      // Of the agent's own program in the terminal: no switch is made while it lasts (#30).
      "visit", "terminalAsked",
    )
    val all = J3Thread.serializer().descriptor.let { d -> (0 until d.elementsCount).map(d::getElementName).toSet() }
    assertEquals(all, changed + kept)
    assertEquals(emptySet<String>(), changed intersect kept)
  }
}
