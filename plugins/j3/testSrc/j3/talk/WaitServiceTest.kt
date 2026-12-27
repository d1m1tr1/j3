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

        // `Stop waiting` of the user writes a PASSIVE_NOTE (starts no turn), and the line in the chat.
        assertEquals(waitId, stopWait(store, id, waitId, 6_000L, byUser = true)?.id)
        val msg = store.get(id)!!.durableMessages.single()
        assertEquals(DurableKind.PASSIVE_NOTE, msg.kind)
        assertTrue("You stopped waiting for run 100." in msg.text, msg.text)
        fun lines() = store.transcript(id).filterIsInstance<j3.threads.TranscriptItem.Notice>().filter { it.waitEnd != null }.map { it.text }
        assertEquals(listOf("You stopped waiting for run 100."), lines())
        // The agent that stops one itself is told nothing, and the chat does not say that the user did.
        val second = store.get(id)!!.waits.first { it.outcome == null }.id
        assertEquals(JsonPrimitive(true), ok(stopWaitingCall(store, id, buildJsonObject { put("id", second) }, 6_500L))["stopped"])
        assertEquals(1, store.get(id)!!.durableMessages.size)
        assertEquals(1, lines().size)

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

  @Test
  fun `a wait goes on after j3 was closed, says for how long, and its end is one line in the chat`() = j3.withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "worker", null, "T").id
    store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 1L) }
    val runs = { _: String, _: WaitKind, _: String, _: String? -> WaitProbe.StillRunning("1", "https://github.com/acme/shop/actions/runs/7", "release.yml") }
    waitForCall(store, id, buildJsonObject { put("kind", "run"); put("id", "7") }, "acme/shop", runs, 0L) { true }
    val min = 60_000L
    fun wait() = store.get(id)!!.waits.single()
    fun live(at: Long) = waitLiveWords(wait(), at) { "14:32" }
    fun lines() = store.transcript(id).filterIsInstance<j3.threads.TranscriptItem.Notice>().filter { it.waitEnd != null }.map { it.text }
    assertEquals("Waiting for release.yml on GitHub · 4m · at most 1h", live(4 * min))
    pollWaitsOnce(store, runs, 18 * min)
    // Asleep, and not closed: nothing is said of it.
    pollWaitsOnce(store, runs, 20 * min)
    assertEquals(0L, wait().closedMs)
    pollWaitsOnce(store, runs, 40 * min, afterStart = true)
    assertEquals("Waiting for release.yml · 40m · j3 was closed for 20m", live(40 * min))
    pollWaitsOnce(store, { _, _, _, _ -> WaitProbe.NetworkError }, 41 * min)
    assertEquals("Waiting for release.yml. GitHub cannot be reached since 14:32.", live(42 * min))
    assertEquals(41 * min, wait().lastErrorAt)
    pollWaitsOnce(store, { _, _, _, _ -> WaitProbe.Completed(WaitOutcome.FAILED, null, listOf("macOS tests"), 1, 7) }, 45 * min)
    assertEquals(listOf("release.yml failed · 1 of 7 jobs · 45m"), lines())
    val told = store.get(id)!!.durableMessages.single().text
    assertTrue("Failed, as GitHub names them: macOS tests" in told && "Link: https://github.com/acme/shop/actions/runs/7" in told, told)
    pollWaitsOnce(store, { _, _, _, _ -> error("it has ended") }, 50 * min)
    assertEquals(1, lines().size)
  }

  @Test
  fun `each end has its words, and one that came while j3 was closed says that`() = j3.withTempHome {
    val hour = 3_600_000L
    fun ends(kind: WaitKind, outcome: WaitOutcome, target: String = "45", name: String? = null, closed: Boolean = false) =
      waitEndWords(ThreadWait("w", kind, target, "acme/shop", "b", 0L, hour, outcome, name = name, endedAt = 12 * 60_000L, whileClosed = closed))
    assertEquals("release.yml passed · 12m", ends(WaitKind.RUN, WaitOutcome.PASSED, name = "release.yml"))
    assertEquals("run 45 passed while j3 was closed", ends(WaitKind.RUN, WaitOutcome.PASSED, closed = true))
    assertEquals("The checks of PR #45 failed · 12m", ends(WaitKind.CHECKS, WaitOutcome.FAILED))
    assertEquals("release.yml was cancelled on GitHub · 12m", ends(WaitKind.RUN, WaitOutcome.CANCELLED, name = "release.yml"))
    assertEquals("release.yml was started again on GitHub. j3 stopped waiting.", ends(WaitKind.RUN, WaitOutcome.RERUN, name = "release.yml"))
    assertEquals("PR #45 has a new commit. j3 stopped waiting.", ends(WaitKind.CHECKS, WaitOutcome.NEW_COMMIT))
    assertEquals("It is not known how release.yml ended. j3 stopped waiting.", ends(WaitKind.RUN, WaitOutcome.NOT_KNOWN, name = "release.yml"))
    assertEquals("release.yml has not ended after 1h. j3 stopped waiting.", ends(WaitKind.RUN, WaitOutcome.TIMED_OUT, name = "release.yml"))
    assertEquals("The release 0.1.8 is there · 12m", ends(WaitKind.RELEASE, WaitOutcome.PASSED, "0.1.8"))
    // Looked at again by the next j3.
    val store = ThreadStore()
    val id = store.create("/repo", "worker", null, "T").id
    store.update(id) { it.copy(waits = listOf(ThreadWait("w", WaitKind.RUN, "7", "acme/shop", "1", 0L, hour, name = "release.yml", checkedAt = 60_000L))) }
    pollWaitsOnce(store, { _, _, _, _ -> WaitProbe.Completed(WaitOutcome.PASSED) }, 30 * 60_000L, afterStart = true)
    assertTrue("release.yml passed while j3 was closed" in store.get(id)!!.durableMessages.single().text)
  }

  @Test
  fun `a settled thread waits for nothing more, and is told nothing`() = j3.withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "worker", null, "T").id
    store.update(id) { it.copy(state = ThreadState.SETTLED, waits = listOf(ThreadWait("w", WaitKind.RUN, "7", "acme/shop", "1", 0L, 60_000L))) }
    pollWaitsOnce(store, { _, _, _, _ -> error("nobody waits") }, 30_000L)
    assertEquals(WaitOutcome.STOPPED, store.get(id)!!.waits.single().outcome)
    assertTrue(store.get(id)!!.durableMessages.isEmpty() && store.transcript(id).isEmpty())
  }

  @Test
  fun `Codex on e4e42a95e2d4 - what the agent stopped while GitHub was asked is not told to it`() = j3.withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "worker", null, "T").id
    store.update(id) { it.copy(waits = listOf(ThreadWait("w", WaitKind.RUN, "7", "acme/shop", "1", 0L, 60_000L, name = "release.yml"))) }
    pollWaitsOnce(store, { _, _, _, _ ->
      stopWait(store, id, "w", 10_000L, byUser = false)
      WaitProbe.Completed(WaitOutcome.PASSED)
    }, 30_000L)
    assertEquals(WaitOutcome.STOPPED, store.get(id)!!.waits.single().outcome)
    assertTrue(store.get(id)!!.durableMessages.isEmpty(), "${store.get(id)!!.durableMessages}")
    assertTrue(store.transcript(id).isEmpty(), "${store.transcript(id)}")
  }

  @Test
  fun `Codex on d5d3d6109f26 - the chat never shows an end that did not count, and a line that j3 did not get to write comes after a start`() = j3.withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "worker", null, "T").id
    val said = ArrayList<String>()
    store.onItem = { _, _, now -> said += (now as j3.threads.TranscriptItem.Notice).text }
    store.update(id) { it.copy(waits = listOf(ThreadWait("w", WaitKind.RUN, "7", "acme/shop", "1", 0L, 60_000L, name = "release.yml"))) }
    pollWaitsOnce(store, { _, _, _, _ -> stopWait(store, id, "w", 10_000L, byUser = false); WaitProbe.Completed(WaitOutcome.PASSED) }, 30_000L)
    assertEquals(emptyList<String>(), said)
    // j3 ended after the end counted, and before anything was said of it.
    store.update(id) { it.copy(waits = listOf(ThreadWait("v", WaitKind.RUN, "8", "acme/shop", "1", 0L, 60_000L, WaitOutcome.PASSED, name = "release.yml", endedAt = 60_000L))) }
    pollWaitsOnce(store, { _, _, _, _ -> error("it ended") }, 90_000L)
    assertEquals(listOf("wait-v"), store.get(id)!!.durableMessages.map { it.id })
    assertEquals(listOf("release.yml passed"), said.map { it.substringBefore(" · ") })
    // On the disk: another store reads it.
    assertEquals(1, ThreadStore().transcript(id).size)
  }

  @Test
  fun `each target has a time of its own - one that cannot be reached holds up no other`() = j3.withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "worker", null, "T").id
    store.update(id) { it.copy(waits = listOf(
      ThreadWait("r", WaitKind.RELEASE, "v1", "acme/shop", "v1", 0L, 60 * 60_000L), ThreadWait("a", WaitKind.RUN, "7", "acme/shop", "1", 0L, 60 * 60_000L), ThreadWait("b", WaitKind.RUN, "8", "acme/shop", "1", 0L, 100_000L),
    )) }
    val times = PollTimes()
    val asked = LinkedHashMap<String, ArrayList<Long>>()
    var now = 0L
    repeat(20) {
      val due = times.next(store, now)!!
      assertTrue(due >= now)
      now = due
      pollWaitsOnce(store, { _, _, target, _ ->
        asked.getOrPut(target) { ArrayList() } += now
        if (target == "8") WaitProbe.NetworkError else WaitProbe.StillRunning("1")
      }, now, times = times)
    }
    val every = nextPollDelayMs(WaitKind.RUN, 0)
    assertEquals(setOf(every), asked.getValue("7").zipWithNext { a, b -> b - a }.toSet())
    assertEquals(setOf(nextPollDelayMs(WaitKind.RELEASE, 0)), asked.getValue("v1").zipWithNext { a, b -> b - a }.toSet())
    // The one that failed is asked less often, and still at its end.
    assertEquals(100_000L, asked.getValue("8").last())
    assertEquals(WaitOutcome.NOT_KNOWN, store.get(id)!!.waits.last().outcome)
  }

  @Test
  fun `a wait does not move its thread in the list, does not make it unread and leaves a planned Continue at reset`() = j3.withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "worker", null, "Waits").id
    store.update(id) { it.copy(waits = listOf(ThreadWait("w", WaitKind.RUN, "7", "acme/shop", "1", 0L, 60_000L), ThreadWait("v", WaitKind.RUN, "8", "acme/shop", "1", 0L, 60_000L))) }
    // The list goes by the millisecond: the other thread is a newer one also on a fast computer.
    Thread.sleep(5)
    val other = store.create("/repo", "worker", null, "Newer").id
    store.setContinueAt(id, 9_999_999_999L)
    val before = store.get(id)!!
    fun same(step: String) {
      val now = store.get(id)!!
      assertEquals(listOf(before.updatedAt, before.finishedAt, before.readAt, before.continueAskedAt), listOf(now.updatedAt, now.finishedAt, now.readAt, now.continueAskedAt), step)
      assertEquals(listOf(other, id), store.list().map { it.id }, step)
      assertEquals(now, ThreadStore().get(id), "$step, on the disk")
    }
    pollWaitsOnce(store, { _, _, _, _ -> WaitProbe.StillRunning("1", name = "release.yml") }, 10_000L)
    assertEquals(10_000L, store.get(id)!!.waits.first().checkedAt)
    same("a look")
    stopWait(store, id, "v", 11_000L, byUser = true)
    same("Stop waiting")
    pollWaitsOnce(store, { _, _, _, _ -> WaitProbe.Completed(WaitOutcome.PASSED) }, 20_000L)
    assertEquals(2, store.get(id)!!.durableMessages.size)
    same("the end")
  }

  @Test
  fun `two threads that wait for the same run get the same end at the same look`() = j3.withTempHome {
    val store = ThreadStore()
    val ids = List(2) { n -> store.create("/repo", "worker", null, "T$n").id.also { id -> store.update(id) { it.copy(waits = listOf(ThreadWait("w$n", WaitKind.RUN, "7", "acme/shop", "1", 0L, 600_000L))) } } }
    var asked = 0
    pollWaitsOnce(store, { _, _, _, _ -> asked++; WaitProbe.Completed(WaitOutcome.PASSED) }, 60_000L, times = PollTimes())
    assertEquals(1, asked)
    assertEquals(listOf(WaitOutcome.PASSED, WaitOutcome.PASSED), ids.map { store.get(it)!!.waits.single().outcome })
  }

  @Test
  fun `Codex on the join - what looks like a secret is no target, and GitHub is not asked`() = j3.withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "worker", null, "T").id
    fun call(kind: String, target: String, mask: (String) -> String = { it }) =
      waitForCall(store, id, buildJsonObject { put("kind", kind); put("id", target) }, "acme/shop", { _, _, _, _ -> error("asked GitHub") }, 1L, mask = mask) { true }
    for (reply in listOf(call("release", "ghp_0123456789abcdefghij"), call("release", "sk-ant-0123456789abcdef"), call("release", "v1-known", mask = { it.replace("known", "…") }), call("run", "abc"), call("checks", "v1"))) {
      denied(reply)
      assertFalse("0123456789" in reply.toString() || "known" in reply.toString(), reply.toString())
    }
    assertTrue(store.get(id)!!.waits.isEmpty())
    // One that is stored all the same is not asked for either, and is not repeated.
    store.note(id) { it.copy(waits = listOf(ThreadWait("w", WaitKind.RELEASE, "ghp_0123456789abcdefghij", "acme/shop", "x", 0L, 600_000L))) }
    pollWaitsOnce(store, { _, _, _, _ -> error("asked GitHub") }, 60_000L)
    assertEquals(WaitOutcome.NOT_KNOWN, store.get(id)!!.waits.single().outcome)
    assertFalse("0123456789" in store.get(id)!!.durableMessages.toString() + store.transcript(id).filterIsInstance<j3.threads.TranscriptItem.Notice>().map { it.text })
  }
}
