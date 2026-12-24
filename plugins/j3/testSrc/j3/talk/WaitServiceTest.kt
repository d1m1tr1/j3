package j3.talk

import j3.checkpoints.jdkFileSystem
import j3.review.ReviewOf
import j3.threads.DurableKind
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.withHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
class WaitServiceTest {
  private fun ok(reply: JsonObject): JsonObject {
    assertEquals(JsonPrimitive(false), reply["isError"], reply.toString())
    return Json.parseToJsonElement(reply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content).jsonObject
  }

  private fun denied(reply: JsonObject) {
    assertEquals(JsonPrimitive(true), reply["isError"], reply.toString())
  }

  @Test
  fun waitForDeduplicatesCapsAtThreeRefusesReviewAndStopsPassively() {
    val home = Files.createTempDirectory(Path.of("/tmp"), "j3wt")
    try {
      withHome(home.toString()) {
        val store = ThreadStore(jdkFileSystem().getPath(home.toString(), "threads"))
        val id = store.create("/repo", "worker", null, "Wait").id
        store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 1L) }

        val probe: (String, WaitKind, String, String?) -> WaitProbe = { _, kind, tid, _ ->
          WaitProbe.StillRunning("bind-$kind-$tid", "https://github.com/acme/shop/$kind/$tid")
        }
        val first = ok(waitForCall(store, id, buildJsonObject { put("kind", "run"); put("id", "100") }, "acme/shop", probe, 1_000L) { true })
        val waitId = first.getValue("id").jsonPrimitive.content
        assertEquals(JsonPrimitive(true), first["waiting"])

        // Same target deduplicates and keeps original end time.
        val dup = ok(waitForCall(store, id, buildJsonObject { put("kind", "run"); put("id", "100"); put("minutes", 120) }, "acme/shop", probe, 2_000L) { true })
        assertEquals(waitId, dup.getValue("id").jsonPrimitive.content)
        assertEquals(first["ends_at_ms"], dup["ends_at_ms"])

        // Second and third allowed; fourth refused.
        ok(waitForCall(store, id, buildJsonObject { put("kind", "checks"); put("id", "45") }, "acme/shop", probe, 3_000L) { true })
        ok(waitForCall(store, id, buildJsonObject { put("kind", "release"); put("id", "v0.1.8") }, "acme/shop", probe, 4_000L) { true })
        denied(waitForCall(store, id, buildJsonObject { put("kind", "run"); put("id", "101") }, "acme/shop", probe, 5_000L) { true })

        // stop_waiting writes a PASSIVE_NOTE (starts no turn).
        val stopped = ok(stopWaitingCall(store, id, buildJsonObject { put("id", waitId) }, 6_000L))
        assertEquals(JsonPrimitive(true), stopped["stopped"])
        val msg = store.get(id)!!.durableMessages.single()
        assertEquals(DurableKind.PASSIVE_NOTE, msg.kind)
        assertTrue("stopped waiting" in msg.text)

        // Review thread refused.
        store.update(id) { it.copy(reviewOf = ReviewOf("other", "Other", "note")) }
        denied(waitForCall(store, id, buildJsonObject { put("kind", "run"); put("id", "999") }, "acme/shop", probe, 7_000L) { true })
      }
    }
    finally {
      home.deleteRecursively()
    }
  }

  @Test
  fun pollSharesProbeHandlesNetworkAuthTimeoutAndRestartRecovery() {
    val home = Files.createTempDirectory(Path.of("/tmp"), "j3wtp")
    try {
      withHome(home.toString()) {
        val store = ThreadStore(jdkFileSystem().getPath(home.toString(), "threads"))
        val t1 = store.create("/repo", "worker", null, "T1").id
        val t2 = store.create("/repo", "worker", null, "T2").id
        val running: (String, WaitKind, String, String?) -> WaitProbe = { _, _, _, _ -> WaitProbe.StillRunning("attempt-1", "https://github.com/acme/shop/actions/runs/77") }
        ok(waitForCall(store, t1, buildJsonObject { put("kind", "run"); put("id", "77"); put("minutes", 1) }, "acme/shop", running, 0L) { true })
        ok(waitForCall(store, t2, buildJsonObject { put("kind", "run"); put("id", "77"); put("minutes", 1) }, "acme/shop", running, 0L) { true })

        // Shared probe across both threads.
        var probeCalls = 0
        pollWaitsOnce(store, { _, _, _, _ -> probeCalls++; WaitProbe.NetworkError }, 10_000L)
        assertEquals(1, probeCalls)
        assertEquals(10_000L, store.get(t1)!!.waits.single().lastErrorAt)
        assertEquals(null, store.get(t1)!!.waits.single().outcome)

        // Timeout asks once more: Completed wins over TIMED_OUT.
        pollWaitsOnce(store, { _, _, _, _ -> WaitProbe.Completed(WaitOutcome.PASSED, "https://github.com/acme/shop/actions/runs/77") }, 61_000L)
        assertEquals(WaitOutcome.PASSED, store.get(t1)!!.waits.single().outcome)
        assertEquals(1, store.get(t1)!!.durableMessages.size)
        assertEquals(1, store.get(t2)!!.durableMessages.size)

        // Restart recovery: outcome saved without messageId gets scheduled on next poll, and secrets are masked.
        val t3 = store.create("/repo", "worker", null, "T3").id
        store.update(t3) {
          it.copy(waits = listOf(ThreadWait(
            "w-rec", WaitKind.RELEASE, "v1.0", "acme/shop", "v1.0", 0L, 60_000L,
            outcome = WaitOutcome.FAILED, messageId = null,
            failedNames = listOf("job ghp_secretwait0123456789abcdefghij"),
          )))
        }
        pollWaitsOnce(store, { _, _, _, _ -> error("must not probe completed wait") }, 70_000L)
        assertEquals(1, store.get(t3)!!.durableMessages.size)
        val recoveredText = store.get(t3)!!.durableMessages.single().text
        assertTrue("failed" in recoveredText)
        assertFalse("ghp_secretwait" in recoveredText, recoveredText)

        // Polling cadence & backoff capped at 5 minutes.
        assertEquals(30_000L, nextPollDelayMs(WaitKind.RUN, 0))
        assertEquals(60_000L, nextPollDelayMs(WaitKind.RELEASE, 0))
        assertEquals(POLL_BACKOFF_MAX_MS, nextPollDelayMs(WaitKind.RUN, 10))
      }
    }
    finally {
      home.deleteRecursively()
    }
  }
}
