package j3.usage

import j3.threads.J3Thread
import j3.threads.ThreadState
import kotlinx.coroutines.async
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AccountUsageTest {
  private val now = 1_800_000_000L

  @Test
  fun `codex's answer gives a limit per window, named by how long the window is`() {
    val json = """{"id":2,"result":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":91,"windowDurationMins":300,"resetsAt":1800002280},
      "secondary":{"usedPercent":30.4,"windowDurationMins":10080,"resetsAt":1800400000},"rateLimitReachedType":null}}}"""
    assertEquals(
      listOf(UsageLimit("five_hour", null, 91.0, 1_800_002_280), UsageLimit("seven_day", null, 30.4, 1_800_400_000)),
      codexLimits(json),
    )
  }

  @Test
  fun `a window of another length keeps its length, and a missing window is left out`() {
    val json = """{"result":{"rateLimits":{"primary":{"usedPercent":10,"windowDurationMins":1440,"resetsAt":1800400000},"secondary":null}}}"""
    assertEquals(listOf(UsageLimit("minutes_1440", null, 10.0, 1_800_400_000)), codexLimits(json))
  }

  @Test
  fun `a reached limit is marked on the window it is about`() {
    val json = """{"result":{"rateLimits":{"primary":{"usedPercent":100,"windowDurationMins":300,"resetsAt":1800002280},"rateLimitReachedType":"primary"}}}"""
    assertEquals("rejected", codexLimits(json).single().status)
  }

  @Test
  fun `an answer that is an error, or not an answer at all, gives nothing`() {
    assertEquals(emptyList<UsageLimit>(), codexLimits("""{"id":2,"error":{"code":-32000,"message":"not signed in"}}"""))
    assertEquals(emptyList<UsageLimit>(), codexLimits("not json"))
    assertEquals(emptyList<UsageLimit>(), codexLimits("""{"result":{"rateLimits":{"primary":{"usedPercent":"NaN"}}}}"""))
  }

  @Test
  fun `the bottom bar names each agent and its windows, shortly`() {
    val usage = listOf(
      AgentLimits("Claude", listOf(UsageLimit("five_hour", "allowed", 42.4, now + 7800), UsageLimit("seven_day", null, 18.0, now + 90_000)), now),
      AgentLimits("Codex", listOf(UsageLimit("seven_day", null, 10.0, now + 90_000)), now),
    )
    assertEquals("Claude 5h 42% · week 18%     Codex week 10%", usageBarText(usage, now))
  }

  @Test
  fun `a reached limit says when it opens again, an expired one is dropped, and an agent with nothing known is not shown`() {
    val usage = listOf(
      AgentLimits("Claude", listOf(UsageLimit("five_hour", "rejected", 100.0, now + 4320), UsageLimit("seven_day", null, 61.0, now - 5)), now),
      AgentLimits("Codex", emptyList(), now),
    )
    assertEquals("Claude 5h reached, resets in 1h 12m", usageBarText(usage, now))
    assertEquals("", usageBarText(emptyList(), now))
  }

  // --- the detail popup ----------------------------------------------------------------------------------------------

  private val both = listOf("Claude", "Codex")
  private fun panel(vararg limits: UsageLimit, asOf: Long = now) =
    usagePanels(listOf(AgentLimits("Claude", limits.toList(), asOf)), listOf("Claude"), now, java.time.ZoneOffset.UTC).single()

  @Test
  fun `the popup has a row per window with its share, its level and its reset`() {
    val claude = panel(UsageLimit("five_hour", "allowed", 91.4, now + 38 * 60), UsageLimit("seven_day", null, 18.0, now + 2 * 86_400 + 3_600))
    assertEquals(
      listOf(UsageRow("5-hour limit", 91, MeterLevel.HIGH, "high · resets in 38m"), UsageRow("Weekly limit", 18, MeterLevel.NORMAL, "resets in 2d 1h")),
      claude.rows,
    )
    assertEquals(listOf("Claude", null), listOf(claude.agent, claude.note))
  }

  @Test
  fun `the popup's levels are the meter's, and a reached or warned window says so whatever its number`() {
    fun level(percent: Double?, status: String? = null) = panel(UsageLimit("five_hour", status, percent, now + 600)).rows.single()
    assertEquals(listOf(MeterLevel.NORMAL, MeterLevel.HIGH, MeterLevel.HIGH, MeterLevel.FULL, MeterLevel.FULL),
                 listOf(79.0, 80.0, 94.0, 95.0, 100.0).map { level(it).level })
    assertEquals(UsageRow("5-hour limit", 100, MeterLevel.FULL, "reached · resets in 10m"), level(100.0, "rejected"))
    // Reached without a number: no number is made up for it.
    assertEquals(UsageRow("5-hour limit", null, MeterLevel.FULL, "reached · resets in 10m"), level(null, "rejected"))
    assertEquals(MeterLevel.HIGH, level(40.0, "allowed_warning").level)
    assertEquals(MeterLevel.FULL, level(97.0, "allowed_warning").level)
    // Every state that is drawn in amber or red is also said in words, with or without a number.
    assertEquals(listOf("resets in 10m", "high · resets in 10m", "almost reached · resets in 10m"), listOf(79.0, 80.0, 95.0).map { level(it).detail })
    assertEquals(UsageRow("5-hour limit", null, MeterLevel.HIGH, "high · resets in 10m"), level(null, "allowed_warning"))
    assertEquals("almost reached", panel(UsageLimit("five_hour", null, 99.0, null)).rows.single().detail)
    // A window with a reset and no share: said as it is.
    assertEquals(UsageRow("5-hour limit", null, MeterLevel.NORMAL, "resets in 10m"), level(null))
    assertEquals(UsageRow("Weekly Opus limit", 7, MeterLevel.NORMAL, ""), panel(UsageLimit("seven_day_opus", null, 7.0, null)).rows.single())
    assertEquals("1d limit", panel(UsageLimit("minutes_1440", null, 7.0, null)).rows.single().label)
  }

  @Test
  fun `the popup leaves out a window that has reset, and says so when none is left`() {
    val claude = panel(UsageLimit("five_hour", "rejected", 100.0, now - 5), UsageLimit("seven_day", null, 61.0, now + 600))
    assertEquals(listOf("Weekly limit"), claude.rows.map { it.label })
    val over = panel(UsageLimit("five_hour", "rejected", 100.0, now - 5), UsageLimit("seven_day", null, 61.0, now))
    assertEquals(emptyList<UsageRow>() to "The windows last reported have reset. Nothing newer is known.", over.rows to over.note)
  }

  @Test
  fun `every agent has a panel in the popup, and one with nothing known says why instead of showing numbers`() {
    val nothing = usagePanels(emptyList(), both, now, java.time.ZoneOffset.UTC)
    assertEquals(
      listOf(UsagePanel("Claude", "", emptyList(), "Reported with Claude's next turn"), UsagePanel("Codex", "", emptyList(), "Codex did not answer. Is it signed in?")),
      nothing,
    )
    val codexOnly = usagePanels(listOf(AgentLimits("Codex", listOf(UsageLimit("seven_day", null, 10.0, now + 600)), now)), both, now, java.time.ZoneOffset.UTC)
    assertEquals(listOf("Claude" to 0, "Codex" to 1), codexOnly.map { it.agent to it.rows.size })
    assertEquals(listOf("Reported with Claude's next turn", null), codexOnly.map { it.note })
    // An agent known about with no windows at all is an agent nothing is known about.
    assertEquals("Codex did not answer. Is it signed in?", usagePanels(listOf(AgentLimits("Codex", emptyList(), now)), both, now)[1].note)
    // An agent nobody listed is not hidden, and one j3 has no words for gets plain ones.
    val other = usagePanels(listOf(AgentLimits("Replay", listOf(UsageLimit("five_hour", null, 5.0, null)), now)), listOf("Other"), now)
    assertEquals(listOf("Other" to "Nothing reported yet", "Replay" to null), other.map { it.agent to it.note })
  }

  @Test
  fun `the popup says how old an agent's numbers are`() {
    val limit = UsageLimit("seven_day", null, 10.0, now + 90_000)
    assertEquals("as of now", panel(limit, asOf = now - 59).asOf)
    // 1_800_000_000 is 2027-01-15 08:00:00 UTC.
    assertEquals("as of 07:58", panel(limit, asOf = now - 120).asOf)
    assertEquals("as of 07:00", panel(limit, asOf = now - 3_600).asOf)
    // Read on an earlier day: the time alone would mislead.
    assertEquals("as of 14 Jan 07:00", panel(limit, asOf = now - 3_600 - 86_400).asOf)
    assertEquals("as of now", panel(limit, asOf = now + 30).asOf)
  }

  @Test
  fun `other windows are named by their length`() {
    val usage = listOf(AgentLimits("Codex", listOf(UsageLimit("minutes_1440", null, 5.0, now + 60), UsageLimit("seven_day_opus", null, 7.0, now + 60)), now))
    assertEquals("Codex 1d 5% · week Opus 7%", usageBarText(usage, now))
  }

  @Test
  fun `the tooltip has a line per window with its reset, and how old the numbers are`() {
    val usage = listOf(AgentLimits("Codex", listOf(UsageLimit("seven_day", null, 10.0, now + 90_000)), now - 840))
    assertEquals("Codex · as of 14m ago\nWeekly limit: 10% used · resets in 1d 1h", usageTooltip(usage, now))
  }

  private fun thread(id: String, agent: String, updatedAt: Long, usage: ThreadUsage?) =
    J3Thread(id, "T", "/x", agent, null, ThreadState.IDLE, null, 0, updatedAt, usage = usage)

  @Test
  fun `claude's limits are the ones reported last, whichever thread was touched last`() {
    val old = ThreadUsage(1, 100, limits = listOf(UsageLimit("five_hour", null, 10.0, now + 60)), limitsAt = 500)
    val new = ThreadUsage(1, 100, limits = listOf(UsageLimit("five_hour", null, 55.0, now + 60)), limitsAt = 900)
    // The thread with the older report was renamed afterwards: that makes it the most recently updated, not the best informed.
    val threads = listOf(thread("a", "claude", 99_000_000, old), thread("b", "claude", 9_000, new), thread("c", "claude", 12_000, ThreadUsage(1, 100)), thread("d", "codex", 20_000, old))
    assertEquals(AgentLimits("Claude", new.limits, 900), reportedLimits(threads, "claude", "Claude"))
    assertEquals(null, reportedLimits(threads, "replay", "Replay"))
  }

  @Test
  fun `only the answer to the question asked is taken for the answer`() {
    assertEquals(true, isAnswerTo("""{"jsonrpc":"2.0","id":2,"result":{}}""", 2))
    assertEquals(true, isAnswerTo("""{"id":2,"error":{"code":1,"message":"x"}}""", 2))
    assertEquals(false, isAnswerTo("""{"id":20,"result":{}}""", 2))
    assertEquals(false, isAnswerTo("""{"id":1,"result":{"nested":{"id":2}}}""", 2))
    assertEquals(false, isAnswerTo("""{"method":"account/updated","params":{"id":2}}""", 2))
    assertEquals(false, isAnswerTo("""{"id":2,"method":"something/asked/of/us"}""", 2))
    assertEquals(false, isAnswerTo("not json", 2))
  }

  @Test
  fun `numbers that could not be refreshed are kept for a while and then let go`() {
    val known = AgentLimits("Codex", listOf(UsageLimit("seven_day", null, 10.0, now + 90_000)), now - 600)
    assertEquals(known, afterFailedRead(known, now))
    assertEquals(null, afterFailedRead(known.copy(asOf = now - 3600), now))
    assertEquals(null, afterFailedRead(null, now))
  }

  @Test
  fun `when a report carries limits is kept with it, and survives reports that carry none`() {
    val withLimits = ThreadUsage(1, 100, limits = listOf(UsageLimit("five_hour", null, 10.0, 5)), limitsAt = 700)
    assertEquals(700L, ThreadUsage(2, 100).after(withLimits).limitsAt)
    assertEquals(900L, ThreadUsage(2, 100, limits = listOf(UsageLimit("five_hour", null, 20.0, 6)), limitsAt = 900).after(withLimits).limitsAt)
  }

  @Test
  fun `a report saved before reports were dated is skipped, not shown as decades old`() {
    val undated = ThreadUsage(1, 100, limits = listOf(UsageLimit("five_hour", null, 10.0, now + 60)))
    val dated = ThreadUsage(1, 100, limits = listOf(UsageLimit("five_hour", null, 55.0, now + 60)), limitsAt = 900)
    assertEquals(null, reportedLimits(listOf(thread("a", "claude", 1, undated)), "claude", "Claude"))
    assertEquals(AgentLimits("Claude", dated.limits, 900), reportedLimits(listOf(thread("a", "claude", 1, undated), thread("b", "claude", 2, dated)), "claude", "Claude"))
  }

  @Test
  fun `a read that gave nothing, Codex removed included, lets old numbers go, and a read that answered replaces them`() {
    val limits = listOf(UsageLimit("seven_day", null, 10.0, now + 90_000))
    val stale = AgentLimits("Codex", limits, now - 3600)
    val fresh = AgentLimits("Codex", limits, now - 600)
    // Codex not on the PATH is a read that gave nothing (readCodexLimits returns null for it).
    assertEquals(null, afterCodexRead(stale, null, now))
    assertEquals(fresh, afterCodexRead(fresh, null, now))
    assertEquals(AgentLimits("Codex", limits, now), afterCodexRead(stale, limits, now))
  }

  @Test
  fun `waiting for processes to end covers every one of them, within one time limit`() {
    val quick = ProcessBuilder("/bin/sleep", "30").start()
    val slow = ProcessBuilder("/bin/sleep", "30").start()
    try {
      quick.destroy()
      val started = System.nanoTime()
      // One is still running: the wait says so, after the limit and not after one limit per process.
      assertEquals(false, awaitGone(listOf(quick.toHandle(), slow.toHandle()), 300))
      val waited = (System.nanoTime() - started) / 1_000_000
      assertEquals(true, waited in 250..2_000, "waited $waited ms")
      slow.destroyForcibly()
      assertEquals(true, awaitGone(listOf(quick.toHandle(), slow.toHandle()), 5_000))
    }
    finally {
      quick.destroyForcibly()
      slow.destroyForcibly()
    }
  }

  @Test
  fun `an interrupt does not cut the wait short with an exception, and is still there afterwards`() {
    val process = ProcessBuilder("/bin/sleep", "30").start()
    try {
      Thread.currentThread().interrupt()
      assertEquals(false, awaitGone(listOf(process.toHandle()), 200))
      assertEquals(true, Thread.interrupted())
    }
    finally {
      Thread.interrupted()
      process.destroyForcibly()
    }
  }

  @Test
  fun `a listing of the processes that failed leaves the end of the read uncertain`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val codex = dir.resolve("codex")
    java.nio.file.Files.writeString(codex, "#!/bin/sh\nexit 0\n")
    codex.toFile().setExecutable(true)
    /** Whether the end is certain when the listing with the number [fails] fails. */
    fun unsure(fails: Int?): Boolean {
      val ends = ArrayList<j3.agents.AgentEnd>()
      var listings = 0
      readCodexLimits(codex.toString(), emptyMap(), 5_000, ended = { ends += it }) { process ->
        if (listings++ == fails) error("no listing")
        process.descendants().toList()
      }
      assertEquals(emptyList<ProcessHandle>(), ends.single().notEnded)
      return ends.single().unsure
    }
    assertEquals(false, unsure(null))
    assertEquals(true, unsure(0))
    assertEquals(true, unsure(1))
  }

  @Test
  fun `antigravityLimits parses gemini and 3p groups without collisions and treats missing remaining_fraction as null`() {
    val sample = """
      {
        "conversation_id": "",
        "status": "SUCCESS",
        "command": {
          "name": "usage",
          "data": {
            "groups": [
              {
                "name": "Gemini Models",
                "buckets": [
                  {"id": "gemini-weekly", "window": "weekly", "remaining_fraction": 0.89, "reset_time": "2026-12-30T21:41:31Z"},
                  {"id": "gemini-5h", "window": "5h", "remaining_fraction": 0.58, "reset_time": "2026-12-24T02:41:31Z"}
                ]
              },
              {
                "name": "Claude and GPT models",
                "buckets": [
                  {"id": "3p-weekly", "window": "weekly", "remaining_fraction": 1},
                  {"id": "3p-5h", "window": "5h", "remaining_fraction": 0, "reset_time": "1970-01-01T00:00:00Z"},
                  {"id": "secret-account-id", "window": "5h", "remaining_fraction": 0.5, "reset_time": "2026-12-25T00:00:00Z"}
                ]
              }
            ]
          }
        }
      }
    """.trimIndent()
    val limits = antigravityLimits(sample)!!
    // Only the 4 known bucket ids are kept; unknown ids are skipped and never copied into kind.
    assertEquals(4, limits.size)
    assertTrue(limits.none { it.kind?.contains("secret-account-id") == true })
    val weekly = limits.first { it.kind == "seven_day" }
    assertEquals(11.0, weekly.usedPercent!!, 0.01)
    assertEquals(null, weekly.status)
    val five = limits.first { it.kind == "five_hour" }
    assertEquals(42.0, five.usedPercent!!, 0.01)
    val unused3p = limits.first { it.kind == "agy_3p_seven_day" }
    assertEquals(0.0, unused3p.usedPercent!!, 0.01)
    assertEquals(null, unused3p.resetsAt)
    val exhausted = limits.first { it.kind == "agy_3p_five_hour" }
    assertEquals("rejected", exhausted.status)
    assertEquals(null, exhausted.resetsAt)

    // Non-success, wrong command name, and malformed JSON return null (failed read).
    assertEquals(null, antigravityLimits("""{"status":"ERROR","command":{"name":"usage","data":{"groups":[]}}}"""))
    assertEquals(null, antigravityLimits("""{"status":"SUCCESS","command":{"name":"other","data":{"groups":[]}}}"""))
    assertEquals(null, antigravityLimits("not json"))

    // A successful response with no usable values returns emptyList() so it clears old percentages on screen.
    assertEquals(emptyList<UsageLimit>(), antigravityLimits("""{"status":"SUCCESS","command":{"name":"usage","data":{"groups":[{"name":"Team"}]}}}"""))
    assertEquals(emptyList<UsageLimit>(), antigravityLimits("""{"status":"SUCCESS","command":{"name":"usage","data":{"groups":[{"buckets":[{"id":"gemini-5h"}]}]}}}"""))
  }

  @Test
  fun `unused Antigravity 3p pool is hidden from compact bar items and default popup panels`() {
    val now = 1_700_000_000L
    val agy = AgentLimits(
      "Antigravity",
      listOf(
        UsageLimit("five_hour", null, 42.0, now + 3600),
        UsageLimit("seven_day", null, 11.0, now + 86400),
        UsageLimit("agy_3p_seven_day", null, 0.0, null),
      ),
      now,
    )
    val items = usageBarItems(listOf(agy), now)
    assertEquals(1, items.size)
    assertEquals(listOf(UsageBarPart("5h", "42%", MeterLevel.NORMAL), UsageBarPart("w", "11%", MeterLevel.NORMAL)), items.single().parts)
    val panel = usagePanels(listOf(agy), listOf("Antigravity"), now).single()
    assertEquals(listOf("5-hour limit", "Weekly limit"), panel.rows.map { it.label })
    // Missing remaining_fraction renders as null percent (popup shows –), never 0% or 100%.
    val unknownPanel = usagePanels(listOf(AgentLimits("Antigravity", listOf(UsageLimit("five_hour", null, null, now + 600)), now)), listOf("Antigravity"), now).single()
    assertEquals(null, unknownPanel.rows.single().percent)
    assertEquals("Antigravity did not answer. Is it signed in?", usagePanels(emptyList(), listOf("Antigravity"), now).single().note)
  }

  @Test
  fun `readAntigravityLimits reads fake CLI JSON and ignores errors or timeout`() {
    val dir = java.nio.file.Files.createTempDirectory("j3-agy-test")
    try {
      val ok = dir.resolve("agy-ok")
      java.nio.file.Files.writeString(
        ok,
        "#!/bin/sh\n[ \"$1 $2\" = \"usage --json\" ] || exit 9\necho '{\"status\":\"SUCCESS\",\"command\":{\"name\":\"usage\",\"data\":{\"groups\":[{\"buckets\":[{\"id\":\"gemini-5h\",\"remaining_fraction\":0.75}]}]}}}'\n",
      )
      ok.toFile().setExecutable(true)
      val limits = readAntigravityLimits(ok.toString(), emptyMap())
      assertEquals(listOf(UsageLimit("five_hour", null, 25.0, null)), limits)

      val fail = dir.resolve("agy-fail")
      java.nio.file.Files.writeString(fail, "#!/bin/sh\necho secret >&2\nexit 1\n")
      fail.toFile().setExecutable(true)
      assertEquals(null, readAntigravityLimits(fail.toString(), emptyMap()))

      val slow = dir.resolve("agy-slow")
      java.nio.file.Files.writeString(slow, "#!/bin/sh\nsleep 10\n")
      slow.toFile().setExecutable(true)
      assertEquals(null, readAntigravityLimits(slow.toString(), emptyMap(), timeoutMs = 150))

      // Successful JSON with missing values returns emptyList() (replaces old percentages via afterAntigravityRead).
      val empty = dir.resolve("agy-empty")
      java.nio.file.Files.writeString(
        empty,
        "#!/bin/sh\necho '{\"status\":\"SUCCESS\",\"command\":{\"name\":\"usage\",\"data\":{\"groups\":[{\"buckets\":[{\"id\":\"gemini-5h\"}]}]}}}'\n",
      )
      empty.toFile().setExecutable(true)
      val emptyResult = readAntigravityLimits(empty.toString(), emptyMap())
      assertEquals(emptyList<UsageLimit>(), emptyResult)
      val old = AgentLimits("Antigravity", listOf(UsageLimit("five_hour", "rejected", 100.0, null)), 100L)
      assertEquals(emptyList<UsageLimit>(), afterAntigravityRead(old, emptyResult, now = 200L)?.limits)

      // Child process that outlives the parent inside its own group is cleaned up/reported.
      val childPidFile = dir.resolve("child.pid")
      val orphan = dir.resolve("agy-orphan")
      java.nio.file.Files.writeString(
        orphan,
        "#!/bin/sh\nsleep 30 >/dev/null 2>&1 &\necho \$! > '$childPidFile'\necho '{\"status\":\"SUCCESS\",\"command\":{\"name\":\"usage\",\"data\":{\"groups\":[{\"buckets\":[{\"id\":\"gemini-5h\",\"remaining_fraction\":0.5}]}]}}}'\n",
      )
      orphan.toFile().setExecutable(true)
      val endedRef = java.util.concurrent.atomic.AtomicReference<j3.agents.AgentEnd?>()
      val orphanLimits = readAntigravityLimits(orphan.toString(), emptyMap(), ended = { endedRef.set(it) })
      assertEquals(listOf(UsageLimit("five_hour", null, 50.0, null)), orphanLimits)
      val childPid = java.nio.file.Files.readString(childPidFile).trim().toLong()
      val childAlive = ProcessHandle.of(childPid).map { it.isAlive }.orElse(false)
      val reported = endedRef.get()
      assertTrue(!childAlive || reported?.notEnded?.any { it.pid() == childPid } == true || reported?.unsure == true, "child $childPid escaped gate")
    }
    finally {
      @OptIn(kotlin.io.path.ExperimentalPathApi::class)
      dir.toFile().deleteRecursively()
    }
  }

  @Test
  fun `installedAntigravityLimits rechecks wanted inside the gate before starting agy`() = kotlinx.coroutines.runBlocking {
    val gate = j3.agents.AgentGate()
    val started = java.util.concurrent.atomic.AtomicInteger(0)
    val want = java.util.concurrent.atomic.AtomicBoolean(true)
    val begun = gate.begin(j3.agents.ProgramChange.UPDATE, j3.agents.gateId("antigravity"))
    val hold = (begun as j3.agents.Begun.Yes).hold
    val check = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
      installedAntigravityLimits(gate, wanted = { want.get() }, read = { started.incrementAndGet(); emptyList() })
    }
    kotlinx.coroutines.delay(20)
    want.set(false)
    hold.end()
    assertEquals(null, check.await())
    assertEquals(0, started.get())
  }
}
