package j3.talk

import j3.permissions.PermissionMode
import j3.threads.J3Thread
import j3.threads.ThreadStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@DisabledOnOs(OS.WINDOWS)
class IssueLiveTest {
  @TempDir
  lateinit var tempDir: Path

  private fun writeFakeGh(body: String): Pair<Path, Path> {
    val logFile = tempDir.resolve("gh-calls-${System.nanoTime()}.log")
    val script = tempDir.resolve("fake-gh-${System.nanoTime()}.sh")
    Files.writeString(
      script,
      """
      #!/bin/sh
      STDIN_DATA="$(cat)"
      printf 'ARGV:%s|STDIN:%s\n' "$*" "${'$'}STDIN_DATA" >> "$logFile"
      $body
      """.trimIndent() + "\n",
    )
    Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"))
    return script to logFile
  }

  private fun makeStore(): Pair<ThreadStore, J3Thread> {
    val store = ThreadStore(tempDir.resolve("threads-${System.nanoTime()}"))
    val thread = store.create("/repo/path", "claude", null, "t", permissionMode = PermissionMode.SUPERVISED)
    return store to thread
  }

  @Test
  fun a1_validationRefusesEmptyActsUnusedArgsAndTitleNewlines() {
    val ctx = IssueRepoContext("acme/shop", "r1", "a1", isPublic = false, currentVersion = "0123456789abcdef")

    // Empty comment refused.
    assertTrue(evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "comment"); put("number", 1); put("body", "   "); put("request_id", "r1")
    }, ctx, emptyList(), null, { it }, 1L) is IssueChangeDecision.Refused)

    // Create without title refused.
    assertTrue(evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "create"); put("body", "details"); put("request_id", "r2")
    }, ctx, emptyList(), null, { it }, 1L) is IssueChangeDecision.Refused)

    // Edit with nothing to change refused.
    assertTrue(evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "edit"); put("number", 1); put("version", "0123456789abcdef"); put("request_id", "r3")
    }, ctx, emptyList(), null, { it }, 1L) is IssueChangeDecision.Refused)

    // Unused arg on comment refused (title / labels).
    assertTrue(evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "comment"); put("number", 1); put("body", "hi"); put("title", "nope"); put("request_id", "r4")
    }, ctx, emptyList(), null, { it }, 1L) is IssueChangeDecision.Refused)
    assertTrue(evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "comment"); put("number", 1); put("body", "hi"); putJsonArray("labels") {}; put("request_id", "r5")
    }, ctx, emptyList(), null, { it }, 1L) is IssueChangeDecision.Refused)

    // Title with newline refused.
    assertTrue(evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "create"); put("title", "bad\ntitle"); put("request_id", "r6")
    }, ctx, emptyList(), null, { it }, 1L) is IssueChangeDecision.Refused)
  }

  @Test
  fun a2_editWithEmptyLabelsSendsEmptyArrayToClearLabelsAndNotesInCardState() {
    val (gh, log) = writeFakeGh("""echo '{"number":7,"html_url":"https://github.com/acme/shop/issues/7"}'""")
    val ctx = IssueRepoContext("acme/shop", "r1", "a1", isPublic = false, currentVersion = "0123456789abcdef")
    val decision = evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "edit"); put("number", 7); put("version", "0123456789abcdef")
      putJsonArray("labels") {}
      put("request_id", "clear-labels")
    }, ctx, emptyList(), null, { it }, 1L)
    assertTrue(decision is IssueChangeDecision.NeedsCard)
    val record = (decision as IssueChangeDecision.NeedsCard).record
    assertTrue(record.labelsPresent)
    assertTrue(record.labels.isEmpty())

    val cardState = j3.ui.chat.IssueChangeCardState(record, PermissionMode.SUPERVISED)
    assertEquals("Removes all labels from this issue.", cardState.labelsNote)

    val sent = executeIssueChangeOnce(record, null, {}) { args, stdin ->
      runGhWithStdin(args, stdin, executable = gh.toString())
    }
    assertEquals(IssueChangeStatus.SUCCEEDED, sent.status)
    val logged = Files.readString(log)
    assertTrue("--hostname github.com" in logged, logged)
    assertTrue("\"labels\":[]" in logged, logged)
  }

  @Test
  fun a3_executeChecksAllFieldsAgainstContentHashAndRemasks() {
    val ctx = IssueRepoContext("acme/shop", "r1", "a1", isPublic = false, currentVersion = "0123456789abcdef")
    val rec = (evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "edit"); put("number", 3); put("version", "0123456789abcdef")
      put("title", "Old title"); put("body", "Old body"); putJsonArray("labels") { add("bug") }
      put("request_id", "hash-check")
    }, ctx, emptyList(), null, { it }, 1L) as IssueChangeDecision.NeedsCard).record

    // Tampered title refused.
    assertEquals(
      IssueChangeStatus.FAILED_NOT_SENT,
      executeIssueChangeOnce(rec, "Old body", {}, title = "Tampered title") { _, _ -> error("must not run") }.status,
    )
    // Tampered labels refused.
    assertEquals(
      IssueChangeStatus.FAILED_NOT_SENT,
      executeIssueChangeOnce(rec, "Old body", {}, labels = listOf("evil")) { _, _ -> error("must not run") }.status,
    )
    // Secret detected by custom mask on title refused before gh runs.
    assertEquals(
      IssueChangeStatus.FAILED_NOT_SENT,
      executeIssueChangeOnce(rec, "Old body", {}, mask = { it.replace("Old title", "[secret]") }) { _, _ -> error("must not run") }.status,
    )
  }

  @Test
  fun a4_issueReadReportsCommentsErrorInsteadOfPretendingEmpty() {
    val runner: (List<String>) -> Pair<GhCommandOutput?, GhFailure> = { args ->
      val path = args.last()
      when {
        "/comments" in path -> null to GhFailure.NO_NETWORK
        path.endsWith("/issues/1") -> GhCommandOutput(
          0,
          """{"number":1,"title":"Bug","state":"open","user":{"login":"me"},"body":"text","labels":[],"updated_at":"2026-12-24T10:00:00Z"}""",
          "",
        ) to GhFailure.NONE
        else -> null to GhFailure.NOT_FOUND
      }
    }
    val reply = issueReadCall("acme/shop", "me", buildJsonObject { put("number", 1) }, { it }, runner) { true }
    assertEquals(JsonPrimitive(false), reply["isError"])
    val obj = Json.parseToJsonElement(reply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content).jsonObject
    assertNotNull(obj["comments_error"])
    assertNull(obj["next_comments_after"])
  }

  @Test
  fun a5_boardMoveTreatsUnclearFailuresAsNotKnownAndRequiresPendingCard() {
    val base = IssueChangeRecord("id-1", "r-1", IssueAct.MOVE, "acme/shop", "r1", "a1", false, number = 10, boardId = "b1", toColumn = "Done")

    // Not PENDING_CARD -> no-op.
    val alreadySent = base.copy(status = IssueChangeStatus.SUCCEEDED)
    assertEquals(alreadySent, executeBoardMoveTwoStep(alreadySent, null, "Done", {}, { error("no") }, { error("no") }))

    // OTHER / OVERSIZED -> NOT_KNOWN.
    for (fail in listOf(GhFailure.OTHER, GhFailure.OVERSIZED, GhFailure.TIMED_OUT)) {
      val res = executeBoardMoveTwoStep(base, null, "Done", {}, { null to fail }, { error("no") })
      assertEquals(IssueChangeStatus.NOT_KNOWN, res.status)
      assertFalse(res.canTryAgain)
    }
  }

  @Test
  fun a6_missingGhBinaryReportsNotInstalled() {
    val (_, fail) = runGhWithStdin(listOf("api", "--hostname", "github.com", "user"), null, executable = "/nonexistent/j3-no-such-gh")
    assertEquals(GhFailure.NOT_INSTALLED, fail)
    assertTrue(ghErrorSentence(fail).contains("gh is not installed", ignoreCase = true))
  }

  @Test
  fun a7_a9_readAndLiveContextBothUseHostnameAndProduceIdenticalVersion() {
    val (gh, log) = writeFakeGh("""
      case "$*" in
        *"repos/acme/shop/issues/5/comments"*) echo '[]' ;;
        *"repos/acme/shop/issues/5"*) echo '{"number":5,"title":"T","state":"open","user":{"login":"u"},"body":"b","labels":[],"updated_at":"2026-12-24T12:34:56Z"}' ;;
        *"repos/acme/shop"*) echo '{"id":999,"private":true}' ;;
        *"user"*) echo '{"id":42,"login":"u"}' ;;
      esac
    """.trimIndent())
    val runner: (List<String>) -> Pair<GhCommandOutput?, GhFailure> = { args ->
      runGhWithStdin(args, null, executable = gh.toString())
    }
    val meta = IssueBoardMeta(boardId = "PVT_1", cardId = "ITEM_1", fieldId = "FLD_1", column = "Doing", allColumns = listOf("Todo", "Doing"))
    val readReply = issueReadCall("acme/shop", "u", buildJsonObject { put("number", 5) }, { it }, runner, boardInfo = { meta }) { true }
    val readVer = Json.parseToJsonElement(readReply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content)
      .jsonObject.getValue("version").jsonPrimitive.content

    val (liveCtx, fail) = fetchLiveIssueRepoContext("acme/shop", 5, meta, runner)
    assertEquals(GhFailure.NONE, fail)
    assertEquals(readVer, liveCtx?.currentVersion)

    val lines = Files.readAllLines(log)
    assertTrue(lines.isNotEmpty() && lines.all { "--hostname github.com" in it }, lines.joinToString("\n"))
  }

  @Test
  fun a8_sendingRecordCountsAsUnresolvedDuplicateInFullAccess() {
    val ctx = IssueRepoContext("acme/shop", "r1", "a1", isPublic = false, currentVersion = "0123456789abcdef")
    val grant = IssueAutoGrant("r1", "a1", isPublic = false)
    val args1 = buildJsonObject { put("act", "comment"); put("number", 9); put("body", "Same"); put("request_id", "first") }
    val rec = (evaluateIssueChange(PermissionMode.FULL_ACCESS, false, args1, ctx, emptyList(), grant, { it }, 10L) as IssueChangeDecision.SendNow).record
    val sending = rec.copy(status = IssueChangeStatus.SENDING)

    val args2 = buildJsonObject { put("act", "comment"); put("number", 9); put("body", "Same"); put("request_id", "second") }
    val next = evaluateIssueChange(PermissionMode.FULL_ACCESS, false, args2, ctx, listOf(sending), grant, { it }, 20L)
    assertTrue(next is IssueChangeDecision.NeedsCard && next.duplicateWarning)
  }

  @Test
  fun a10_emojiZwjAllowedWhileBidiOverrideStillRefused() {
    val ctx = IssueRepoContext("acme/shop", "r1", "a1", isPublic = false, currentVersion = "0123456789abcdef")
    val zwj = "Ship it \uD83D\uDC68\u200D\uD83D\uDCBB"
    val okDecision = evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "comment"); put("number", 1); put("body", zwj); put("request_id", "emoji-ok")
    }, ctx, emptyList(), null, { it }, 1L)
    assertTrue(okDecision is IssueChangeDecision.NeedsCard)

    val bidi = "Hello \u202Eworld"
    val badDecision = evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "comment"); put("number", 1); put("body", bidi); put("request_id", "bidi-bad")
    }, ctx, emptyList(), null, { it }, 1L)
    assertTrue(badDecision is IssueChangeDecision.Refused)
  }

  @Test
  fun b2_b4_b5_cardActionsCrashRecoveryPublicRepoAccountChangePlanAndRateLimit() {
    val (store, thread) = makeStore()
    val origUpdatedAt = store.get(thread.id)!!.updatedAt
    val (gh, log) = writeFakeGh("""echo '{"number":12,"html_url":"https://github.com/acme/shop/issues/12"}'""")
    val ctx = IssueRepoContext("acme/shop", "r1", "a1", isPublic = false, currentVersion = "0123456789abcdef")

    val rec = (evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "comment"); put("number", 12); put("body", "hello card"); put("request_id", "card-1")
    }, ctx, emptyList(), null, { it }, 1_000L) as IssueChangeDecision.NeedsCard).record

    store.setIssueChanges(thread.id) { listOf(rec) }
    // B2: setIssueChanges does NOT bump updatedAt.
    assertEquals(origUpdatedAt, store.get(thread.id)!!.updatedAt)

    // Repo turned public -> refused & grant broken.
    store.setIssueAutoGrant(thread.id, IssueAutoGrant("r1", "a1", isPublic = false))
    assertEquals(origUpdatedAt, store.get(thread.id)!!.updatedAt)
    val pubRefused = handleIssueCardAction(
      store, thread.id, rec.id, IssueCardAction.CONFIRM,
      fetchContext = { ctx.copy(isPublic = true) to GhFailure.NONE },
      runner = { _, _ -> error("must not send") },
    )
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, pubRefused?.status)
    assertTrue(pubRefused?.resultLine?.contains("public") == true)
    assertNull(store.get(thread.id)!!.issueAutoGrant)

    // Account changed -> refused & grant broken.
    store.setIssueChanges(thread.id) { listOf(rec) }
    store.setIssueAutoGrant(thread.id, IssueAutoGrant("r1", "a1", isPublic = false))
    val accRefused = handleIssueCardAction(
      store, thread.id, rec.id, IssueCardAction.CONFIRM,
      fetchContext = { ctx.copy(accountHash = "other-acc") to GhFailure.NONE },
      runner = { _, _ -> error("must not send") },
    )
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, accRefused?.status)
    assertNull(store.get(thread.id)!!.issueAutoGrant)

    // Plan switched on while card is open -> refused.
    store.setIssueChanges(thread.id) { listOf(rec) }
    store.update(thread.id) { it.copy(permissionMode = PermissionMode.PLAN) }
    val planRefused = handleIssueCardAction(
      store, thread.id, rec.id, IssueCardAction.CONFIRM,
      fetchContext = { ctx to GhFailure.NONE },
      runner = { _, _ -> error("must not send") },
    )
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, planRefused?.status)
    assertTrue(planRefused?.resultLine?.contains("Plan") == true)

    // Switch back to Supervised and confirm with DONT_ASK_AGAIN -> sends via fake gh & stores grant.
    store.update(thread.id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
    store.setIssueChanges(thread.id) { listOf(rec) }
    val confirmed = handleIssueCardAction(
      store, thread.id, rec.id, IssueCardAction.DONT_ASK_AGAIN,
      fetchContext = { ctx to GhFailure.NONE },
      runner = { args, stdin -> runGhWithStdin(args, stdin, executable = gh.toString()) },
    )
    assertEquals(IssueChangeStatus.SUCCEEDED, confirmed?.status)
    assertNotNull(store.get(thread.id)!!.issueAutoGrant)
    assertTrue("hello card" in Files.readString(log))

    // Rate limit: 20 changes in an hour -> 21st refused.
    val twenty = (1..ISSUE_CHANGES_PER_HOUR).map { i ->
      rec.copy(id = "id-$i", requestId = "req-$i", status = IssueChangeStatus.SUCCEEDED, createdAt = 10_000L + i)
    }
    val over = evaluateIssueChange(PermissionMode.FULL_ACCESS, false, buildJsonObject {
      put("act", "comment"); put("number", 12); put("body", "21st"); put("request_id", "req-21")
    }, ctx, twenty, store.get(thread.id)!!.issueAutoGrant, { it }, 20_000L)
    assertTrue(over is IssueChangeDecision.Refused)

    // Concurrent calls with same record id post only once.
    store.setIssueChanges(thread.id) { listOf(rec.copy(id = "conc-1", status = IssueChangeStatus.PENDING_CARD)) }
    val calls = AtomicInteger(0)
    val start = CountDownLatch(1)
    val pool = Executors.newFixedThreadPool(2)
    try {
      val f1 = pool.submit<IssueChangeRecord?> {
        start.await(5, TimeUnit.SECONDS)
        handleIssueCardAction(store, thread.id, "conc-1", IssueCardAction.CONFIRM, fetchContext = { ctx to GhFailure.NONE }) { _, _ ->
          calls.incrementAndGet()
          GhCommandOutput(0, """{"number":12,"html_url":"https://github.com/acme/shop/issues/12"}""", "") to GhFailure.NONE
        }
      }
      val f2 = pool.submit<IssueChangeRecord?> {
        start.await(5, TimeUnit.SECONDS)
        handleIssueCardAction(store, thread.id, "conc-1", IssueCardAction.CONFIRM, fetchContext = { ctx to GhFailure.NONE }) { _, _ ->
          calls.incrementAndGet()
          GhCommandOutput(0, """{"number":12,"html_url":"https://github.com/acme/shop/issues/12"}""", "") to GhFailure.NONE
        }
      }
      start.countDown()
      f1.get(5, TimeUnit.SECONDS)
      f2.get(5, TimeUnit.SECONDS)
      assertEquals(1, calls.get())
    }
    finally {
      pool.shutdownNow()
    }
  }
}
