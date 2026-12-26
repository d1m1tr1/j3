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
import kotlinx.coroutines.async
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
  fun `check carries exact tool key and endedAt via real evidenceRows and omits unknown age instead of matching unrelated commands`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "test"),
      TranscriptItem.ToolCall("c1", "Run tests", "execute", ToolStatus.DONE, output = "FAIL", startedAt = 10_000L, endedAt = 13_000L, command = "./test", exitCode = 1, toolName = "Bash"),
      TranscriptItem.ToolCall("c2", "Echo command", "execute", ToolStatus.DONE, output = "./test", startedAt = 90_000L, endedAt = 91_000L, command = "echo ./test", exitCode = 0, toolName = "Bash"),
    )
    val scripts = listOf(j3.actions.ProjectScript("Test", "./test", kind = CommandKind.TEST))
    val evidence = j3.ui.chat.evidenceRows(items, scripts, nowMs = 100_000L, live = false)
    val check = threadWork(thread(state = ThreadState.IDLE), items, evidence = evidence).checks!!
    assertEquals(13_000L, check.at)
    assertEquals("c1", check.key)
    assertFalse(check.passed)

    // Unknown endedAt is omitted rather than guessing from thread end or unrelated commands.
    val unknownAgeItems = listOf(
      TranscriptItem.UserMessage("t1-u", "test"),
      TranscriptItem.ToolCall("c1", "Run tests", "execute", ToolStatus.DONE, output = "ok", startedAt = 10_000L, endedAt = null, command = "./test", exitCode = 0, toolName = "Bash"),
    )
    val unknownAge = j3.ui.chat.evidenceRows(unknownAgeItems, scripts, nowMs = 100_000L, live = false)
    assertNull(threadWork(thread(state = ThreadState.IDLE), unknownAgeItems, evidence = unknownAge).checks!!.at)
  }

  @Test
  fun `detailsChangeScope starts with SINCE_START in every thread matching Changes`() {
    val checkoutWithBase = thread().copy(baseCommit = "abc1234", worktreePath = null, baseBranch = null)
    assertEquals(ChangeScope.SINCE_START, detailsChangeScope(checkoutWithBase))

    val worktreeNoCommit = thread().copy(baseCommit = null, worktreePath = "/tmp/wt", baseBranch = "main")
    assertEquals(ChangeScope.SINCE_START, detailsChangeScope(worktreeNoCommit))

    val plainNoCommit = thread().copy(baseCommit = null, worktreePath = null, baseBranch = null)
    assertEquals(ChangeScope.SINCE_START, detailsChangeScope(plainNoCommit))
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
  fun `A4 and A10 - concurrent Review again submits one prompt, no dead button without changes, and failed or stopped reviews restart`() = withTempHome {
    val store = ThreadStore()
    val main = store.create("/tmp", "claude", null, "Main thread")
    val ask = ReviewAsk(main.id, main.title, ChangeScope.SINCE_START, null, 2, main.workDir)

    // A4: hold the first submission inside send() while issuing a second restart -> must reuse the first review and submit only ONE prompt!
    val inSend = java.util.concurrent.CountDownLatch(1)
    val releaseSend = java.util.concurrent.CountDownLatch(1)
    val promptsSent = java.util.concurrent.atomic.AtomicInteger(0)
    var firstResult: j3.review.ReviewStarted? = null
    val t1 = Thread {
      firstResult = startReview(store, ask, AgentDefinitions.codex, "Since start", restart = true) { _, _ ->
        promptsSent.incrementAndGet()
        inSend.countDown()
        releaseSend.await(3, java.util.concurrent.TimeUnit.SECONDS)
      }
    }
    t1.start()
    assertTrue(inSend.await(3, java.util.concurrent.TimeUnit.SECONDS))
    // Second press while first review is still IDLE awaiting its first prompt!
    val secondResult = startReview(store, ask, AgentDefinitions.codex, "Since start", restart = true) { _, _ ->
      promptsSent.incrementAndGet()
    }!!
    releaseSend.countDown()
    t1.join(3_000)
    assertTrue(firstResult!!.made)
    assertFalse(secondResult.made, "second press while first submission is held must reuse first review")
    assertEquals(firstResult!!.threadId, secondResult.threadId)
    assertEquals(1, promptsSent.get(), "two presses of Review again must submit only one prompt")

    // Mark first review as ended (IDLE + DONE) -> restart=true starts a new review; runningOnly=false still finds ended DONE review.
    store.update(firstResult!!.threadId) { it.copy(state = ThreadState.IDLE, outcome = TurnOutcome.DONE) }
    assertEquals(firstResult!!.threadId, openReview(store.list(), main.id, reviewerAgentId = "codex", runningOnly = false)?.id)
    assertNull(openReview(store.list(), main.id, reviewerAgentId = "codex", runningOnly = true))

    // A10: failed or stopped review must NOT block starting a fresh review even when restart=false!
    store.update(firstResult!!.threadId) { it.copy(state = ThreadState.IDLE, outcome = TurnOutcome.FAILED) }
    assertNull(openReview(store.list(), main.id, reviewerAgentId = "codex", runningOnly = false), "failed review must be restartable")
    val afterFailed = startReview(store, ask, AgentDefinitions.codex, "Since start", restart = false) { _, _ -> }!!
    assertTrue(afterFailed.made)
    assertNotEquals(firstResult!!.threadId, afterFailed.threadId)

    store.update(afterFailed.threadId) { it.copy(state = ThreadState.IDLE, outcome = TurnOutcome.STOPPED) }
    assertNull(openReview(store.list(), main.id, reviewerAgentId = "codex", runningOnly = false), "stopped review must be restartable")

    // A10: Review again button is hidden/disabled when there are no changes!
    val endedNoChanges = reviewerRightAction(WorkReviewer(WorkReview.ENDED, "codex", findings = 2), hasChanges = false, signIn = false)
    assertFalse(endedNoChanges.againIcon, "Review again must not appear as a dead button when hasChanges=false")
    val endedWithChanges = reviewerRightAction(WorkReviewer(WorkReview.ENDED, "codex", findings = 2), hasChanges = true, signIn = false)
    assertTrue(endedWithChanges.againIcon)

    // Choosing a different reviewer (claude) starts its own review instead of opening codex's review.
    val other = startReview(store, ask, AgentDefinitions.claude, "Since start", restart = false) { _, _ -> }!!
    assertTrue(other.made)
    assertNotEquals(afterFailed.threadId, other.threadId)
  }

  @Test
  fun `A13 - DetailsModel derives active limit state and clears it once limitedUntil passes`() {
    val resetSec = 1_700_000_000L
    val t = thread(state = ThreadState.IDLE).copy(outcome = TurnOutcome.LIMITED, problem = null, limitedUntil = resetSec, continueAt = resetSec)
    val model = DetailsModel(
      thread = { t }, threads = { listOf(t) }, transcript = { listOf(TranscriptItem.UserMessage("t1-u", "hi")) },
      projects = { listOf("/repo") }, repos = { emptyList() },
    )
    val active = model.facts(DetailsAsk(threadPanelState(t, null, null), emptyList(), null, null), nowMs = (resetSec - 3600L) * 1000L)
    assertNotNull(active.limitNote)
    assertNotNull(active.limitResetAt)
    assertTrue(active.limitScheduled)
    assertNull(active.failedProblem)

    // After resetSec passes, the limit is no longer active!
    val expired = model.facts(DetailsAsk(threadPanelState(t, null, null), emptyList(), null, null), nowMs = (resetSec + 60L) * 1000L)
    assertNull(expired.limitNote, "expired limit must clear limitNote")
    assertNull(expired.limitResetAt, "expired limit must clear limitResetAt")
    assertFalse(expired.limitScheduled, "expired limit must clear limitScheduled")
  }

  @Test
  fun `A5 and A14 - keeps newest 50 earlier tasks, clears by actual transcript turn number after rewind, and preserves task and reply start times`() {
    // A5a: 55 earlier unfinished tasks -> keeps the NEWEST 50 (tasks 6..55), not oldest 1..50!
    val manyItems = ArrayList<TranscriptItem>()
    for (n in 1..55) {
      manyItems += TranscriptItem.UserMessage("t$n-u", "turn $n")
      manyItems += TranscriptItem.Plan("t$n-plan", listOf(PlanEntry("Task $n", done = false)))
    }
    manyItems += TranscriptItem.UserMessage("t56-u", "turn 56")
    val capped = threadWork(thread(state = ThreadState.WORKING), manyItems).tasks!!
    assertEquals(EARLIER_TASKS_CAP, capped.leftOpen.size)
    assertEquals("Task 6", capped.leftOpen.first().text, "must keep newest 50 tasks, not oldest")
    assertEquals("Task 55", capped.leftOpen.last().text)

    // A5b + Mend 6: after rewind (turns 2..4 cut away, leaving t1-u, t5-u, t6-u), compute Clear cutoff via maxEarlierTaskTurn
    // over the transcript when Clear is pressed (at turn 6 start), then confirm turn 6's later unfinished task stays visible!
    val atClear = listOf(
      TranscriptItem.UserMessage("t1-u", "turn 1"),
      TranscriptItem.Plan("t1-plan", listOf(PlanEntry("Before rewind", done = false))),
      TranscriptItem.UserMessage("t5-u", "turn 5"),
      TranscriptItem.Plan("t5-plan", listOf(PlanEntry("At cutoff", done = false))),
      TranscriptItem.UserMessage("t6-u", "turn 6"),
    )
    val cutoff = maxEarlierTaskTurn(atClear)
    assertEquals(5, cutoff)
    val postRewind = atClear + listOf(
      TranscriptItem.Plan("t6-plan", listOf(PlanEntry("After rewind", done = false))),
      TranscriptItem.UserMessage("t7-u", "turn 7"),
    )
    val clearedAfterRewind = threadWork(thread(state = ThreadState.WORKING), postRewind, clearedBeforeTurn = cutoff).tasks!!
    assertEquals(listOf("After rewind"), clearedAfterRewind.leftOpen.map { it.text })

    // A14: continuous running task keeps its original start time across plan republishes,
    // and replySince comes from the first AgentMessage chunk, NOT turnStartedAt!
    var clock = 10_000L
    val reducer = j3.threads.TranscriptReducer(1) { clock }
    val p1 = reducer.apply(j3.agents.AgentEvent.PlanUpdated(listOf(PlanEntry("Index files", done = false, running = true)))) as TranscriptItem.Plan
    clock = 25_000L
    val p2 = reducer.apply(
      j3.agents.AgentEvent.PlanUpdated(listOf(PlanEntry("Index files", done = false, running = true), PlanEntry("Write tests", done = false))),
    ) as TranscriptItem.Plan
    clock = 605_000L
    val msg1 = reducer.apply(j3.agents.AgentEvent.MessageChunk("Writing ")) as TranscriptItem.AgentMessage
    clock = 610_000L
    val msg2 = reducer.apply(j3.agents.AgentEvent.MessageChunk("the reply.")) as TranscriptItem.AgentMessage

    val t = thread(state = ThreadState.WORKING).copy(turnStartedAt = 1_000L)
    val workWithReply = threadWork(t, listOf(TranscriptItem.UserMessage("t1-u", "go"), p2, msg2))
    assertEquals(10_000L, workWithReply.tasks!!.now.first().since, "continuous running task must preserve original start across plan republishes")
    assertEquals(605_000L, workWithReply.replySince, "replySince must come from first reply chunk, not turnStartedAt")

    // Before any reply chunk arrives, replySince is null (never falls back to turnStartedAt from tool work).
    val workBeforeReply = threadWork(t, listOf(TranscriptItem.UserMessage("t1-u", "go"), p1))
    assertNull(workBeforeReply.replySince, "replySince must be null before reply starts")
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
      TranscriptItem.Plan("p3", listOf(PlanEntry("Current step", false, running = true, startedAt = 9_000L), PlanEntry("Unknown start", false, running = true)), at = 15_000L),
    )
    // Clear after turn 1 -> turn 1's old task is excluded, turn 2's newer task remains!
    val work = threadWork(thread(state = ThreadState.WORKING), items, clearedBeforeTurn = 1)
    assertEquals(listOf("Newer unfinished"), work.tasks!!.leftOpen.map { it.text })
    assertEquals(2, maxEarlierTaskTurn(items))
    assertEquals(9_000L, work.tasks.now[0].since)
    assertNull(work.tasks.now[1].since, "task without recorded startedAt must omit elapsed time rather than using Plan.at")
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
  fun `A12 - DetailsChangesKey distinguishes folder, scope, baseCommit, and baseBranch`() {
    val a = j3.ui.windows.DetailsChangesKey("t1", "/repo/a", ChangeScope.SINCE_START, "abc", "main")
    val diffFolder = a.copy(folder = "/repo/b")
    val diffBase = a.copy(baseCommit = "def")
    val diffBranch = a.copy(baseBranch = "feat")
    val diffScope = a.copy(scope = ChangeScope.UNCOMMITTED)
    assertNotEquals(a, diffFolder)
    assertNotEquals(a, diffBase)
    assertNotEquals(a, diffBranch)
    assertNotEquals(a, diffScope)
  }

  @Test
  fun `Mend 2 and 3 - reusableSinceStart requires matching sinceStartBase, snapshotChangeKey ignores age, and DetailsChangesCache coalesces bursts`() = kotlinx.coroutines.runBlocking {
    // Mend 2: sinceStart read against oldBase MUST NOT be reused once thread.baseCommit advances to newBase!
    val oldChanges = ThreadChanges(listOf(FileChange("old.kt", ChangeKind.MODIFIED, 1, 0, false, false)), null)
    val tNewBase = thread().copy(baseCommit = "new-sha")
    val mismatchedState = threadPanelState(tNewBase, null, null, changes = oldChanges, sinceStartBase = "old-sha")!!
    assertEquals("new-sha", mismatchedState.baseCommit)
    assertNull(
      j3.ui.windows.reusableSinceStart(mismatchedState, tNewBase, ChangeScope.SINCE_START),
      "must not pair sinceStart from old-sha with thread at new-sha",
    )
    val matchingState = threadPanelState(tNewBase, null, null, changes = oldChanges, sinceStartBase = "new-sha")!!
    assertEquals(oldChanges, j3.ui.windows.reusableSinceStart(matchingState, tNewBase, ChangeScope.SINCE_START))

    // Mend 3b: snapshotChangeKey stays equal when snapshot age ticks from "now" to "1m", and changes only on a new snapshot!
    val snapNow = j3.ui.panel.SnapshotsSection(listOf(j3.ui.panel.SnapshotRow(2, "Turn 2", "now", "before turn 2", "now"), j3.ui.panel.SnapshotRow(1, "Start", "1m", "start", "1m")), older = 0)
    val snapLater = j3.ui.panel.SnapshotsSection(listOf(j3.ui.panel.SnapshotRow(2, "Turn 2", "1m", "before turn 2", "1m"), j3.ui.panel.SnapshotRow(1, "Start", "2m", "start", "2m")), older = 0)
    val snapAdded = j3.ui.panel.SnapshotsSection(listOf(j3.ui.panel.SnapshotRow(3, "Turn 3", "now", "before turn 3", "now"), j3.ui.panel.SnapshotRow(2, "Turn 2", "1m", "before turn 2", "1m")), older = 1)
    assertEquals(j3.ui.windows.snapshotChangeKey(snapNow), j3.ui.windows.snapshotChangeKey(snapLater))
    assertNotEquals(j3.ui.windows.snapshotChangeKey(snapNow), j3.ui.windows.snapshotChangeKey(snapAdded))

    // Mend 3a: DetailsChangesCache.readCoalesced drops superseded waiters while one git read is in flight!
    val enteredFirst = java.util.concurrent.CountDownLatch(1)
    val releaseFirst = java.util.concurrent.CountDownLatch(1)
    val calls = java.util.concurrent.atomic.AtomicInteger(0)
    val cache = j3.ui.windows.DetailsChangesCache { _, _ ->
      val n = calls.incrementAndGet()
      if (n == 1) {
        enteredFirst.countDown()
        releaseFirst.await(5, java.util.concurrent.TimeUnit.SECONDS)
      }
      ThreadChanges(emptyList(), null)
    }
    val first = async(kotlinx.coroutines.Dispatchers.Default) { cache.readCoalesced(tNewBase) }
    assertTrue(enteredFirst.await(5, java.util.concurrent.TimeUnit.SECONDS))
    val burst = (1..4).map { async(kotlinx.coroutines.Dispatchers.Default) { cache.readCoalesced(tNewBase) } }
    // Give burst coroutines a moment to register their tickets while first holds the lock.
    kotlinx.coroutines.delay(50)
    releaseFirst.countDown()
    assertNotNull(first.await())
    val burstResults = burst.map { it.await() }
    assertEquals(2, calls.get(), "only the in-flight read and the single latest waiter may run git, never all 5")
    assertEquals(1, burstResults.count { it != null })
  }

  @Test
  fun `picker hint no longer sends the user to Changes`() {
    val hint = j3.review.reviewerWord("pick.hint")
    assertFalse("Changes" in hint, hint)
    assertEquals("It only reads, in a session of its own.", hint)
  }
}
