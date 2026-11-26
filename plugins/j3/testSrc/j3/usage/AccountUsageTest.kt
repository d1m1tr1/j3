package j3.usage

import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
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
}
