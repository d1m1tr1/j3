package j3.ui.details

import j3.actions.CommandKind
import j3.actions.Evidence
import j3.actions.EvidenceRow
import j3.actions.EvidenceState
import j3.agents.AgentDefinitions
import j3.agents.ToolStatus
import j3.review.ReviewFit
import j3.review.ReviewNo
import j3.review.ReviewOf
import j3.review.reviewerPick
import j3.sessions.QueueHold
import j3.sessions.QueuedMessage
import j3.threads.BackgroundState
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.threads.WorkFiles
import j3.threads.WorkRead
import j3.threads.WorkReview
import j3.threads.WorkReviewer
import j3.ui.RowAct
import j3.ui.rowMenu
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
  fun `check age is populated from matching tool call timestamp`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "test"),
      TranscriptItem.ToolCall("c1", "Run tests", "execute", ToolStatus.DONE, startedAt = 10_000L, command = "./test", toolName = "Bash"),
    )
    val evidence = listOf(
      EvidenceRow(CommandKind.TEST, Evidence(CommandKind.TEST, "./test", EvidenceState.ENDED, "exit 0", exit = 0, tookMs = 3_000L), turn = 1),
    )
    val check = threadWork(thread(state = ThreadState.IDLE), items, evidence = evidence).checks!!
    assertEquals(13_000L, check.at)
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
