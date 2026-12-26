package j3.ui.details

import j3.actions.CommandKind
import j3.actions.Evidence
import j3.actions.EvidenceRow
import j3.actions.EvidenceState
import j3.agents.AgentDefinitions
import j3.agents.PlanEntry
import j3.agents.ToolStatus
import j3.review.ReviewFit
import j3.review.ReviewNo
import j3.review.ReviewOf
import j3.review.reviewerPick
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveProvider
import j3.sessions.LiveState
import j3.sessions.LiveWorkState
import j3.sessions.Owner
import j3.sessions.QueueHold
import j3.sessions.QueuedMessage
import j3.talk.ThreadFacts
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.J3Thread
import j3.threads.RunRecord
import j3.threads.Talked
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.threads.WaitingMessage
import j3.threads.WorkBackground
import j3.threads.WorkCheck
import j3.threads.WorkFiles
import j3.threads.WorkMessage
import j3.threads.WorkRead
import j3.threads.WorkReview
import j3.threads.WorkReviewer
import j3.threads.WorkStep
import j3.threads.WorkTask
import j3.threads.WorkTasks
import j3.threads.WorkThread
import j3.ui.panel.threadPanelState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Plan 2.1: [ThreadWork] filled from what exists today, with no visible change. */
class ThreadWorkModelTest {
  private val owner = Owner(1, "s-1")

  private fun thread(
    id: String = "t1",
    state: ThreadState = ThreadState.WORKING,
    agentId: String = "claude",
    outcome: TurnOutcome? = null,
    talked: List<Talked> = emptyList(),
    reviewer: j3.threads.ReviewerPick? = null,
    reviewOf: ReviewOf? = null,
    turnStartedAt: Long? = 1_000L,
    turnFinishedAt: Long? = null,
  ) = J3Thread(
    id = id, title = "Fix Send now", projectPath = "/repo", agentId = agentId, modelId = null,
    state = state, sessionId = "s-1", createdAt = 100L, updatedAt = 500L,
    outcome = outcome, turnStartedAt = turnStartedAt, turnFinishedAt = turnFinishedAt,
    talked = talked, reviewer = reviewer, reviewOf = reviewOf,
  )

