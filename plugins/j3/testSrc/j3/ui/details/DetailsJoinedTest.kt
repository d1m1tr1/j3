package j3.ui.details

import j3.actions.CommandKind
import j3.actions.Evidence
import j3.actions.EvidenceRow
import j3.actions.EvidenceState
import j3.agents.AgentDefinitions
import j3.agents.PlanEntry
import j3.agents.ToolStatus
import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.changes.ThreadChanges
import j3.review.ReviewAsk
import j3.review.ReviewFit
import j3.review.ReviewNo
import j3.review.ReviewOf
import j3.review.openReview
import j3.review.reviewerPick
import j3.review.startReview
import j3.sessions.QueueHold
import j3.sessions.QueuedMessage
import j3.threads.BackgroundState
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.threads.WorkFiles
import j3.threads.WorkRead
import j3.threads.WorkReview
import j3.threads.WorkReviewer
import j3.ui.RowAct
import j3.ui.ThreadAgent
import j3.ui.ThreadAgents
import j3.ui.panel.threadPanelState
import j3.ui.right.ChangeScope
import j3.ui.rowMenu
import j3.ui.windows.detailsChangeScope
import j3.usage.ThreadUsage
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Plan 2.2 & 2.3: joined Details model rules (QueueHold.AFTER_ANSWER, Ended cap, waiting subagents, turns without user, reviewer states, thread menu). */
class DetailsJoinedTest {
  private fun thread(
    id: String = "t1",
    state: ThreadState = ThreadState.WORKING,
    autoContinueCount: Int = 0,
    reviewer: j3.threads.ReviewerPick? = null,
    reviewOf: ReviewOf? = null,
  ) = J3Thread(
    id = id, title = "0.1.9: Send now", projectPath = "/repo", agentId = "claude", modelId = "Opus",
    state = state, sessionId = "s1", createdAt = 100L, updatedAt = 500L,
    autoContinueCount = autoContinueCount, reviewer = reviewer, reviewOf = reviewOf,
  )

  @Test
  fun `QueueHold AFTER_ANSWER maps waiting messages to WorkRead AFTER_ANSWER`() {
    val msg = QueuedMessage("q1", "Check narrow width", typed = "Check narrow width", queuedAt = 10_000L)
    val work = threadWork(
      thread(state = ThreadState.WORKING), emptyList(),
      queued = listOf(msg), queueHold = QueueHold.AFTER_ANSWER, takesSteer = true,
    )
    assertEquals(WorkRead.AFTER_ANSWER, work.waiting.single().read)
  }

  @Test
  fun `Ended list is capped so long threads do not list every historical subagent`() {
    val many = (1..40).map { i ->
      TranscriptItem.Background(
        "bg-$i", "task-$i", "tool-$i", "cmd-$i", "",
        startedAt = i * 1_000L, endedAt = i * 1_000L + 500L, state = BackgroundState.FINISHED.word, exit = 0,
      )
    }
    val work = threadWork(thread(state = ThreadState.IDLE), many)
    assertEquals(ENDED_CAP, work.ended.size)
    // Newest items come first.
    assertEquals("bg-40", work.ended.first().key)
  }

