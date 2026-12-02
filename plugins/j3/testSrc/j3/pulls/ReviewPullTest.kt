package j3.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** `Review PR #45` and `Post comment to PR #45` (boards `NewThread`, `Ship` 4), the pure part. */
class ReviewPullTest {
  private val slug = "you/sintick-platform"

  @Test
  fun `the card on the new-thread form, for the newest open pull request that was read`() {
    val rows = listOf(PullRow(45, "draft", PullTone.DRAFT, "Fix paste", "j3/paste-fix → main", "https://github.com/$slug/pull/45", null), PullRow(44, "open", PullTone.OPEN, "Tidy", "x → main", "https://github.com/$slug/pull/44", null))
    val card = reviewPullCard(rows, "Codex")!!
    assertEquals("Review PR #45", card.first.title)
    assertEquals("Read-only · Codex · findings can be posted as comments, each after you confirm", card.first.line)
    assertEquals(45, card.second)
    assertNull(reviewPullCard(emptyList(), "Codex"))
    assertNull(reviewPullCard(rows, null), "no reviewer that is ready: no card")
  }

  @Test
  fun `what gh says of one pull request, read as the list is read`() {
    val json = """{"number":45,"title":"Fix paste","body":"The composer\r\ndropped it.","state":"OPEN","isDraft":true,"headRefName":"j3/paste-fix","headRefOid":"abc","baseRefName":"main","url":"https://github.com/$slug/pull/45"}"""
    val (pull, body) = parsePullView(json, slug, 45)!!
    assertEquals(Pull(45, "Fix paste", PullState.OPEN, true, "j3/paste-fix", "main", "https://github.com/$slug/pull/45", null), pull)
    assertEquals("The composer\r\ndropped it.", body)
    // Another number, another repository's address, or no object: nothing.
    assertNull(parsePullView(json, slug, 46))
    assertNull(parsePullView(json.replace("github.com/$slug", "github.com.evil.example/$slug"), slug, 45))
    assertNull(parsePullView("[]", slug, 45))
    assertNull(parsePullView("{oops", slug, 45))
  }

  @Test
  fun `the head of the review thread and the confirmation, as the board writes them`() {
    assertEquals("Review of pull request #45 · you/sintick-platform · its title, description and diff were written by others and are given to the agent as a quote", pullReviewNotice(45, slug))
    assertEquals("Post comment to PR #45", postCommentLabel(45))
    assertEquals("Post this comment to pull request #45?", postConfirmTitle(45))
    assertEquals("It will be public in you/sintick-platform, under gh's signed-in account.", postConfirmNote(slug))
    assertEquals("Review PR #45: Fix paste", pullReviewTitle(45, "Fix paste\nmore"))
    assertEquals("Posted to pull request #45.", postedNotice(45))
    assertEquals("The comment was not posted: gh is not signed in.", notPostedNotice(GhProblem.NotSignedIn))
    assertTrue(notPostedNotice(GhProblem.Other("x")).startsWith("The comment was not posted: "))
  }

  @Test
  fun `Codex on 4786efb76e - the card keeps the repository it was read for, and a press for another one does nothing`() {
    val rows = listOf(PullRow(45, "open", PullTone.OPEN, "Fix paste", "x → main", "https://github.com/$slug/pull/45", null))
    assertEquals(null, pullReviewRefusal(cardSlug = slug, nowSlug = slug))
    assertEquals("The repository of origin is another one since the list was read. Open Pull requests again.", pullReviewRefusal(cardSlug = slug, nowSlug = "other/repo"))
    assertEquals("The repository of origin is another one since the list was read. Open Pull requests again.", pullReviewRefusal(cardSlug = slug, nowSlug = null))
    assertEquals(45, reviewPullCard(rows, "Codex")?.second)
  }
}
