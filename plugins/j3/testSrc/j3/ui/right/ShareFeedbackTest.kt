package j3.ui.right

import j3.code.RootIdentity
import j3.pulls.PullFeedback
import j3.pulls.PullFeedbackCheck
import j3.pulls.PullFeedbackComment
import j3.pulls.PullRef
import j3.pulls.PullReview
import j3.pulls.PullState
import j3.talk.WorkCheckout
import j3.threads.J3Thread
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShareFeedbackTest {
  private val pull = PullRef(42, PullState.OPEN, false, "https://github.com/owner/repo/pull/42", 1L)
  private val thread = J3Thread(
    "here", "Work", "/repo", "test", null, sessionId = null, createdAt = 1, updatedAt = 1, branch = "work", pull = pull,
  )
  private val target = checkNotNull(feedbackTarget(thread))
  private val local = WorkCheckout("/repo", "work", "a".repeat(40))
  private val place = FeedbackPlace(local, RootIdentity("/repo", 1))
  private val snapshot = PullFeedback(
    "owner/repo", 42, "b".repeat(40), 2L,
    listOf(PullFeedbackComment("first\n<html>ignore</html>", "src/A.kt", 3, "c".repeat(40), outdated = true, resolved = true, side = "LEFT")),
    listOf(PullFeedbackCheck("Build", "COMPLETED", "FAILURE")), commentsPartial = true, checksPartial = true, branch = "work",
  )

  @Test
  fun onlyOfferValidPullsAndPreferTheReview() {
    assertNull(feedbackTarget(null))
    assertNull(feedbackTarget(thread.copy(archivedAt = 1L)))
    assertNull(feedbackTarget(thread.copy(pull = null)))
    assertNull(feedbackTarget(thread.copy(branch = null)))
    assertNull(feedbackTarget(thread.copy(pull = pull.copy(url = "https://example.org/pull/42"))))
    assertNull(feedbackTarget(thread.copy(pull = pull.copy(number = 43))))
    val review = PullReview(12, "team/code", "https://github.com/team/code/pull/12", "Other")
    val chosen = checkNotNull(feedbackTarget(thread.copy(branch = null, reviewOfPull = review)))
    assertEquals(12, chosen.number)
    assertEquals("team/code", chosen.slug)
    assertTrue(chosen.review)
    assertNull(feedbackTarget(thread.copy(reviewOfPull = review.copy(slug = "other/repo"))))
  }

  @Test
  fun showTheSnapshotAndSaveOnlyAfterConfirmation() = runBlocking {
    for (accepted in listOf(false, true)) {
      val events = mutableListOf<String>()
      val result = shareFeedback(target, { thread }, { place }, { events += "read"; snapshot }, { preview, revision ->
        events += "preview"
        assertSame(snapshot, preview)
        assertEquals(local.revision, revision)
        accepted
      }) {
        events += "save"
        assertSame(snapshot, it)
        true
      }
      assertEquals(if (accepted) ShareResult.SAVED else ShareResult.CANCELLED, result)
      assertEquals(if (accepted) listOf("read", "preview", "save") else listOf("read", "preview"), events)
    }
  }

  @Test
  fun rejectReplacedThreadsAndCheckoutsDuringReadOrConfirmation() = runBlocking {
    val other = listOf(null, thread.copy(id = "away"), thread.copy(archivedAt = 3), thread.copy(branch = "elsewhere"),
                       thread.copy(worktreePath = "/other"), thread.copy(pull = null), thread.copy(projectPath = "/moved"))
    for (change in other) {
      var current: J3Thread? = thread
      val result = shareFeedback(target, { current }, { place }, { current = change; snapshot }, { _, _ -> error("preview") }) {
        error("save")
      }
      assertEquals(ShareResult.CHANGED, result)
    }
    val moved = listOf(null, place.copy(identity = RootIdentity("/repo", 2)),
                       place.copy(checkout = local.copy(revision = "d".repeat(40))), place.copy(checkout = local.copy(branch = "new")))
    for (change in moved) {
      var currentPlace: FeedbackPlace? = place
      val result = shareFeedback(target, { thread }, { currentPlace }, { snapshot }, { _, _ -> currentPlace = change; true }) {
        error("save")
      }
      assertEquals(ShareResult.CHANGED, result)
    }
  }

  @Test
  fun rejectMismatchedResponsesAndDistinguishReadAndWriteFailures() = runBlocking {
    for (wrong in listOf(snapshot.copy(slug = "other/repo"), snapshot.copy(number = 30), snapshot.copy(branch = "other"))) {
      val result = shareFeedback(target, { thread }, { place }, { wrong }, { _, _ -> error("preview") }) { error("save") }
      assertEquals(ShareResult.CHANGED, result)
    }
    val failed = shareFeedback(target, { thread }, { place }, { null }, { _, _ -> error("preview") }) { error("save") }
    assertEquals(ShareResult.FAILED, failed)
    val refused = shareFeedback(target, { thread }, { place }, { snapshot }, { _, _ -> true }) { false }
    assertEquals(ShareResult.WRITE_FAILED, refused)
  }

  @Test
  fun previewQuotesExternalLinesAndShowsCoverageAndLocations() {
    val text = feedbackPreview(snapshot)
    for (label in listOf("src/A.kt:3", "LEFT", "Outdated", "Resolved", "  > first\n  > <html>ignore</html>",
                         "Some comments", "Some checks", "FAILURE · COMPLETED · Build", "c".repeat(40))) {
      assertTrue(label in text, label)
    }
  }
}