  @Test
  fun `subagents waiting for an approval are identified so Details can mark them`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"),
      TranscriptItem.ToolCall("sub-1", "Review code", "other", ToolStatus.RUNNING, startedAt = 1_000L, toolName = "Agent"),
      TranscriptItem.ToolCall("child-1", "Run git status", "execute", ToolStatus.RUNNING, startedAt = 2_000L, parent = "sub-1"),
      TranscriptItem.Permission("perm-1", "child-1", "Allow command?", emptyList(), kind = "execute", resolved = false),
    )
    val waiting = waitingBackgroundKeys(items, live = true)
    assertTrue("sub-1" in waiting, "$waiting")
    assertTrue(waitingBackgroundKeys(items, live = false).isEmpty())
  }

  @Test
  fun `turns without user line appears from the 8th turn onward and is hidden below 8`() {
    assertNull(turnsWithoutUserNote(0))
    assertNull(turnsWithoutUserNote(7))
    assertEquals("8 of 10 turns without you", turnsWithoutUserNote(8))
    assertEquals("9 of 10 turns without you", turnsWithoutUserNote(9))
    assertEquals("10 of 10 turns without you", turnsWithoutUserNote(10))
  }

  @Test
  fun `check carries exact tool key and endedAt and omits unknown age instead of matching unrelated commands`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "test"),
      TranscriptItem.ToolCall("c1", "Run tests", "execute", ToolStatus.DONE, startedAt = 10_000L, endedAt = 13_000L, command = "./test", toolName = "Bash"),
      TranscriptItem.ToolCall("c2", "Echo command", "execute", ToolStatus.DONE, startedAt = 90_000L, endedAt = 91_000L, command = "echo ./test", toolName = "Bash"),
    )
    val evidence = listOf(
      EvidenceRow(CommandKind.TEST, Evidence(CommandKind.TEST, "./test", EvidenceState.FAILED, "exit 1", exit = 1, tookMs = 3_000L), turn = 1, toolKey = "c1", endedAt = 13_000L),
    )
    val check = threadWork(thread(state = ThreadState.IDLE), items, evidence = evidence).checks!!
    assertEquals(13_000L, check.at)
    assertEquals("c1", check.key)

    // Unknown endedAt is omitted rather than guessing from thread end or unrelated commands.
    val unknownAge = listOf(
      EvidenceRow(CommandKind.TEST, Evidence(CommandKind.TEST, "./test", EvidenceState.ENDED, "exit 0", exit = 0, tookMs = 3_000L), turn = 1, toolKey = "c1", endedAt = null),
    )
    assertNull(threadWork(thread(state = ThreadState.IDLE), items, evidence = unknownAge).checks!!.at)
  }

  @Test
  fun `detailsChangeScope matches Changes initial scope using SINCE_START when baseCommit is recorded`() {
    val checkoutWithBase = thread().copy(baseCommit = "abc1234", worktreePath = null, baseBranch = null)
    assertEquals(ChangeScope.SINCE_START, detailsChangeScope(checkoutWithBase))

    val worktreeNoCommit = thread().copy(baseCommit = null, worktreePath = "/tmp/wt", baseBranch = "main")
    assertEquals(ChangeScope.BRANCH, detailsChangeScope(worktreeNoCommit))

    val plainNoCommit = thread().copy(baseCommit = null, worktreePath = null, baseBranch = null)
    assertEquals(ChangeScope.UNCOMMITTED, detailsChangeScope(plainNoCommit))
  }

  @Test
  fun `DetailsModel preserves omitted file counts, hides partial line totals, and distinguishes unavailable git read`() {
    val t = thread(state = ThreadState.IDLE).copy(outcome = TurnOutcome.DONE)
    val capped = ThreadChanges(
      files = listOf(FileChange("a.kt", ChangeKind.MODIFIED, added = 10, removed = 2, binary = false, committed = true)),
      problem = null, notListed = 5, uncounted = 0, unnamed = 1,
    )
    val modelCapped = DetailsModel(
      thread = { t }, threads = { listOf(t) }, transcript = { listOf(TranscriptItem.UserMessage("t1-u", "hi")) },
      projects = { listOf("/repo") }, repos = { emptyList() }, changes = { capped },
    )
    val factsCapped = modelCapped.facts(DetailsAsk(threadPanelState(t, null, null), emptyList(), null, null), nowMs = 5_000L)
    assertEquals(7, factsCapped.work.files!!.count)
    assertFalse(factsCapped.work.files.totalsKnown)
    assertEquals(6, factsCapped.changesNotListed)
    assertNull(factsCapped.changesProblem)

    val failed = ThreadChanges(emptyList(), problem = "git failed")
    val modelFailed = DetailsModel(
      thread = { t }, threads = { listOf(t) }, transcript = { listOf(TranscriptItem.UserMessage("t1-u", "hi")) },
      projects = { listOf("/repo") }, repos = { emptyList() }, changes = { failed },
    )
    val factsFailed = modelFailed.facts(DetailsAsk(threadPanelState(t, null, null), emptyList(), null, null), nowMs = 5_000L)
    assertNull(factsFailed.work.files)
    assertEquals("git failed", factsFailed.changesProblem)
  }

  @Test
  fun `Review again starts a new review after an ended one, changing reviewer ignores old reviewer, and running review still reopens`() = withTempHome {
    val store = ThreadStore()
    val main = store.create("/tmp", "claude", null, "Main thread")
    val ask = ReviewAsk(main.id, main.title, ChangeScope.SINCE_START, null, 2, main.workDir)

    val first = startReview(store, ask, AgentDefinitions.codex, "Since start") { _, _ -> }!!
    assertTrue(first.made)
    // Mark first review as ended (IDLE + DONE)
    store.update(first.threadId) { it.copy(state = ThreadState.IDLE, outcome = TurnOutcome.DONE) }

    // Normal openReview for same reviewer finds ended review; restart=true starts a new review!
    assertEquals(first.threadId, openReview(store.list(), main.id, reviewerAgentId = "codex", runningOnly = false)?.id)
    assertNull(openReview(store.list(), main.id, reviewerAgentId = "codex", runningOnly = true))

    val again = startReview(store, ask, AgentDefinitions.codex, "Since start", restart = true) { _, _ -> }!!
    assertTrue(again.made)
    assertNotEquals(first.threadId, again.threadId)

    // While the second review is running (WORKING), restart=true reopens it instead of creating a duplicate.
    store.update(again.threadId) { it.copy(state = ThreadState.WORKING) }
    val reopened = startReview(store, ask, AgentDefinitions.codex, "Since start", restart = true) { _, _ -> }!!
    assertFalse(reopened.made)
    assertEquals(again.threadId, reopened.threadId)

    // Choosing a different reviewer (claude) starts its own review instead of opening codex's review.
    val other = startReview(store, ask, AgentDefinitions.claude, "Since start", restart = false) { _, _ -> }!!
    assertTrue(other.made)
    assertNotEquals(again.threadId, other.threadId)
  }

  @Test
  fun `DetailsModel derives limit state from outcome and limitedUntil even when problem is null`() {
    val resetSec = 1_700_000_000L
    val t = thread(state = ThreadState.IDLE).copy(outcome = TurnOutcome.LIMITED, problem = null, limitedUntil = resetSec, continueAt = resetSec)
    val model = DetailsModel(
      thread = { t }, threads = { listOf(t) }, transcript = { listOf(TranscriptItem.UserMessage("t1-u", "hi")) },
      projects = { listOf("/repo") }, repos = { emptyList() },
    )
    val facts = model.facts(DetailsAsk(threadPanelState(t, null, null), emptyList(), null, null), nowMs = (resetSec - 3600L) * 1000L)
    assertNotNull(facts.limitNote)
    assertNotNull(facts.limitResetAt)
    assertTrue(facts.limitScheduled)
    assertNull(facts.failedProblem)
    assertEquals(TurnOutcome.LIMITED, facts.outcome)
  }

  @Test
  fun `needsYou preserves full multiline and long command in fullCode`() {
    val longCmd = "git status &&\n" + "echo " + "a".repeat(150) + "\ngit diff"
    val t = thread(state = ThreadState.WAITING)
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "run"),
      TranscriptItem.ToolCall("c1", "Run command", "execute", ToolStatus.RUNNING, command = longCmd),
      TranscriptItem.Permission("p1", "c1", "Run command", emptyList(), kind = "execute", command = longCmd, resolved = false),
    )
    val card = needsYou(t, items, nowMs = 5_000L)!!
    assertEquals(longCmd, card.fullCode)
    assertTrue(card.code!!.length <= 121)
  }

  @Test
  fun `clearedBeforeTurn excludes older earlier tasks while keeping unfinished tasks from later turns`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "turn 1"),
      TranscriptItem.Plan("p1", listOf(PlanEntry("Old task", false))),
      TranscriptItem.UserMessage("t2-u", "turn 2"),
      TranscriptItem.Plan("p2", listOf(PlanEntry("Newer unfinished", false))),
      TranscriptItem.UserMessage("t3-u", "turn 3"),
      TranscriptItem.Plan("p3", listOf(PlanEntry("Current step", false, running = true)), at = 9_000L),
    )
    // Clear after turn 1 -> turn 1's old task is excluded, turn 2's newer task remains!
    val work = threadWork(thread(state = ThreadState.WORKING), items, clearedBeforeTurn = 1)
    assertEquals(listOf("Newer unfinished"), work.tasks!!.leftOpen.map { it.text })
    assertEquals(9_000L, work.tasks.now.single().since)
  }

  @Test
  fun `completed turn keeps turnDurationMs in activityHeader and multi-agent usage keeps This turn`() {
    val t = thread(state = ThreadState.IDLE).copy(outcome = TurnOutcome.DONE, turnDurationMs = 125_000L)
    val header = activityHeader(t, turns = 4, started = true, nowMs = 500_000L)
    assertTrue("turn 4" in header.turn && "2m" in header.turn, header.turn)

    val multi = ThreadAgents(
      now = ThreadAgent("claude", "Claude", "turns 2–3", 2, mapOf("USD" to 0.50)),
      since = 2,
      before = listOf(ThreadAgent("codex", "Codex", "turn 1", 1, mapOf("USD" to 0.25))),
    )
    val u = usage(ThreadUsage(used = 80_000L, size = 200_000L, turnTokens = 15_000L), nowSeconds = 100L, command = null, turns = 3, agents = multi)!!
    assertEquals("15k", u.grid.first { it.name == "This turn" }.value)
    assertTrue("15k this turn" in u.summary, u.summary)
  }

  @Test
  fun `reviewer row action wording matches J3 across all states including no changes and cannot review`() {
    val chosenWithFiles = reviewerRightAction(WorkReviewer(WorkReview.CHOSEN, "codex"), hasChanges = true, signIn = false)
    assertEquals("Review now", chosenWithFiles.label)
    assertTrue(chosenWithFiles.clickable)

    val chosenNoFiles = reviewerRightAction(WorkReviewer(WorkReview.CHOSEN, "codex"), hasChanges = false, signIn = false)
    assertEquals("no changes yet", chosenNoFiles.label)
    assertFalse(chosenNoFiles.clickable)

    val runs = reviewerRightAction(WorkReviewer(WorkReview.RUNS, "codex", since = 1_000L), hasChanges = true, signIn = false)
    assertEquals("Reviewing", runs.label)
    assertTrue(runs.stopIcon)

    val endedCount = reviewerRightAction(WorkReviewer(WorkReview.ENDED, "codex", findings = 3), hasChanges = true, signIn = false)
    assertEquals("3 findings", endedCount.label)
    assertTrue(endedCount.againIcon)

    val endedNoList = reviewerRightAction(WorkReviewer(WorkReview.ENDED, "codex", findings = null), hasChanges = true, signIn = false)
    assertEquals("Show", endedNoList.label)
    assertTrue(endedNoList.againIcon)

    val signIn = reviewerRightAction(WorkReviewer(WorkReview.CANNOT, "codex", reason = "Codex is not signed in."), hasChanges = true, signIn = true)
    assertEquals("Sign in", signIn.label)

    val otherReason = reviewerRightAction(WorkReviewer(WorkReview.CANNOT, "codex", reason = "Codex is too old."), hasChanges = true, signIn = false)
    assertEquals("Choose another", otherReason.label)
  }

  @Test
  fun `thread row menu includes Reviewer for normal threads and omits it for review threads`() {
    val normal = rowMenu(thread(), unread = false, scratch = false)
    assertTrue(normal.any { it.act == RowAct.REVIEWER && it.text == "Reviewer…" && it.opens })

    val review = rowMenu(thread(reviewOf = ReviewOf("t0", "Main", "Branch")), unread = false, scratch = false)
    assertFalse(review.any { it.act == RowAct.REVIEWER })
  }

  @Test
  fun `picker hint no longer sends the user to Changes`() {
    val hint = j3.review.reviewerWord("pick.hint")
    assertFalse("Changes" in hint, hint)
    assertEquals("It only reads, in a session of its own.", hint)
  }
}
