package j3.talk

import j3.permissions.PermissionMode
import j3.settings.J3Settings
import j3.threads.J3Thread
import j3.threads.ThreadState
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
        *"repos/acme/shop"*) echo '{"id":999,"private":true,"full_name":"acme/shop"}' ;;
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
      mask = { { it } },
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
      mask = { { it } },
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
      mask = { { it } },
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
      mask = { { it } },
      fetchContext = { ctx to GhFailure.NONE },
      runner = { args, stdin -> runGhWithStdin(args, stdin, executable = gh.toString()) },
    )
    assertEquals(IssueChangeStatus.SUCCEEDED, confirmed?.status)
    assertNotNull(store.get(thread.id)!!.issueAutoGrant)
    assertTrue("hello card" in Files.readString(log))

    // Rate limit: 20 changes in an hour -> 21st refused.
    val twenty = (1..ISSUE_CHANGES_PER_HOUR).map { i ->
      rec.copy(id = "id-$i", requestId = "req-$i", status = IssueChangeStatus.SUCCEEDED, createdAt = 10_000L + i, sentAt = 10_000L + i)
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
        handleIssueCardAction(store, thread.id, "conc-1", IssueCardAction.CONFIRM, mask = { { it } }, fetchContext = { ctx to GhFailure.NONE }) { _, _ ->
          calls.incrementAndGet()
          GhCommandOutput(0, """{"number":12,"html_url":"https://github.com/acme/shop/issues/12"}""", "") to GhFailure.NONE
        }
      }
      val f2 = pool.submit<IssueChangeRecord?> {
        start.await(5, TimeUnit.SECONDS)
        handleIssueCardAction(store, thread.id, "conc-1", IssueCardAction.CONFIRM, mask = { { it } }, fetchContext = { ctx to GhFailure.NONE }) { _, _ ->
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

  @Test
  fun c2_restartReopeningStoreRecoversSendingAndPendingWithoutBumpingUpdatedAt() {
    val dir = tempDir.resolve("restart-store-${System.nanoTime()}")
    val store1 = ThreadStore(dir)
    val thread = store1.create("/repo/path", "claude", null, "t", permissionMode = PermissionMode.SUPERVISED)
    val origUpdatedAt = store1.get(thread.id)!!.updatedAt
    val base = IssueChangeRecord("p-1", "r-p", IssueAct.COMMENT, "acme/shop", "1", "a1", false, number = 1, status = IssueChangeStatus.PENDING_CARD)
    store1.setIssueChanges(thread.id) { listOf(base, base.copy(id = "s-1", requestId = "r-s", status = IssueChangeStatus.SENDING)) }

    val store2 = ThreadStore(dir)
    val recovered = store2.get(thread.id)!!
    assertEquals(origUpdatedAt, recovered.updatedAt)
    assertEquals(IssueChangeStatus.CANCELLED, recovered.issueChanges[0].status)
    assertEquals("Not posted. j3 was closed.", recovered.issueChanges[0].resultLine)
    assertEquals(IssueChangeStatus.NOT_KNOWN, recovered.issueChanges[1].status)
    assertFalse(recovered.issueChanges[1].canTryAgain)
  }

  @Test
  fun c3_i2_failedDontAskAgainGrantsNothingAndDetectsNewlyActiveSecret() {
    val (store, thread) = makeStore()
    val ctx = IssueRepoContext("acme/shop", "1", "a1", isPublic = false, currentVersion = "0123456789abcdef")
    val rec = (evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "comment"); put("number", 2); put("body", "benign-token-value"); put("request_id", "grant-fail")
    }, ctx, emptyList(), null, { it }, 1_000L) as IssueChangeDecision.NeedsCard).record
    store.setIssueChanges(thread.id) { listOf(rec) }

    val refused = handleIssueCardAction(
      store, thread.id, rec.id, IssueCardAction.DONT_ASK_AGAIN,
      mask = { { s -> s.replace("benign-token-value", "[secret]") } },
      fetchContext = { ctx to GhFailure.NONE },
      runner = { _, _ -> error("must not send") },
    )
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, refused?.status)
    assertNull(store.get(thread.id)!!.issueAutoGrant)
  }

  @Test
  fun i1_canonicalContentHashDistinguishesOmittedEmptyAndCommaBoundaries() {
    assertFalse(
      changeContentHash(IssueAct.EDIT, 1, null, null, emptyList(), null, labelsPresent = false) ==
        changeContentHash(IssueAct.EDIT, 1, null, null, emptyList(), null, labelsPresent = true),
    )
    assertFalse(
      changeContentHash(IssueAct.EDIT, 1, null, null, emptyList(), null) ==
        changeContentHash(IssueAct.EDIT, 1, null, "", emptyList(), null),
    )
    assertFalse(
      changeContentHash(IssueAct.EDIT, 1, null, null, listOf("a,b"), null, labelsPresent = true) ==
        changeContentHash(IssueAct.EDIT, 1, null, null, listOf("a", "b"), null, labelsPresent = true),
    )
  }

  @Test
  fun i3_missingPrivateVisibilityReturnsOtherFailure() {
    val runner: (List<String>) -> Pair<GhCommandOutput?, GhFailure> = { args ->
      if (args.last().startsWith("repos/")) GhCommandOutput(0, """{"id":123}""", "") to GhFailure.NONE
      else GhCommandOutput(0, """{"id":456}""", "") to GhFailure.NONE
    }
    val (ctx, fail) = fetchLiveIssueRepoContext("acme/shop", null, runner = runner)
    assertNull(ctx)
    assertEquals(GhFailure.OTHER, fail)
  }

  @Test
  fun i5_longBodyPreservedForTryAgainAndMatchesBothStdinPayloads() {
    val (store, thread) = makeStore()
    val ctx = IssueRepoContext("acme/shop", "1", "a1", isPublic = false, currentVersion = "0123456789abcdef")
    val longBody = "L".repeat(250)
    val rec = (evaluateIssueChange(PermissionMode.SUPERVISED, false, buildJsonObject {
      put("act", "comment"); put("number", 3); put("body", longBody); put("request_id", "long-retry")
    }, ctx, emptyList(), null, { it }, 1_000L) as IssueChangeDecision.NeedsCard).record
    store.setIssueChanges(thread.id) { listOf(rec) }

    val stdins = ArrayList<String?>()
    val first = handleIssueCardAction(
      store, thread.id, rec.id, IssueCardAction.CONFIRM,
      mask = { { it } },
      fetchContext = { ctx to GhFailure.NONE },
      runner = { _, stdin -> stdins += stdin; null to GhFailure.NO_NETWORK },
    )
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, first?.status)
    assertTrue(first?.canTryAgain == true)
    assertEquals(longBody, first?.bodyShown)

    val second = handleIssueCardAction(
      store, thread.id, rec.id, IssueCardAction.TRY_AGAIN,
      mask = { { it } },
      fetchContext = { ctx to GhFailure.NONE },
      runner = { _, stdin ->
        stdins += stdin
        GhCommandOutput(0, """{"number":3,"html_url":"https://github.com/acme/shop/issues/3"}""", "") to GhFailure.NONE
      },
    )
    assertEquals(IssueChangeStatus.SUCCEEDED, second?.status)
    assertEquals(2, stdins.size)
    assertEquals(stdins[0], stdins[1])
    assertEquals(200, second?.bodyShown?.length)
  }

  @Test
  fun i6_i7_sendTimeRateLimitAndBoundPreservesUnresolvedRecords() {
    val (store, thread) = makeStore()
    val ctx = IssueRepoContext("acme/shop", "1", "a1", isPublic = false, currentVersion = "0123456789abcdef")
    val sent20 = (1..ISSUE_CHANGES_PER_HOUR).map { i ->
      IssueChangeRecord("s-$i", "rs-$i", IssueAct.COMMENT, "acme/shop", "1", "a1", false, number = 1, status = IssueChangeStatus.SUCCEEDED, createdAt = 1L, sentAt = 10_000L + i)
    }
    val oldPending = IssueChangeRecord("old-p", "r-old", IssueAct.COMMENT, "acme/shop", "1", "a1", false, number = 1, status = IssueChangeStatus.PENDING_CARD, createdAt = 1L)
    store.setIssueChanges(thread.id) { sent20 + oldPending }
    val blocked = handleIssueCardAction(
      store, thread.id, oldPending.id, IssueCardAction.CONFIRM,
      mask = { { it } },
      now = 20_000L,
      fetchContext = { ctx to GhFailure.NONE },
      runner = { _, _ -> error("must not send past hourly limit") },
    )
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, blocked?.status)

    // Unresolved SENDING / NOT_KNOWN kept even after 250 cancelled records.
    val unresolved = listOf(
      oldPending.copy(id = "u-1", requestId = "ru-1", status = IssueChangeStatus.SENDING),
      oldPending.copy(id = "u-2", requestId = "ru-2", status = IssueChangeStatus.NOT_KNOWN),
    )
    val cancelled = (1..250).map { i ->
      oldPending.copy(id = "c-$i", requestId = "rc-$i", status = IssueChangeStatus.CANCELLED)
    }
    val bounded = boundIssueChanges(unresolved + cancelled, max = ISSUE_CHANGES_STORED_MAX)
    assertEquals(ISSUE_CHANGES_STORED_MAX, bounded.size)
    assertTrue(bounded.any { it.id == "u-1" })
    assertTrue(bounded.any { it.id == "u-2" })
  }

  @Test
  fun m1_m2_unclearBoardMoveMessageAndNonArrayCommentsResponse() {
    val base = IssueChangeRecord("m-1", "rm-1", IssueAct.MOVE, "acme/shop", "1", "a1", false, number = 10, boardId = "b1", toColumn = "Done")
    val unclear = executeBoardMoveTwoStep(base, null, "Done", {}, { "item-1" to GhFailure.NONE }, { GhFailure.TIMED_OUT })
    assertEquals(IssueChangeStatus.NOT_KNOWN, unclear.status)
    assertTrue(unclear.resultLine?.contains("could not verify", ignoreCase = true) == true)

    for (badPayload in listOf("{}", "null", "not-json")) {
      val runner: (List<String>) -> Pair<GhCommandOutput?, GhFailure> = { args ->
        val path = args.last()
        when {
          "/comments" in path -> GhCommandOutput(0, badPayload, "") to GhFailure.NONE
          path.endsWith("/issues/1") -> GhCommandOutput(
            0,
            """{"number":1,"title":"Bug","state":"open","user":{"login":"me"},"body":"text","labels":[],"updated_at":"2026-12-24T10:00:00Z"}""",
            "",
          ) to GhFailure.NONE
          else -> null to GhFailure.NOT_FOUND
        }
      }
      val reply = issueReadCall("acme/shop", "me", buildJsonObject { put("number", 1) }, { it }, runner) { true }
      val obj = Json.parseToJsonElement(reply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content).jsonObject
      assertNotNull(obj["comments_error"], "Expected comments_error for payload: $badPayload")
    }
  }

  private fun isError(reply: JsonObject): Boolean = reply["isError"] == JsonPrimitive(true)

  private fun replyText(reply: JsonObject): String =
    reply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content

  @Test
  fun board_fetchBoardsMetaMoveTwoStepAndUnreadableBoardBehavior() {
    val (gh, log) = writeFakeGh("""
      case "${'$'}STDIN_DATA" in
        *projectsV2*)
          echo '{"data":{"repository":{"projectsV2":{"nodes":[{"id":"PVT_1","title":"Main","closed":false,"viewerCanUpdate":true,"owner":{"login":"acme"},"items":{"totalCount":5},"fields":{"nodes":[{"name":"Status","options":[{"name":"Todo"},{"name":"Doing"}]}]}}]}}}}' ;;
        *projectItems*)
          echo '{"data":{"repository":{"issue":{"id":"I_5","projectItems":{"nodes":[]}}},"node":{"fields":{"nodes":[{"id":"FLD_1","name":"Status","options":[{"id":"OPT_TODO","name":"Todo"},{"id":"OPT_DOING","name":"Doing"}]}]}}}}' ;;
        *addProjectV2ItemById*)
          echo '{"data":{"addProjectV2ItemById":{"item":{"id":"ITEM_9"}}}}' ;;
        *updateProjectV2ItemFieldValue*)
          echo '{"data":{"updateProjectV2ItemFieldValue":{"projectV2Item":{"id":"ITEM_9"}}}}' ;;
        *)
          case "$*" in
            *"repos/acme/shop/issues/5/comments"*) echo '{"number":5,"html_url":"https://github.com/acme/shop/issues/5#issuecomment-1"}' ;;
            *"repos/acme/shop/issues/5"*) echo '{"id":5,"number":5,"updated_at":"2026-12-24T12:00:00Z"}' ;;
            *"repos/acme/shop"*) echo '{"id":100,"private":true,"full_name":"acme/shop"}' ;;
            *"user"*) echo '{"id":200,"login":"me"}' ;;
          esac ;;
      esac
    """.trimIndent())
    val runner: (List<String>, String?) -> Pair<GhCommandOutput?, GhFailure> = { args, stdin ->
      runGhWithStdin(args, stdin, executable = gh.toString())
    }

    val (boards, bFail) = fetchGitHubBoards("acme/shop", runner)
    assertEquals(GhFailure.NONE, bFail)
    assertEquals(listOf("PVT_1"), boards.map { it.id })
    assertEquals(listOf("Todo", "Doing"), boards.single().columns)

    val choice = ProjectBoardChoice(boardId = "PVT_1", title = "Main")
    val (meta, mFail) = fetchIssueBoardMeta("acme/shop", 5, choice, runner)
    assertEquals(GhFailure.NONE, mFail)
    assertEquals("FLD_1", meta?.fieldId)
    assertEquals("OPT_DOING", meta?.columnOptionIds?.get("Doing"))

    // executeIssueChangeOnce refuses MOVE (never reaches buildGhChangeCommand).
    val moveBase = IssueChangeRecord("mv-0", "rmv-0", IssueAct.MOVE, "acme/shop", "100", sha256Hex("github.com\u0000200"), false, number = 5, boardId = "PVT_1", toColumn = "Doing")
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, executeIssueChangeOnce(moveBase, null, {}) { _, _ -> error("must not run") }.status)

    // MOVE through handleIssueCardAction routes through executeBoardMoveTwoStep.
    val (store, thread) = makeStore()
    store.update(thread.id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 1L, permissionMode = PermissionMode.SUPERVISED) }
    val ver = issueVersion("2026-12-24T12:00:00Z", "PVT_1", null, "FLD_1", null)
    val mvCard = moveBase.copy(
      expectedVersion = ver,
      contentHash = changeContentHash(IssueAct.MOVE, 5, null, null, emptyList(), "Doing"),
    )
    store.setIssueChanges(thread.id) { listOf(mvCard) }
    val ctx = IssueRepoContext("acme/shop", "100", sha256Hex("github.com\u0000200"), false, currentVersion = ver, boardId = "PVT_1")
    val moved = handleIssueCardAction(
      store, thread.id, mvCard.id, IssueCardAction.CONFIRM,
      mask = { { it } },
      boardMeta = { meta to GhFailure.NONE },
      fetchContext = { ctx to GhFailure.NONE },
      runner = runner,
    )
    assertEquals(IssueChangeStatus.SUCCEEDED, moved?.status)
    val logText = Files.readString(log)
    assertTrue("addProjectV2ItemById" in logText)
    assertTrue("updateProjectV2ItemFieldValue" in logText)

    // When board cannot be read: MOVE is refused, COMMENT goes on.
    val talkHome = Files.createTempDirectory(Path.of("/tmp"), "j3ib")
    val talkStore = ThreadStore(talkHome.resolve("threads"))
    val t2 = talkStore.create("/proj", "claude", null, "t2", permissionMode = PermissionMode.FULL_ACCESS)
    talkStore.update(t2.id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 1L) }
    val talk = TalkService(
      store = talkStore,
      home = talkHome,
      agentName = { "Claude" },
      deliverer = { _, _, _, _, _ -> false },
      levels = { Level.OFF },
      browserTurn = { 1L },
      waitRepo = { "acme/shop" },
      projectBoardChoice = { choice },
      issuesEnabled = true,
      issueRunner = { args, stdin ->
        if (stdin?.contains("projectItems") == true) null to GhFailure.FORBIDDEN
        else runner(args, stdin)
      },
    )
    try {
      val tools = talk.toolsFor(t2)!!
      val gen = talk.generationOf(t2.id)!!
      val facts = talk.facts(t2.id)!!
      val mvDenied = talk.issues(facts, TOOL_ISSUE_CHANGE, buildJsonObject {
        put("act", "move"); put("number", 5); put("column", "Doing"); put("version", ver); put("request_id", "mv-fail")
      }, gen)
      assertTrue(isError(mvDenied))
      val commentOk = talk.issues(facts, TOOL_ISSUE_CHANGE, buildJsonObject {
        put("act", "comment"); put("number", 5); put("body", "still works"); put("request_id", "c-ok")
      }, gen)
      assertFalse(isError(commentOk), replyText(commentOk))
      tools.release()
    }
    finally {
      talk.close()
      talkHome.toFile().deleteRecursively()
    }
  }

  @Test
  fun settings_setProjectBoardRevokesGrantsForProjectThreadsOnly() {
    val storeDir = tempDir.resolve("grants-store-${System.nanoTime()}")
    val store = ThreadStore(storeDir)
    val tProjA1 = store.create("/projA", "claude", null, "a1")
    val tProjA2 = store.create("/projA", "claude", null, "a2")
    val tProjB = store.create("/projB", "claude", null, "b1")
    val grant = IssueAutoGrant("1", "a1", isPublic = false)
    store.setIssueAutoGrant(tProjA1.id, grant)
    store.setIssueAutoGrant(tProjA2.id, grant)
    store.setIssueAutoGrant(tProjB.id, grant)

    val settingsFile = tempDir.resolve("settings-${System.nanoTime()}.json")
    val settings = J3Settings(settingsFile)
    settings.setProjectBoard("/projA", ProjectBoardChoice(boardId = "PVT_1", title = "Main")) { proj ->
      store.clearProjectIssueGrants(proj)
    }
    assertNull(store.get(tProjA1.id)!!.issueAutoGrant)
    assertNull(store.get(tProjA2.id)!!.issueAutoGrant)
    assertNotNull(store.get(tProjB.id)!!.issueAutoGrant)

    val reloaded = J3Settings(settingsFile).also { it.load() }
    assertEquals("PVT_1", reloaded.values.value.projectBoards["/projA"]?.boardId)

    // Removing the board choice also revokes grants AND stays removed after reload.
    store.setIssueAutoGrant(tProjA1.id, grant)
    settings.setProjectBoard("/projA", null) { proj -> store.clearProjectIssueGrants(proj) }
    assertNull(store.get(tProjA1.id)!!.issueAutoGrant)
    assertNull(settings.values.value.projectBoards["/projA"])
    val reloadedAfterRemove = J3Settings(settingsFile).also { it.load() }
    assertNull(reloadedAfterRemove.values.value.projectBoards["/projA"])
  }

  @Test
  fun agentSentence_returnsOneShortSentenceForEveryTerminalState() {
    val base = IssueChangeRecord("id", "r1", IssueAct.COMMENT, "acme/shop", "1", "a1", false, number = 42)
    assertNull(issueChangeAgentSentence(base.copy(status = IssueChangeStatus.PENDING_CARD)))
    assertNull(issueChangeAgentSentence(base.copy(status = IssueChangeStatus.SENDING)))
    assertEquals(
      "Posted: Commented on #42 (https://github.com/acme/shop/issues/42#issuecomment-1).",
      issueChangeAgentSentence(base.copy(status = IssueChangeStatus.SUCCEEDED, url = "https://github.com/acme/shop/issues/42#issuecomment-1")),
    )
    assertEquals(
      "Not posted because This thread is in Plan mode now.",
      issueChangeAgentSentence(base.copy(status = IssueChangeStatus.FAILED_NOT_SENT, resultLine = "Not posted. This thread is in Plan mode now.")),
    )
    assertEquals(
      "Not known whether #42 was posted on acme/shop: look first.",
      issueChangeAgentSentence(base.copy(status = IssueChangeStatus.NOT_KNOWN)),
    )
    assertEquals(
      "Cancelled by the user; nothing was posted.",
      issueChangeAgentSentence(base.copy(status = IssueChangeStatus.CANCELLED)),
    )
    assertEquals(
      "Not posted because j3 was closed.",
      issueChangeAgentSentence(base.copy(status = IssueChangeStatus.CANCELLED, resultLine = "Not posted. j3 was closed.")),
    )
  }

  @Test
  fun endToEnd_talkServiceIssuesConcurrencyPlanSwitchGenerationChangeGrantAndRateLimit() {
    val (gh, log) = writeFakeGh("""
      case "$*" in
        *"-X POST repos/acme/shop/issues/1/comments"*)
          echo '{"number":1,"html_url":"https://github.com/acme/shop/issues/1#issuecomment-1"}' ;;
        *"repos/acme/shop"*)
          echo '{"id":10,"private":true,"full_name":"acme/shop"}' ;;
        *"user"*)
          echo '{"id":20,"login":"me"}' ;;
      esac
    """.trimIndent())
    val talkHome = Files.createTempDirectory(Path.of("/tmp"), "j3ie")
    val store = ThreadStore(talkHome.resolve("threads"))
    val thread = store.create("/proj", "claude", null, "t", permissionMode = PermissionMode.FULL_ACCESS)
    store.update(thread.id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 1L) }

    val holdRepo = java.util.concurrent.atomic.AtomicReference<Pair<CountDownLatch, CountDownLatch>?>(null)
    val talk = TalkService(
      store = store,
      home = talkHome,
      agentName = { "Claude" },
      deliverer = { _, _, _, _, _ -> false },
      levels = { Level.OFF },
      browserTurn = { 1L },
      waitRepo = { "acme/shop" },
      issuesEnabled = true,
      issueRunner = { args, stdin ->
        val latches = holdRepo.get()
        if (latches != null && args.last() == "repos/acme/shop") {
          latches.first.countDown()
          latches.second.await(5, TimeUnit.SECONDS)
        }
        runGhWithStdin(args, stdin, executable = gh.toString())
      },
    )
    try {
      val tools = talk.toolsFor(thread)!!
      val gen1 = talk.generationOf(thread.id)!!
      val facts = talk.facts(thread.id)!!
      fun postCount(): Int =
        if (!Files.exists(log)) 0 else Files.readAllLines(log).count { "-X POST repos/acme/shop/issues/1/comments" in it }

      // 1. Two concurrent calls with the same request_id post ONCE.
      val dupArgs = buildJsonObject {
        put("act", "comment"); put("number", 1); put("body", "once only"); put("request_id", "same-id")
      }
      val start = CountDownLatch(1)
      val pool = Executors.newFixedThreadPool(2)
      try {
        val f1 = pool.submit<JsonObject> { start.await(5, TimeUnit.SECONDS); talk.issues(facts, TOOL_ISSUE_CHANGE, dupArgs, gen1) }
        val f2 = pool.submit<JsonObject> { start.await(5, TimeUnit.SECONDS); talk.issues(facts, TOOL_ISSUE_CHANGE, dupArgs, gen1) }
        start.countDown()
        assertFalse(isError(f1.get(5, TimeUnit.SECONDS)))
        assertFalse(isError(f2.get(5, TimeUnit.SECONDS)))
        assertEquals(1, postCount())

        // 2. Mode switches to PLAN while gh is held -> 0 new mutations.
        val enteredPlan = CountDownLatch(1)
        val releasePlan = CountDownLatch(1)
        holdRepo.set(enteredPlan to releasePlan)
        val planCall = pool.submit<JsonObject> {
          talk.issues(facts, TOOL_ISSUE_CHANGE, buildJsonObject {
            put("act", "comment"); put("number", 1); put("body", "blocked by plan"); put("request_id", "plan-race")
          }, gen1)
        }
        assertTrue(enteredPlan.await(5, TimeUnit.SECONDS))
        store.update(thread.id) { it.copy(permissionMode = PermissionMode.PLAN) }
        releasePlan.countDown()
        assertTrue(isError(planCall.get(5, TimeUnit.SECONDS)))
        assertEquals(1, postCount())
        store.update(thread.id) { it.copy(permissionMode = PermissionMode.FULL_ACCESS) }

        // 3. Socket generation changes while gh is held -> 0 new mutations.
        val enteredGen = CountDownLatch(1)
        val releaseGen = CountDownLatch(1)
        holdRepo.set(enteredGen to releaseGen)
        val genCall = pool.submit<JsonObject> {
          talk.issues(facts, TOOL_ISSUE_CHANGE, buildJsonObject {
            put("act", "comment"); put("number", 1); put("body", "blocked by gen"); put("request_id", "gen-race")
          }, gen1)
        }
        assertTrue(enteredGen.await(5, TimeUnit.SECONDS))
        val renewed = tools.renew!!.invoke()!!
        releaseGen.countDown()
        assertTrue(isError(genCall.get(5, TimeUnit.SECONDS)))
        assertEquals(1, postCount())
        holdRepo.set(null)
        val gen2 = talk.generationOf(thread.id)!!

        // 4. Supervised WITH a valid grant posts without a card.
        store.update(thread.id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
        store.setIssueAutoGrant(thread.id, IssueAutoGrant("10", sha256Hex("github.com\u000020"), isPublic = false))
        val grantReply = talk.issues(facts, TOOL_ISSUE_CHANGE, buildJsonObject {
          put("act", "comment"); put("number", 1); put("body", "via grant"); put("request_id", "grant-ok")
        }, gen2)
        assertFalse(isError(grantReply), replyText(grantReply))
        assertTrue("succeeded" in replyText(grantReply))
        assertEquals(2, postCount())

        // 5. 18 more changes hit 20 total; change #21 is refused.
        for (i in 3..ISSUE_CHANGES_PER_HOUR) {
          val okReply = talk.issues(facts, TOOL_ISSUE_CHANGE, buildJsonObject {
            put("act", "comment"); put("number", 1); put("body", "msg $i"); put("request_id", "r-$i")
          }, gen2)
          assertFalse(isError(okReply), "Call $i failed: ${replyText(okReply)}")
        }
        assertEquals(ISSUE_CHANGES_PER_HOUR, postCount())
        val refused21 = talk.issues(facts, TOOL_ISSUE_CHANGE, buildJsonObject {
          put("act", "comment"); put("number", 1); put("body", "msg 21"); put("request_id", "r-21")
        }, gen2)
        assertTrue(isError(refused21), replyText(refused21))
        assertEquals(ISSUE_CHANGES_PER_HOUR, postCount())
        renewed.release()
      }
      finally {
        pool.shutdownNow()
      }
    }
    finally {
      talk.close()
      talkHome.toFile().deleteRecursively()
    }
  }

  @Test
  fun codexFixes_c1_c2_i1_i2_i3_m1_boardSafetyAndReadToMoveWorkflow() {
    // C1: mismatched boardId, changed column, and secret in column are refused before calling gh.
    val mv = IssueChangeRecord(
      id = "c1-mv", requestId = "c1-r", act = IssueAct.MOVE, repo = "acme/shop",
      repoId = "100", accountHash = "a1", isPublic = false, number = 5,
      boardId = "PVT_A", toColumn = "Doing",
      contentHash = changeContentHash(IssueAct.MOVE, 5, null, null, emptyList(), "Doing"),
    )
    val metaA = IssueBoardMeta(boardId = "PVT_A", fieldId = "FLD_1", columnOptionIds = mapOf("Doing" to "OPT_D", "Done" to "OPT_X"), issueNodeId = "I_5")
    val metaB = metaA.copy(boardId = "PVT_B")
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, executeBoardMoveRecord(mv, metaB, "Doing", {}) { _, _ -> error("must not run") }.status)
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, executeBoardMoveRecord(mv, metaA, "Done", {}) { _, _ -> error("must not run") }.status)
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, executeBoardMoveRecord(mv, metaA, "Doing", {}, mask = { it.replace("Doing", "[secret]") }) { _, _ -> error("must not run") }.status)

    // C2: stillAllowed refusing after addCard succeeds preserves stepOneDone=true and skips moveCard.
    var moveCalled = false
    var step = 0
    val partial = executeBoardMoveTwoStep(
      record = mv, existingItemId = null, targetColumn = "Doing", persist = {},
      addCard = { step = 1; "ITEM_1" to GhFailure.NONE },
      moveCard = { moveCalled = true; GhFailure.NONE },
      stillAllowed = { if (step == 1) "This thread is in Plan mode now." else null },
    )
    assertTrue(partial.stepOneDone)
    assertEquals(IssueChangeStatus.FAILED_NOT_SENT, partial.status)
    assertFalse(moveCalled)

    // M1: partial MOVE sentences preserve stepOneDone.
    assertEquals(
      "#5 was added to the board, but not moved to Doing.",
      issueChangeAgentSentence(partial),
    )
    assertEquals(
      "#5 is on the board now, but not known whether it moved to Doing: look first.",
      issueChangeAgentSentence(partial.copy(status = IssueChangeStatus.NOT_KNOWN)),
    )

    // I3: GraphQL response containing "errors" alongside "data" is rejected.
    val (errBoards, errFail) = fetchGitHubBoards("acme/shop") { _, _ ->
      GhCommandOutput(0, """{"data":{"repository":{"projectsV2":{"nodes":[]}}},"errors":[{"message":"forbidden"}]}""", "") to GhFailure.NONE
    }
    assertTrue(errBoards.isEmpty())
    assertEquals(GhFailure.FORBIDDEN, errFail)

    // I3: Mismatched updated item id becomes NOT_KNOWN.
    val mismatchMove = executeBoardMoveRecord(
      mv, metaA.copy(cardId = "ITEM_EXPECTED"), "Doing", {},
    ) { _, _ ->
      GhCommandOutput(0, """{"data":{"updateProjectV2ItemFieldValue":{"projectV2Item":{"id":"ITEM_OTHER"}}}}""", "") to GhFailure.NONE
    }
    assertEquals(IssueChangeStatus.NOT_KNOWN, mismatchMove.status)

    // I1 & I5: issue_read returns version -> passed directly to TalkService.issues(MOVE) -> 1 add + 1 update!
    val (gh, log) = writeFakeGh("""
      case "${'$'}STDIN_DATA" in
        *projectItems*)
          echo '{"data":{"repository":{"issue":{"id":"I_5","projectItems":{"nodes":[]}}},"node":{"fields":{"nodes":[{"id":"FLD_1","name":"Status","options":[{"id":"OPT_D","name":"Doing"}]}]}}}}' ;;
        *addProjectV2ItemById*)
          echo '{"data":{"addProjectV2ItemById":{"item":{"id":"ITEM_5"}}}}' ;;
        *updateProjectV2ItemFieldValue*)
          echo '{"data":{"updateProjectV2ItemFieldValue":{"projectV2Item":{"id":"ITEM_5"}}}}' ;;
        *)
          case "$*" in
            *"repos/acme/shop/issues/5/comments"*) echo '[]' ;;
            *"repos/acme/shop/issues/5"*) echo '{"id":5,"number":5,"title":"T","state":"open","user":{"login":"me"},"body":"b","labels":[],"updated_at":"2026-12-24T12:00:00Z"}' ;;
            *"repos/acme/shop"*) echo '{"id":100,"private":true,"full_name":"acme/shop"}' ;;
            *"user"*) echo '{"id":200,"login":"me"}' ;;
          esac ;;
      esac
    """.trimIndent())
    val talkHome = Files.createTempDirectory(Path.of("/tmp"), "j3im")
    val talkStore = ThreadStore(talkHome.resolve("threads"))
    val t = talkStore.create("/proj", "claude", null, "t", permissionMode = PermissionMode.FULL_ACCESS)
    talkStore.update(t.id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 1L) }
    val choice = ProjectBoardChoice(boardId = "PVT_A", title = "Main")
    val talk = TalkService(
      store = talkStore, home = talkHome, agentName = { "Claude" }, deliverer = { _, _, _, _, _ -> false },
      levels = { Level.OFF }, browserTurn = { 1L }, waitRepo = { "acme/shop" },
      projectBoardChoice = { choice }, issuesEnabled = true,
      issueRunner = { args, stdin -> runGhWithStdin(args, stdin, executable = gh.toString()) },
    )
    try {
      val tools = talk.toolsFor(t)!!
      val gen = talk.generationOf(t.id)!!
      val facts = talk.facts(t.id)!!
      val readReply = talk.issues(facts, TOOL_ISSUE_READ, buildJsonObject { put("number", 5) }, gen)
      assertFalse(isError(readReply), replyText(readReply))
      val readVersion = Json.parseToJsonElement(replyText(readReply)).jsonObject.getValue("version").jsonPrimitive.content
      val moveReply = talk.issues(facts, TOOL_ISSUE_CHANGE, buildJsonObject {
        put("act", "move"); put("number", 5); put("column", "Doing"); put("version", readVersion); put("request_id", "mv-real-ver")
      }, gen)
      assertFalse(isError(moveReply), replyText(moveReply))
      assertTrue("succeeded" in replyText(moveReply))
      val logLines = Files.readAllLines(log)
      assertEquals(1, logLines.count { "addProjectV2ItemById" in it })
      assertEquals(1, logLines.count { "updateProjectV2ItemFieldValue" in it })
      tools.release()
    }
    finally {
      talk.close()
      talkHome.toFile().deleteRecursively()
    }
  }

  @Test
  fun boardDiscovery_filtersDedupesToleratesPartialFailureAndBatchesColumnsAndTwoPartVersion() {
    // 1. fetchGitHubBoards queries repo, org, and viewer; filters closed/read-only; dedupes; tolerates one failure.
    val (boards, bFail) = fetchGitHubBoards("acme/shop") { _, stdin ->
      when {
        stdin?.contains("repository(") == true -> GhCommandOutput(
          0,
          """{"data":{"repository":{"projectsV2":{"nodes":[
            {"id":"PVT_LINKED","title":"Linked","closed":false,"viewerCanUpdate":true,"owner":{"login":"acme"},"items":{"totalCount":2},"fields":{"nodes":[{"name":"Status","options":[{"name":"Todo"}]}]}},
            {"id":"PVT_CLOSED","title":"Closed","closed":true,"viewerCanUpdate":true,"owner":{"login":"acme"},"items":{"totalCount":0},"fields":{"nodes":[]}},
            {"id":"PVT_RO","title":"ReadOnly","closed":false,"viewerCanUpdate":false,"owner":{"login":"acme"},"items":{"totalCount":0},"fields":{"nodes":[]}}
          ]}}}}""",
          "",
        ) to GhFailure.NONE
        stdin?.contains("organization(") == true -> null to GhFailure.NOT_FOUND
        stdin?.contains("viewer {") == true -> GhCommandOutput(
          0,
          """{"data":{"viewer":{"projectsV2":{"nodes":[
            {"id":"PVT_LINKED","title":"Linked dup","closed":false,"viewerCanUpdate":true,"owner":{"login":"acme"},"items":{"totalCount":2},"fields":{"nodes":[]}},
            {"id":"PVT_VIEWER","title":"Personal","closed":false,"viewerCanUpdate":true,"owner":{"login":"me"},"items":{"totalCount":3},"fields":{"nodes":[]}}
          ]}}}}""",
          "",
        ) to GhFailure.NONE
        else -> null to GhFailure.OTHER
      }
    }
    assertEquals(GhFailure.NONE, bFail)
    assertEquals(listOf("PVT_LINKED", "PVT_VIEWER"), boards.map { it.id })
    assertTrue(boards[0].linkedToRepo)
    assertFalse(boards[1].linkedToRepo)

    // 2. hasNextPage=true with missing item/Status returns GhFailure.OTHER instead of pretending absent.
    val (missingItem, missItemFail) = fetchIssueBoardMeta("acme/shop", 5, ProjectBoardChoice("PVT_A", "Main")) { _, _ ->
      GhCommandOutput(
        0,
        """{"data":{"repository":{"issue":{"id":"I_5","projectItems":{"pageInfo":{"hasNextPage":true},"nodes":[]}}},"node":{"fields":{"pageInfo":{"hasNextPage":false},"nodes":[{"id":"F1","name":"Status","options":[{"id":"O1","name":"Todo"}]}]}}}}""",
        "",
      ) to GhFailure.NONE
    }
    assertNull(missingItem)
    assertEquals(GhFailure.OTHER, missItemFail)

    val (missingStatus, missStatusFail) = fetchIssueBoardMeta("acme/shop", 5, ProjectBoardChoice("PVT_A", "Main")) { _, _ ->
      GhCommandOutput(
        0,
        """{"data":{"repository":{"issue":{"id":"I_5","projectItems":{"pageInfo":{"hasNextPage":false},"nodes":[]}}},"node":{"fields":{"pageInfo":{"hasNextPage":true},"nodes":[]}}}}""",
        "",
      ) to GhFailure.NONE
    }
    assertNull(missingStatus)
    assertEquals(GhFailure.OTHER, missStatusFail)

    // 3. issue_list reads columns in ONE batch GraphQL query (0 when no board chosen).
    var graphqlCalls = 0
    val batchRunner: (List<String>, String?) -> Pair<GhCommandOutput?, GhFailure> = { _, stdin ->
      graphqlCalls++
      assertTrue(stdin?.contains("i_1: issue(number: 1)") == true && stdin.contains("i_2: issue(number: 2)"))
      GhCommandOutput(
        0,
        """{"data":{"repository":{"i_1":{"projectItems":{"nodes":[{"project":{"id":"PVT_A"},"fieldValueByName":{"name":"Todo"}}]}},"i_2":{"projectItems":{"nodes":[{"project":{"id":"PVT_A"},"fieldValueByName":{"name":"Doing"}}]}}}}}""",
        "",
      ) to GhFailure.NONE
    }
    val (noBoardCols, _) = fetchIssuesBoardColumns("acme/shop", listOf(1, 2), null, batchRunner)
    assertTrue(noBoardCols.isEmpty())
    assertEquals(0, graphqlCalls)
    val (cols, cFail) = fetchIssuesBoardColumns("acme/shop", listOf(1, 2), ProjectBoardChoice("PVT_A", "Main"), batchRunner)
    assertEquals(GhFailure.NONE, cFail)
    assertEquals(mapOf(1 to "Todo", 2 to "Doing"), cols)
    assertEquals(1, graphqlCalls)

    // 4. Two-part version: same timestamp + different column -> EDIT accepts, MOVE rejects; changed timestamp -> both reject.
    val verWithBoard = issueVersion("2026-12-24T12:00:00Z", "PVT_A", "ITEM_1", "FLD_1", "Todo")
    val verOtherCol = issueVersion("2026-12-24T12:00:00Z", "PVT_A", "ITEM_1", "FLD_1", "Doing")
    val verOtherTime = issueVersion("2026-12-24T12:05:00Z", "PVT_A", "ITEM_1", "FLD_1", "Todo")
    assertEquals(32, verWithBoard.length)
    val editRec = IssueChangeRecord("e1", "re1", IssueAct.EDIT, "acme/shop", "100", "a1", false, number = 5, title = "New", expectedVersion = verWithBoard)
    val moveRec = IssueChangeRecord("m1", "rm1", IssueAct.MOVE, "acme/shop", "100", "a1", false, number = 5, boardId = "PVT_A", toColumn = "Doing", expectedVersion = verWithBoard)
    assertNull(revalidateBeforeSend(editRec, PermissionMode.FULL_ACCESS, IssueRepoContext("acme/shop", "100", "a1", false, currentVersion = verOtherCol, boardId = "PVT_A"), userPressedCard = false))
    assertNotNull(revalidateBeforeSend(moveRec, PermissionMode.FULL_ACCESS, IssueRepoContext("acme/shop", "100", "a1", false, currentVersion = verOtherCol, boardId = "PVT_A"), userPressedCard = false))
    assertNotNull(revalidateBeforeSend(editRec, PermissionMode.FULL_ACCESS, IssueRepoContext("acme/shop", "100", "a1", false, currentVersion = verOtherTime, boardId = "PVT_A"), userPressedCard = false))
    assertNotNull(revalidateBeforeSend(moveRec, PermissionMode.FULL_ACCESS, IssueRepoContext("acme/shop", "100", "a1", false, currentVersion = verOtherTime, boardId = "PVT_A"), userPressedCard = false))

    // 5. Batch column failure reports error when filtering by column, and sets columns_error when unfiltered.
    val listRunner: (List<String>) -> Pair<GhCommandOutput?, GhFailure> = {
      GhCommandOutput(0, """[{"number":1,"title":"Bug","state":"open","labels":[],"updated_at":"2026-12-24T10:00:00Z"}]""", "") to GhFailure.NONE
    }
    assertTrue(isError(issueListCall("acme/shop", buildJsonObject { put("column", "Todo") }, { it }, listRunner, columnsFor = { emptyMap<Int, String>() to GhFailure.FORBIDDEN }) { true }))
    val unfiltered = issueListCall("acme/shop", JsonObject(emptyMap()), { it }, listRunner, columnsFor = { emptyMap<Int, String>() to GhFailure.FORBIDDEN }) { true }
    assertFalse(isError(unfiltered))
    assertNotNull(Json.parseToJsonElement(replyText(unfiltered)).jsonObject["columns_error"])
  }
}
