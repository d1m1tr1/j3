package j3.usage

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UsageTest {
  private val now = 1_800_000_000L
  private fun withLimit(limit: UsageLimit) = ThreadUsage(2_000, 200_000, limits = listOf(limit))

  @Test
  fun `context use is a percentage with rounded token counts`() {
    assertEquals(listOf("Context: 12% used (24k of 200k)"), usageLines(ThreadUsage(24_300, 200_000), now))
    assertEquals(listOf("Context: 50% used (500k of 1M)"), usageLines(ThreadUsage(500_000, 1_000_000), now))
    assertEquals(listOf("Context: 0% used (850 of 1.5M)"), usageLines(ThreadUsage(850, 1_500_000), now))
  }

  @Test
  fun `a context size of zero is not divided by`() {
    assertEquals(emptyList<String>(), usageLines(ThreadUsage(10, 0), now))
  }

  @Test
  fun `cost is shown in its currency when the agent reports one`() {
    assertEquals(
      listOf("Context: 1% used (2k of 200k)", "Cost of this session: $0.42"),
      usageLines(ThreadUsage(2_000, 200_000, cost = 0.4249, currency = "USD"), now),
    )
    assertEquals("Cost of this session: 1.50 EUR", usageLines(ThreadUsage(2_000, 200_000, cost = 1.5, currency = "EUR"), now)[1])
  }

  @Test
  fun `a limit names its window, how much is used and when it resets`() {
    assertEquals("5-hour limit: 42% used · resets in 2h 10m", usageLines(withLimit(UsageLimit("five_hour", "allowed", 42.4, now + 2 * 3600 + 10 * 60)), now)[1])
    assertEquals("Weekly limit: resets in 3d 1h", usageLines(withLimit(UsageLimit("seven_day", "allowed", null, now + 73 * 3600)), now)[1])
    assertEquals("Weekly Opus limit: 7% used", usageLines(withLimit(UsageLimit("seven_day_opus", null, 7.0, null)), now)[1])
    assertEquals("Limit: 99% used · resets in 5m", usageLines(withLimit(UsageLimit(null, "allowed_warning", 99.0, now + 300)), now)[1])
    assertEquals("5-hour limit reached · resets in 1m", usageLines(withLimit(UsageLimit("five_hour", "rejected", null, now + 30)), now)[1])
  }

  @Test
  fun `every limit gets its own line`() {
    val usage = ThreadUsage(2_000, 200_000, limits = listOf(UsageLimit("five_hour", null, 10.0, now + 60), UsageLimit("seven_day", null, 20.0, now + 120)))
    assertEquals(listOf("5-hour limit: 10% used · resets in 1m", "Weekly limit: 20% used · resets in 2m"), usageLines(usage, now).drop(1))
  }

  @Test
  fun `a limit that says nothing useful is left out`() {
    assertEquals(1, usageLines(withLimit(UsageLimit("five_hour", "allowed", null, null)), now).size)
  }

  @Test
  fun `a limit whose window has already reset is no longer shown`() {
    // What was true before the reset says nothing about now: "reached" must not stay on screen for ever.
    assertEquals(1, usageLines(withLimit(UsageLimit("five_hour", "rejected", null, now - 5)), now).size)
    assertEquals(1, usageLines(withLimit(UsageLimit("five_hour", "allowed", 10.0, now)), now).size)
  }

  @Test
  fun `claude's rate limit note gives one limit, with utilization as a share of one`() {
    assertEquals(
      listOf(UsageLimit("five_hour", "allowed_warning", 91.0, 1_800_000_500)),
      limitsFromMeta("""{"_claude/rateLimit":{"status":"allowed_warning","rateLimitType":"five_hour","resetsAt":1800000500,"utilization":0.91}}"""),
    )
    // 0.01 is one percent, not a hundred.
    assertEquals(1.0, limitsFromMeta("""{"_claude/rateLimit":{"rateLimitType":"five_hour","utilization":0.01}}""").single().usedPercent)
    assertEquals(100.0, limitsFromMeta("""{"_claude/rateLimit":{"rateLimitType":"five_hour","utilization":1.7}}""").single().usedPercent)
  }

  @Test
  fun `every window in the note becomes a limit, and the note's own status goes to its window`() {
    val meta = """{"_claude/rateLimit":{"status":"rejected","rateLimitType":"seven_day","resetsAt":1800000900,
      "unifiedWindows":{"five_hour":{"utilization":0.25,"resetsAt":1800000500},"seven_day":{"utilization":1,"resetsAt":1800000900}}}}"""
    assertEquals(
      listOf(UsageLimit("five_hour", null, 25.0, 1_800_000_500), UsageLimit("seven_day", "rejected", 100.0, 1_800_000_900)),
      limitsFromMeta(meta),
    )
  }

  @Test
  fun `a window with nothing in it takes what the note itself says about that window`() {
    val meta = """{"_claude/rateLimit":{"status":"rejected","rateLimitType":"five_hour","resetsAt":1800000500,"utilization":1,
      "unifiedWindows":{"five_hour":{}}}}"""
    assertEquals(listOf(UsageLimit("five_hour", "rejected", 100.0, 1_800_000_500)), limitsFromMeta(meta))
  }

  @Test
  fun `a note that is not what is expected gives no limits and no error`() {
    assertEquals(emptyList<UsageLimit>(), limitsFromMeta("""{"other":1}"""))
    assertEquals(emptyList<UsageLimit>(), limitsFromMeta("""{"_claude/rateLimit":"soon"}"""))
    assertEquals(emptyList<UsageLimit>(), limitsFromMeta(null))
    assertEquals(emptyList<UsageLimit>(), limitsFromMeta("not json"))
    assertEquals(emptyList<UsageLimit>(), limitsFromMeta("""{"_claude/rateLimit":{}}"""))
    // A number that is not a number must not get as far as being stored or rounded.
    assertNull(limitsFromMeta("""{"_claude/rateLimit":{"rateLimitType":"five_hour","resetsAt":1800000500,"utilization":"NaN"}}""").single().usedPercent)
    assertNull(limitsFromMeta("""{"_claude/rateLimit":{"rateLimitType":"five_hour","resetsAt":1800000500,"utilization":-3}}""").single().usedPercent)
  }

  @Test
  fun `an update without cost or limits keeps the ones known, and a newer limit replaces its own kind`() {
    val before = ThreadUsage(1, 100, cost = 0.5, currency = "USD", limits = listOf(UsageLimit("five_hour", null, 10.0, 5), UsageLimit("seven_day", null, 20.0, 9)))
    assertEquals(before.copy(used = 2), ThreadUsage(2, 100).after(before))
    assertEquals(
      listOf(UsageLimit("five_hour", null, 30.0, 6), UsageLimit("seven_day", null, 20.0, 9)),
      ThreadUsage(2, 100, limits = listOf(UsageLimit("five_hour", null, 30.0, 6))).after(before).limits,
    )
    assertEquals(ThreadUsage(2, 100), ThreadUsage(2, 100).after(null))
  }

  @Test
  fun `each agent names its own usage command`() {
    assertEquals("/usage", AgentDefinitions.claude.usageCommand)
    assertEquals("/status", AgentDefinitions.codex.usageCommand)
    assertEquals("usage", AgentDefinitions.replay.usageCommand)
  }

  @Test
  fun `usage reported by the agent during a turn is kept on the thread`() = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create(home.toString(), "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      assertNull(store.get(id)!!.usage)
      session.send("usage")
      assertEquals(
        ThreadUsage(24_300, 200_000, cost = 0.42, currency = "USD", limits = listOf(UsageLimit("five_hour", "allowed", 42.0, 1_800_007_800))),
        // When the limits were reported is the clock's business, not this test's.
        store.get(id)!!.usage?.copy(limitsAt = null),
      )
      assertTrue(store.get(id)!!.usage!!.limitsAt!! > 1_700_000_000)
      // It is saved with the thread, so it is still there after a restart.
      assertEquals(24_300, ThreadStore().get(id)!!.usage!!.used)
    }
  }

  @Test
  fun `a new agent session does not inherit the cost of the one before`() = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create(home.toString(), "replay", null, "New thread").id
      // As left behind by a session that is gone: this thread has no agent session to pick up again.
      store.update(id) { it.copy(usage = ThreadUsage(9_000, 200_000, cost = 5.0, currency = "USD", limits = listOf(UsageLimit("seven_day", null, 20.0, 1_900_000_000)))) }
      ThreadSession(id, store, AgentDefinitions.replay, background).send("pwd")
      val usage = store.get(id)!!.usage
      assertNull(usage?.cost)
      // Account limits are not the session's: they stay.
      assertEquals(listOf(UsageLimit("seven_day", null, 20.0, 1_900_000_000)), usage?.limits)
    }
  }

  @Test
  fun `a scratch thread asks git nothing, even when its folder is a repository`() = withTempHome { home ->
    agentTest { background ->
      val folder = j3.threads.Scratch.newFolder(id = "abcdefgh")
      j3.worktrees.gitRepo(folder)
      val store = ThreadStore()
      val id = store.create(folder.toString(), "replay", null, "New thread").id
      ThreadSession(id, store, AgentDefinitions.replay, background).send("pwd")
      assertNull(store.get(id)!!.baseCommit)
    }
  }
}
