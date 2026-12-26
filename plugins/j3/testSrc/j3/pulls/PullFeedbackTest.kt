package j3.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class PullFeedbackTest {
  private val head = "a".repeat(40)
  private val old = "b".repeat(40)
  private val review = """{"state":"COMMENTED","bodyText":"Summary","commit":{"oid":"$head"},"author":{"login":"octo-cat"},"authorAssociation":"MEMBER"}"""
  private val thread = """
    {"path":"src/a.kt","line":null,"originalLine":14,"diffSide":"LEFT","isOutdated":true,"isResolved":true,
     "comments":{"pageInfo":{"hasPreviousPage":false},"nodes":[
       {"state":"PENDING","bodyText":"draft","author":null,"authorAssociation":"NONE"},
       {"state":"SUBMITTED","bodyText":"Check this","originalCommit":{"oid":"$old"},"author":null,"authorAssociation":"NONE"}]}}
  """.trimIndent()
  private val success = """{"__typename":"CheckRun","name":"Lint","status":"COMPLETED","conclusion":"SUCCESS"}"""
  private val failure = """{"__typename":"StatusContext","context":"test","state":"FAILURE"}"""
  private val pending = """{"__typename":"CheckRun","name":"macOS","status":"IN_PROGRESS","conclusion":null}"""

  private fun response(threads: String = thread, reviews: String = review, checks: String = "$success,$failure,$pending") = """
    {"data":{"repository":{"nameWithOwner":"Org/App","pullRequest":{
      "number":7,"headRefName":"feature/a","headRefOid":"$head",
      "reviews":{"pageInfo":{"hasPreviousPage":false},"nodes":[$reviews]},
      "reviewThreads":{"pageInfo":{"hasPreviousPage":false},"nodes":[$threads]},
      "commits":{"nodes":[{"commit":{"oid":"$head","statusCheckRollup":{
        "contexts":{"pageInfo":{"hasNextPage":false},"nodes":[$checks]}}}}]}
    }}}}
  """.trimIndent()

  private fun read(json: String) = parsePullFeedback(json, "org/app", 7, 100)

  @Test fun readsOnlySubmittedReviewsAndTheMatchingHead() {
    val feedback = checkNotNull(read(response(reviews = review + "," + review.replace("COMMENTED", "PENDING"))))
    assertEquals("feature/a", feedback.branch)
    assertEquals(head, feedback.head)
    assertEquals(100L, feedback.readAt)
    assertEquals(listOf(PullFeedbackComment("Check this", "src/a.kt", 14, old, outdated = true, resolved = true, side = "LEFT",
                                            authorAssociation = "NONE"),
                        PullFeedbackComment("Summary", commit = head, author = "octo-cat", authorAssociation = "MEMBER")), feedback.comments)
    assertEquals(listOf(PullFeedbackCheck("test", "COMPLETED", "FAILURE"), PullFeedbackCheck("macOS", "IN_PROGRESS"),
                        PullFeedbackCheck("Lint", "COMPLETED", "SUCCESS")), feedback.checks)
    assertFalse(feedback.commentsPartial || feedback.checksPartial)
  }

  @Test fun longBranchNamesAndShiftedLinesKeepTheirIdentity() {
    val branch = "feature/fix-customer-notification-settings"
    val shifted = thread.replace("LEFT", "RIGHT").replace(":null,", ":27,").replace(":true,", ":false,")
    val body = "Can we include #123? See https://example.test/doc?private=hidden"
    val result = checkNotNull(read(response(shifted.replace("Check this", body)).replace("feature/a", branch)))
    assertEquals(branchId(branch), result.branchId)
    assertFalse(branch in result.toString())
    val comment = result.comments.first()
    assertEquals("Can we include #123? See https://example.test/doc", comment.text)
    assertEquals(27, comment.line)
    assertEquals("head", comment.lineBasis)
    assertEquals(old, comment.commit)
  }

  @Test fun rejectsMismatchedAndIncompleteResponses() {
    val ok = response()
    for (bad in listOf("!", "{}", ok.dropLast(1), ok.replace("Org/App", "other/app"), ok.replace("\"number\":7", "\"number\":8"),
                       ok.replace("\"headRefOid\":\"$head\"", "\"headRefOid\":\"$old\""), ok.replace(head, "abc"),
                       ok.replace("\"data\":", "\"errors\":[{}],\"data\":"), ok.replace("hasNextPage", "wrong"),
                       ok.replace("feature/a", "a..b"))) assertNull(read(bad))
  }

  @Test fun masksBeforePreviewAndDropsAnUnsafeLocation() {
    val text = """Check\nBearer private-value token=private-value https://user:private-value@example.test/?key=private-value"""
    val result = checkNotNull(read(response("$thread," + thread.replace("src/a.kt", "../private-value"),
                                            review.replace("Summary", text), pending.replace("macOS", "secret: private-value"))))
    assertFalse("private-value" in result.toString())
    assertTrue(result.commentsPartial)
    assertEquals(2, result.comments.size)
    assertTrue(result.comments.last().text.none { it.isISOControl() })
  }

  @Test fun aLongFileNameOfPlainWordsKeepsItsCommentsAndAKeyDoesNot() {
    val path = "docs/specs/2026-12-25-j3-every-agent-design.md"
    val result = checkNotNull(read(response(thread.replace("src/a.kt", path))))
    assertFalse(result.commentsPartial)
    assertEquals(path, result.comments.first { it.path != null }.path)
    for (name in listOf("docs/0123456789abcdef0123456789abcdef.md", "docs/ghp_secretpath0123456789abcdefgh.md")) {
      val dropped = checkNotNull(read(response(thread.replace("src/a.kt", name))))
      assertTrue(dropped.commentsPartial, name)
      assertTrue(dropped.comments.none { it.path != null }, name)
    }
  }

  @Test fun advertisesPageLimitsAndPreservesFailuresWhenSpaceRunsOut() {
    val long = "more ".repeat(300)
    val checks = (List(35) { success } + failure).joinToString(",")
    val clipped = checkNotNull(read(response(List(17) { thread }.joinToString(","), review, checks)))
    assertEquals(16, clipped.comments.size)
    assertEquals(30, clipped.checks.size)
    assertEquals("FAILURE", clipped.checks.first().conclusion)
    assertTrue(clipped.commentsPartial && clipped.checksPartial)
    val limited = checkNotNull(read(response("", review.replace("Summary", long), pending.replace("macOS", long))))
    assertTrue(limited.commentsPartial && limited.checksPartial)
    assertEquals(1200, limited.comments.single().text.length)
    assertEquals(160, limited.checks.single().name.length)
    val pages = checkNotNull(read(response().replace("Page\":false", "Page\":true")))
    assertTrue(pages.commentsPartial && pages.checksPartial)
  }

  @Test fun usesAFixedQueryAndNeverLogsTheResponse(@TempDir root: Path) {
    val gh = root.resolve("gh")
    Files.writeString(gh, "#!/bin/sh\nprintf '%s\\n' \"$@\" > args\ncat page\n")
    Files.setPosixFilePermissions(gh, PosixFilePermissions.fromString("rwx------"))
    val logs = mutableListOf<String>()
    val runner = GhRunner({ mapOf("PATH" to "$root:/bin:/usr/bin") }, log = { logs += it })
    assertNull(runner.pullFeedback(root.toString(), "other/../app", 7))
    assertFalse(Files.exists(root.resolve("args")))
    Files.writeString(root.resolve("page"), response())
    assertEquals(head, runner.pullFeedback(root.toString(), "org/app", 7)?.head)
    val args = Files.readAllLines(root.resolve("args"))
    assertEquals(listOf("api", "graphql", "--hostname", "github.com", "-f"), args.take(5))
    assertEquals(listOf("-f", "owner=org", "-f", "name=app", "-F", "number=7"), args.takeLast(6))
    assertTrue(args.none { "mutation" in it || "email" in it || "avatar" in it || "bodyHTML" in it })
    Files.writeString(gh, "#!/bin/sh\necho private-value >&2\nexit 1\n")
    assertNull(runner.pullFeedback(root.toString(), "org/app", 7))
    assertTrue(logs.none { "private-value" in it || "Check this" in it })
  }

  @Test fun theQueryAsksForTheAuthorAndAnUnsafeAuthorIsDropped() {
    assertTrue("author { login }" in feedbackQuery && "authorAssociation" in feedbackQuery)
    for (login in listOf("bad login", "a".repeat(70), "-x", "x<y")) {
      val feedback = checkNotNull(read(response(reviews = review.replace("octo-cat", login))))
      assertNull(feedback.comments.last().author, login)
      assertEquals("MEMBER", feedback.comments.last().authorAssociation)
    }
    assertEquals("mona-cat_octo", checkNotNull(read(response(reviews = review.replace("octo-cat", "mona-cat_octo")))).comments.last().author)
    val bot = checkNotNull(read(response(reviews = review.replace("octo-cat", "dependabot[bot]").replace("MEMBER", "lower case"))))
    assertEquals("dependabot[bot]", bot.comments.last().author)
    assertNull(bot.comments.last().authorAssociation)
  }
}
