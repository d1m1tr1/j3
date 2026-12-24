package j3.talk

import j3.permissions.PermissionMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IssueToolsTest {
  private fun ok(reply: JsonObject): JsonObject {
    assertEquals(JsonPrimitive(false), reply["isError"], reply.toString())
    return Json.parseToJsonElement(reply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content).jsonObject
  }

  private fun denied(reply: JsonObject) {
    assertEquals(JsonPrimitive(true), reply["isError"], reply.toString())
  }

  @Test
  fun issueListAndReadExcludePRsMaskTextAndLabelAuthorsOnly() {
    val runner: (List<String>) -> Pair<GhCommandOutput?, GhFailure> = { args ->
      val path = args.last()
      when {
        "issues?" in path -> GhCommandOutput(
          0,
          """[
            {"number":1,"title":"Bug ghp_secretlist0123456789abcdefghij","state":"open","labels":[{"name":"bug"}],"updated_at":"2026-12-24T10:00:00Z"},
            {"number":2,"title":"PR item","state":"open","pull_request":{},"labels":[],"updated_at":"2026-12-24T10:00:00Z"}
          ]""",
          "",
        ) to GhFailure.NONE
        path.endsWith("/issues/2") -> GhCommandOutput(0, """{"number":2,"title":"PR","pull_request":{}}""", "") to GhFailure.NONE
        path.endsWith("/issues/1") -> GhCommandOutput(
          0,
          """{"number":1,"title":"Bug","state":"open","user":{"login":"octocat"},"body":"${"a".repeat(ISSUE_BODY_MAX + 50)}","labels":[],"updated_at":"2026-12-24T10:00:00Z"}""",
          "",
        ) to GhFailure.NONE
        "/comments" in path -> GhCommandOutput(
          0,
          """[{"user":{"login":"otheruser"},"body":"${"b".repeat(ISSUE_COMMENT_MAX + 20)}","created_at":"2026-12-24T10:01:00Z"}]""",
          "",
        ) to GhFailure.NONE
        else -> null to GhFailure.NOT_FOUND
      }
    }

    val listed = ok(issueListCall("acme/shop", JsonObject(emptyMap()), { it }, runner) { true })
    val items = listed.getValue("issues").jsonArray
    assertEquals(1, items.size)
    assertFalse("ghp_secretlist" in items.toString())

    // Secret in query refused.
    denied(issueListCall("acme/shop", buildJsonObject { put("query", "ghp_secretquery0123456789abcdefghi") }, { it }, runner) { true })

    // PR number rejected by issue_read.
    denied(issueReadCall("acme/shop", "octocat", buildJsonObject { put("number", 2) }, { it }, runner) { true })

    // Body/comments truncated, authors labeled "you"/"another person".
    val read = ok(issueReadCall("acme/shop", "octocat", buildJsonObject { put("number", 1) }, { it }, runner) { true })
    assertEquals("you", read.getValue("author").jsonPrimitive.content)
    assertEquals(JsonPrimitive(true), read["body_truncated"])
    assertEquals(ISSUE_BODY_MAX, read.getValue("body").jsonPrimitive.content.length)
    val c = read.getValue("comments").jsonArray.single().jsonObject
    assertEquals("another person", c.getValue("author").jsonPrimitive.content)
    assertEquals(JsonPrimitive(true), c["truncated"])
    assertEquals(ISSUE_COMMENT_MAX, c.getValue("body").jsonPrimitive.content.length)
  }

  @Test
  fun issueChangeEnforcesModesSecretsIdempotencyGrantAndNeverRetriesTimeout() {
    val ctx = IssueRepoContext("acme/shop", "repo-1", "acc-1", isPublic = false, currentVersion = "v1")
    val grant = IssueAutoGrant("repo-1", "acc-1", isPublic = false)
    val commentArgs = buildJsonObject {
      put("act", "comment"); put("number", 92); put("body", "Fixed it"); put("request_id", "req-1")
    }

    // Plan refused even with grant.
    assertTrue(evaluateIssueChange(PermissionMode.PLAN, false, commentArgs, ctx, emptyList(), grant, { it }, 1_000L) is IssueChangeDecision.Refused)

    // Supervised needs card.
    val needs = evaluateIssueChange(PermissionMode.SUPERVISED, false, commentArgs, ctx, emptyList(), null, { it }, 1_000L)
    assertTrue(needs is IssueChangeDecision.NeedsCard)
    val record = (needs as IssueChangeDecision.NeedsCard).record

    // Grant covers exact private repo+account, but breaks if repo turns public.
    assertTrue(evaluateIssueChange(PermissionMode.SUPERVISED, false, commentArgs, ctx, emptyList(), grant, { it }, 1_000L) is IssueChangeDecision.SendNow)
    assertTrue(evaluateIssueChange(PermissionMode.SUPERVISED, false, commentArgs, ctx.copy(isPublic = true), emptyList(), grant, { it }, 1_000L) is IssueChangeDecision.NeedsCard)
    assertNotNull(revalidateBeforeSend(record, PermissionMode.SUPERVISED, ctx.copy(isPublic = true)))
    assertNotNull(revalidateBeforeSend(record, PermissionMode.SUPERVISED, ctx.copy(accountHash = "acc-2")))
    assertNotNull(revalidateBeforeSend(record, PermissionMode.PLAN, ctx))

    // Secret refused before sending.
    val secretArgs = buildJsonObject {
      put("act", "comment"); put("number", 92); put("body", "token ghp_secretbody0123456789abcdefghij"); put("request_id", "req-2")
    }
    assertTrue(evaluateIssueChange(PermissionMode.FULL_ACCESS, false, secretArgs, ctx, emptyList(), grant, { it }, 1_000L) is IssueChangeDecision.Refused)

    // Timeout produces NOT_KNOWN with canTryAgain=false and flushes SENDING before gh runs.
    val saved = ArrayList<IssueChangeStatus>()
    var capturedStdin: String? = null
    val timedOut = executeIssueChangeOnce(record, "Fixed it", { saved += it.status }) { args, stdin ->
      assertEquals(listOf(IssueChangeStatus.SENDING), saved)
      assertTrue("--input" in args && "-" in args)
      capturedStdin = stdin
      null to GhFailure.TIMED_OUT
    }
    assertEquals(IssueChangeStatus.NOT_KNOWN, timedOut.status)
    assertFalse(timedOut.canTryAgain)
    assertTrue(capturedStdin?.contains("Fixed it") == true)

    // Identical unresolved change forces a card even in Full access.
    val retryArgs = buildJsonObject {
      put("act", "comment"); put("number", 92); put("body", "Fixed it"); put("request_id", "req-3")
    }
    val dupCard = evaluateIssueChange(PermissionMode.FULL_ACCESS, false, retryArgs, ctx, listOf(timedOut), grant, { it }, 2_000L)
    assertTrue(dupCard is IssueChangeDecision.NeedsCard && dupCard.duplicateWarning)

    // Same request_id with identical content replays; changed content is refused.
    assertTrue(evaluateIssueChange(PermissionMode.SUPERVISED, false, commentArgs, ctx, listOf(timedOut), null, { it }, 2_000L) is IssueChangeDecision.Replay)
    val diffArgs = buildJsonObject {
      put("act", "comment"); put("number", 92); put("body", "Different"); put("request_id", "req-1")
    }
    assertTrue(evaluateIssueChange(PermissionMode.SUPERVISED, false, diffArgs, ctx, listOf(timedOut), null, { it }, 2_000L) is IssueChangeDecision.Refused)

    // Restart closes pending cards and converts interrupted SENDING records to NOT_KNOWN.
    val closed = closePendingIssueCardsOnRestart(listOf(record, record.copy(id = "s-1", status = IssueChangeStatus.SENDING)))
    assertEquals(IssueChangeStatus.CANCELLED, closed[0].status)
    assertEquals("Not posted. j3 was closed.", closed[0].resultLine)
    assertEquals(IssueChangeStatus.NOT_KNOWN, closed[1].status)
    assertFalse(closed[1].canTryAgain)

    // PR rejected at revalidation time.
    assertNotNull(revalidateBeforeSend(record, PermissionMode.SUPERVISED, ctx.copy(isPullRequest = true)))

    // Revalidation fails closed when version is missing.
    val withVer = record.copy(expectedVersion = "0123456789abcdef")
    assertNotNull(revalidateBeforeSend(withVer, PermissionMode.SUPERVISED, ctx.copy(currentVersion = null)))

    // Mismatched body hash refused before sending.
    val hashMismatch = executeIssueChangeOnce(record, "Tampered body", {}) { _, _ -> error("must not run") }
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, hashMismatch.status)

    // Feature gate stays false.
    assertFalse(FLUENT_ISSUES_ENABLED)
  }

  @Test
  fun boardOrderTwoStepPartialMoveAndGrantRevocation() {
    val boards = orderBoards(listOf(
      GitHubBoardOption("b2", "Zeta", "acme", 10, linkedToRepo = false, columns = listOf("Todo")),
      GitHubBoardOption("b1", "Alpha", "acme", 48, linkedToRepo = true, columns = listOf("Ready")),
    ))
    assertEquals(listOf("b1", "b2"), boards.map { it.id })

    val base = IssueChangeRecord("id-1", "r-1", IssueAct.MOVE, "acme/shop", "repo-1", "acc-1", false, number = 92, boardId = "b1", toColumn = "Ready for test")
    val steps = ArrayList<Boolean>()
    val partial = executeBoardMoveTwoStep(
      base, existingItemId = null, targetColumn = "Ready for test",
      persist = { steps += it.stepOneDone },
      addCard = { "item-9" to GhFailure.NONE },
      moveCard = { GhFailure.FORBIDDEN },
    )
    assertEquals(listOf(false, true, true), steps)
    assertEquals("#92 is on the board now, but not in Ready for test.", partial.resultLine)
    assertFalse(partial.canTryAgain)

    // Grant check requires boardId when moving.
    val repoOnlyGrant = IssueAutoGrant("repo-1", "acc-1", isPublic = false, boardId = null)
    assertFalse(repoOnlyGrant.covers("repo-1", "acc-1", false, requiredBoardId = "b1"))
    assertTrue(repoOnlyGrant.covers("repo-1", "acc-1", false, requiredBoardId = null))
  }
}