  @Test
  fun `step prefers a running command, falls back to another running tool call, and is null when idle`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "run tests"),
      TranscriptItem.ToolCall("c1", "Editing ThreadSession.kt", "edit", ToolStatus.RUNNING, startedAt = 2_000L, toolName = "Edit"),
      TranscriptItem.ToolCall("c2", "Run tests", "execute", ToolStatus.RUNNING, startedAt = 3_000L, command = "./bazel.cmd test", toolName = "Bash"),
    )
    val cmdStep = threadWork(thread(state = ThreadState.WORKING), items).step
    assertEquals(WorkStep("c2", "./bazel.cmd test", command = true, since = 3_000L), cmdStep)

    val nonShellItems = listOf(
      TranscriptItem.UserMessage("t1-u", "edit file"),
      TranscriptItem.ToolCall("c1", "Editing ThreadSession.kt", "edit", ToolStatus.RUNNING, startedAt = 2_000L, toolName = "Edit"),
    )
    val editStep = threadWork(thread(state = ThreadState.WORKING), nonShellItems).step
    assertEquals(WorkStep("c1", "Editing ThreadSession.kt", command = false, since = 2_000L), editStep)

    assertNull(threadWork(thread(state = ThreadState.IDLE, outcome = TurnOutcome.DONE), items).step)
  }

  @Test
  fun `tasks preserve explicit running state and never guess a pending task as running`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "turn 1"),
      TranscriptItem.Plan("p1", listOf(PlanEntry("Investigate bug", true), PlanEntry("Update release notes", false))),
      TranscriptItem.UserMessage("t2-u", "turn 2"),
      TranscriptItem.Plan("p2", listOf(PlanEntry("Write test", false), PlanEntry("Fix race", false, running = true), PlanEntry("Verify suite", false))),
    )
    val tasks = threadWork(thread(state = ThreadState.WORKING), items).tasks
    assertEquals(
      WorkTasks(
        now = listOf(
          WorkTask("Write test", done = false, running = false),
          WorkTask("Fix race", done = false, running = true),
          WorkTask("Verify suite", done = false, running = false),
        ),
        leftOpen = listOf(WorkTask("Update release notes", done = false, running = false)),
      ),
      tasks,
    )

    // When all steps are pending, none is marked running.
    val allPending = listOf(
      TranscriptItem.UserMessage("t1-u", "turn 1"),
      TranscriptItem.Plan("p1", listOf(PlanEntry("Step A", false), PlanEntry("Step B", false))),
    )
    assertTrue(threadWork(thread(state = ThreadState.WORKING), allPending).tasks!!.now.none { it.running })

    // When idle, no task is marked running, while earlier open tasks stay visible.
    val idleTasks = threadWork(thread(state = ThreadState.IDLE, outcome = TurnOutcome.DONE), items).tasks
    assertEquals(false, idleTasks!!.now[1].running)
    assertEquals(listOf(WorkTask("Update release notes", done = false, running = false)), idleTasks.leftOpen)
  }

  @Test
  fun `background and ended combine live session entries, run records and transcript items without duplicates`() {
    val live = LiveWorkState(
      entries = listOf(
        LiveEntry("live-cmd", "task-1", LiveKind.COMMAND, LiveProvider.CLAUDE, owner, "bazel test", "./bazel.cmd test", 1_000L, state = LiveState.RUNNING, toolKey = "c-bg"),
        LiveEntry("live-sub", "task-2", LiveKind.SUBAGENT, LiveProvider.CLAUDE, owner, "Code Reviewer", "", 2_000L, state = LiveState.ENDED, endedAt = 5_000L, toolKey = "sub-1"),
      ),
    )
    val runs = listOf(
      RunRecord("r1", "pytest -q", "/repo", "Run pytest", startedAt = 3_000L),
      RunRecord("r2", "make build", "/repo", "Build", startedAt = 1_500L, endedAt = 4_000L, exitCode = null),
    )
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "work"),
      // Already represented by live-cmd via toolKey = c-bg: must not duplicate.
      TranscriptItem.Background("bg-dup", "task-1", "c-bg", "bazel test", "", startedAt = 1_000L, state = BackgroundState.RUNNING.word),
      // Historical transcript entry not in live state.
      TranscriptItem.Background("bg-old", "task-3", "c-old", "npm test", "", startedAt = 500L, endedAt = 900L, state = BackgroundState.FAILED.word, exit = 1),
    )
    val work = threadWork(thread(state = ThreadState.WORKING), items, live = live, runs = runs)
    assertEquals(
      listOf(
        WorkBackground("live-cmd", BackgroundKind.COMMAND, "bazel test", "./bazel.cmd test", 1_000L, BackgroundState.RUNNING),
        WorkBackground("run:r1", BackgroundKind.COMMAND, "Run pytest", "pytest -q", 3_000L, BackgroundState.RUNNING, run = "r1"),
      ),
      work.background,
    )
    assertEquals(
      listOf(
        WorkBackground("live-sub", BackgroundKind.SUBAGENT, "Code Reviewer", null, 2_000L, BackgroundState.FINISHED, endedAt = 5_000L),
        WorkBackground("run:r2", BackgroundKind.COMMAND, "Build", "make build", 1_500L, BackgroundState.GONE, endedAt = 4_000L, exitCode = null, run = "r2"),
        WorkBackground("bg-old", BackgroundKind.COMMAND, "npm test", "npm test", 500L, BackgroundState.FAILED, endedAt = 900L, exitCode = 1),
      ),
      work.ended,
    )
  }

  @Test
  fun `waiting messages carry sender, first line, time and read rule across queue and waiting file`() {
    val queued = listOf(
      QueuedMessage("q1", "First line\nSecond line", typed = "First line\nSecond line", queuedAt = 10_000L),
      QueuedMessage("q2", "Body", from = ThreadFacts("other", "working to 0.2.0", "claude", "/repo", ThreadState.IDLE, null, false), queuedAt = 12_000L),
    )
    val fileMsgs = listOf(
      WaitingMessage("q2", "Body", "other", "working to 0.2.0", "claude", "/repo", queuedAt = 12_000L),
      WaitingMessage("q3", "From file\nmore", "third", "line 3", "codex", "/repo", queuedAt = 14_000L),
    )
    val steers = threadWork(thread(state = ThreadState.WORKING), emptyList(), queued = queued, waitingFiles = fileMsgs, takesSteer = true)
    assertEquals(
      listOf(
        WorkMessage("q1", null, null, "First line", 10_000L, WorkRead.AFTER_TURN),
        WorkMessage("q2", "working to 0.2.0", "claude", "Body", 12_000L, WorkRead.AFTER_STEP),
        WorkMessage("q3", "line 3", "codex", "From file", 14_000L, WorkRead.AFTER_STEP),
      ),
      steers.waiting,
    )

    val afterTurn = threadWork(thread(state = ThreadState.WORKING), emptyList(), queued = listOf(queued.first()), takesSteer = false)
    assertEquals(WorkRead.AFTER_TURN, afterTurn.waiting.single().read)

    val afterAnswer = threadWork(thread(state = ThreadState.WAITING), emptyList(), queued = listOf(queued.first()), takesSteer = true)
    assertEquals(WorkRead.AFTER_ANSWER, afterAnswer.waiting.single().read)

    val held = threadWork(thread(state = ThreadState.IDLE), emptyList(), queued = listOf(queued.first()), queueHold = QueueHold.STOPPED)
    assertEquals(WorkRead.HELD, held.waiting.single().read)
  }

  @Test
  fun `checks, files, related threads and reviewer states fill ThreadWork`() {
    val evidence = listOf(
      EvidenceRow(CommandKind.BUILD, Evidence(CommandKind.BUILD, "./build", EvidenceState.ENDED, "exit 0", exit = 0, tookMs = 1_000L), turn = 1),
      EvidenceRow(CommandKind.TEST, Evidence(CommandKind.TEST, "./test", EvidenceState.FAILED, "1 failing", passing = 9, failing = 1, exit = 1, tookMs = 2_000L), turn = 2),
    )
    val pick = reviewerPick(AgentDefinitions.codex)
    val talked = listOf(Talked("coord", "old title", sent = 2, received = 1))

    // NONE
    assertEquals(WorkReviewer(WorkReview.NONE), threadWork(thread(), emptyList()).reviewer)

    // Review thread itself -> null reviewer
    val revSelf = thread(id = "r-self", reviewOf = ReviewOf("t1", "Fix", "Branch"))
    assertNull(threadWork(revSelf, emptyList()).reviewer)

    // CHOSEN + checks + files + threads
    val chosen = threadWork(
      thread(talked = talked, reviewer = pick), emptyList(), evidence = evidence,
      files = WorkFiles(6, 142, 38), reviewerFit = ReviewFit.Can(AgentDefinitions.codex, pick.agent),
      threadTitle = { if (it == "coord") "working to 0.2.0" else null },
    )
    assertEquals(WorkCheck("Test", passed = false, exitCode = 1, at = null), chosen.checks)
    assertEquals(WorkFiles(6, 142, 38), chosen.files)
    assertEquals(listOf(WorkThread("coord", "working to 0.2.0", sent = 2, received = 1)), chosen.threads)
    assertEquals(WorkReviewer(WorkReview.CHOSEN, agentId = "codex"), chosen.reviewer)

    // CANNOT
    val cannot = threadWork(thread(reviewer = pick), emptyList(), reviewerFit = ReviewFit.No(ReviewNo.SIGNED_OUT, "Codex is signed out"))
    assertEquals(WorkReviewer(WorkReview.CANNOT, agentId = "codex", reason = "Codex is signed out"), cannot.reviewer)

    // RUNS
    val runningRev = thread(id = "rev1", state = ThreadState.WORKING, agentId = "codex", reviewOf = ReviewOf("t1", "Fix", "Branch"), turnStartedAt = 9_000L)
    val runs = threadWork(thread(reviewer = pick), emptyList(), reviewerFit = ReviewFit.Can(AgentDefinitions.codex, pick.agent), reviews = listOf(runningRev))
    assertEquals(WorkReviewer(WorkReview.RUNS, agentId = "codex", since = 9_000L), runs.reviewer)

    // ENDED with findings count
    val doneRev = thread(id = "rev2", state = ThreadState.IDLE, agentId = "codex", outcome = TurnOutcome.DONE, reviewOf = ReviewOf("t1", "Fix", "Branch"), turnFinishedAt = 15_000L)
    val reviewItems = listOf(
      TranscriptItem.UserMessage("t1-u", "Review", seconds = 5),
      TranscriptItem.AgentMessage("t1-a", "## Findings\n- Missing lock\n- Typo"),
    )
    val ended = threadWork(
      thread(reviewer = pick), emptyList(), reviewerFit = ReviewFit.Can(AgentDefinitions.codex, pick.agent),
      reviews = listOf(doneRev), findings = { if (it.id == "rev2") reviewFindings(reviewItems) else null },
    )
    assertEquals(WorkReviewer(WorkReview.ENDED, agentId = "codex", since = 15_000L, findings = 2), ended.reviewer)
  }

  @Test
  fun `DetailsModel populates DetailsFacts work with no change to existing blocks`() {
    val t = thread(state = ThreadState.WORKING)
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "work"),
      TranscriptItem.Plan("p1", listOf(PlanEntry("Step 1", true), PlanEntry("Step 2", false))),
      TranscriptItem.ToolCall("c1", "Run tests", "execute", ToolStatus.RUNNING, startedAt = 2_000L, command = "./bazel.cmd test", toolName = "Bash"),
    )
    val model = DetailsModel(
      thread = { if (it == t.id) t else null },
      threads = { listOf(t) },
      transcript = { if (it == t.id) items else emptyList() },
      projects = { listOf("/repo") },
      repos = { emptyList() },
    )
    val facts = model.facts(DetailsAsk(threadPanelState(t, null, null), emptyList(), null, null), nowMs = 5_000L)
    assertEquals(WorkStep("c1", "./bazel.cmd test", command = true, since = 2_000L), facts.work.step)
    assertEquals(2, facts.work.tasks!!.now.size)
    assertEquals(WorkReviewer(WorkReview.NONE), facts.work.reviewer)
  }

  @Test
  fun `a task that a later list finished is not left open`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "turn 1"),
      TranscriptItem.Plan("p1", listOf(PlanEntry("Fix race", false), PlanEntry("Write notes", false))),
      TranscriptItem.UserMessage("t2-u", "turn 2"),
      TranscriptItem.Plan("p2", listOf(PlanEntry("Fix race", true))),
      TranscriptItem.UserMessage("t3-u", "turn 3"),
      TranscriptItem.Plan("p3", listOf(PlanEntry("Run suite", false))),
    )
    assertEquals(listOf("Write notes"), threadWork(thread(), items).tasks!!.leftOpen.map { it.text })
  }

  @Test
  fun `a turn without a list of its own runs no task of an earlier one`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "turn 1"),
      TranscriptItem.Plan("p1", listOf(PlanEntry("Write test", true), PlanEntry("Fix race", false))),
      TranscriptItem.UserMessage("t2-u", "turn 2"),
    )
    assertEquals(WorkTasks(now = emptyList(), leftOpen = listOf(WorkTask("Fix race", done = false))), threadWork(thread(), items).tasks)
    val allDone = listOf(items[0], TranscriptItem.Plan("p1", listOf(PlanEntry("Write test", true))), items[2])
    assertNull(threadWork(thread(), allDone).tasks)
  }

  @Test
  fun `each child that Codex started in one call has its row`() {
    fun child(id: String) = TranscriptItem.Background("bg-codex-$id:t1-c", id, "t1-c", "Child $id", "", startedAt = 1_000L, kind = BackgroundKind.SUBAGENT.word, codex = true)
    val work = threadWork(thread(agentId = "codex"), listOf(TranscriptItem.UserMessage("t1-u", "work"), child("a"), child("b")))
    assertEquals(listOf("Child a", "Child b"), work.background.map { it.label })
  }

  @Test
  fun `a check that was stopped did not fail, and the newest that ended counts`() {
    fun row(kind: CommandKind, state: EvidenceState, turn: Int) = EvidenceRow(kind, Evidence(kind, "./x", state, "", tookMs = 1L), turn)
    assertNull(threadWork(thread(), emptyList(), evidence = listOf(row(CommandKind.TEST, EvidenceState.STOPPED, 3))).checks)
    val both = listOf(row(CommandKind.BUILD, EvidenceState.ENDED, 2), row(CommandKind.TEST, EvidenceState.FAILED, 2))
    assertEquals(false, threadWork(thread(), emptyList(), evidence = both).checks!!.passed)
  }

  @Test
  fun `a review that runs is shown also when its agent could not start a new one`() {
    val pick = reviewerPick(AgentDefinitions.codex)
    val review = thread(id = "rev", state = ThreadState.WORKING, agentId = "codex", reviewOf = ReviewOf("t1", "Fix", "Branch"), turnStartedAt = 9_000L)
    val work = threadWork(thread(reviewer = pick), emptyList(), reviewerFit = ReviewFit.No(ReviewNo.SIGNED_OUT, "Codex is signed out"), reviews = listOf(review))
    assertEquals(WorkReview.RUNS, work.reviewer!!.state)
  }

  @Test
  fun `the conversation of an ended review is read once, until it changes`() {
    val pick = reviewerPick(AgentDefinitions.codex)
    val t = thread(reviewer = pick)
    var review = thread(id = "rev", state = ThreadState.IDLE, agentId = "codex", outcome = TurnOutcome.DONE, reviewOf = ReviewOf("t1", "Fix", "Branch"), turnFinishedAt = 15_000L)
    val said = listOf(TranscriptItem.UserMessage("t1-u", "Review", seconds = 5), TranscriptItem.AgentMessage("t1-a", "## Findings\n- Missing lock\n- Typo"))
    var reads = 0
    val model = DetailsModel(
      thread = { id -> listOf(t, review).firstOrNull { it.id == id } }, threads = { listOf(t, review) },
      transcript = { id -> if (id == "rev") { reads++; said } else emptyList() }, projects = { listOf("/repo") }, repos = { emptyList() },
    )
    val ask = DetailsAsk(threadPanelState(t, null, null), emptyList(), null, null)
    repeat(3) { assertEquals(2, model.facts(ask, nowMs = 20_000L).work.reviewer!!.findings) }
    assertEquals(1, reads)
    review = review.copy(updatedAt = 900L, turnFinishedAt = 30_000L)
    model.facts(ask, nowMs = 31_000L)
    assertEquals(2, reads)
  }
}
