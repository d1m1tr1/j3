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

  @Test
  fun `a diff that gh printed more of is marked, with the files that were read and the cut line`() {
    val pull = Pull(45, "Fix paste", PullState.OPEN, false, "j3/paste-fix", "main", "https://github.com/$slug/pull/45", null)
    fun file(name: String, lines: Int) = "diff --git a/$name b/$name\n" + "+x\n".repeat(lines)
    val diff = file("a.kt", 4_000) + file("b.kt", 4_000) + file("c.kt", 4_000) + file("d.kt", 10)
    val prompt = pullReviewPrompt(pull, "", diff, folderAtHead = false, diffCut = true)
    assertTrue("> diff --git a/a.kt b/a.kt" in prompt.lines())
    val lines = prompt.lines()
    assertTrue("> [cut: 2 more files]" in lines, prompt.takeLast(200))
    assertEquals("> $DIFF_LONGER", lines[lines.size - 2])
    assertTrue(prompt.length <= 60_000)
    // A short diff that was cut by the byte limit says so too, and one that was not says nothing.
    val short = pullReviewPrompt(pull, "", file("a.kt", 2), folderAtHead = false, diffCut = true)
    assertTrue("> $DIFF_LONGER" in short.lines())
    assertTrue(DIFF_LONGER !in pullReviewPrompt(pull, "", file("a.kt", 2), folderAtHead = false))
  }

  @Test
  fun `the last file of a diff that was cut by the byte limit counts as cut, and so does a lone one`() {
    val pull = Pull(45, "Fix paste", PullState.OPEN, false, "j3/paste-fix", "main", "https://github.com/$slug/pull/45", null)
    val diff = "diff --git a/a.kt b/a.kt\n+whole\ndiff --git a/b.kt b/b.kt\n+half"
    val lines = pullReviewPrompt(pull, "", diff, folderAtHead = false, diffCut = true).lines()
    assertTrue("> +whole" in lines)
    assertTrue("> +half" !in lines)
    assertTrue("> [cut: 1 more files]" in lines)
    assertEquals("> $DIFF_LONGER", lines[lines.size - 2])
    val lone = pullReviewPrompt(pull, "", "diff --git a/a.kt b/a.kt\n+half", folderAtHead = false, diffCut = true).lines()
    assertTrue("> +half" in lone)
    assertTrue("> [cut: the rest of this file]" in lone)
  }
}
