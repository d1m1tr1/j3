package j3.usage

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class UsageTest {
  private val now = 1_800_000_000L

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
    val usage = ThreadUsage(2_000, 200_000, limit = UsageLimit("five_hour", "allowed", 42.4, now + 2 * 3600 + 10 * 60))
    assertEquals("5-hour limit: 42% used · resets in 2h 10m", usageLines(usage, now)[1])
    assertEquals("Weekly limit: resets in 3d 1h", usageLines(usage.copy(limit = UsageLimit("seven_day", "allowed", null, now + 73 * 3600)), now)[1])
    assertEquals("Limit: 99% used · resets in 5m", usageLines(usage.copy(limit = UsageLimit(null, "allowed_warning", 99.0, now + 300)), now)[1])
    assertEquals("5-hour limit reached · resets in 1m", usageLines(usage.copy(limit = UsageLimit("five_hour", "rejected", null, now + 30)), now)[1])
  }

  @Test
  fun `a limit that says nothing useful is left out, and a reset in the past is not counted down`() {
    assertEquals(1, usageLines(ThreadUsage(2_000, 200_000, limit = UsageLimit("five_hour", "allowed", null, null)), now).size)
    assertEquals("5-hour limit: 10% used", usageLines(ThreadUsage(2_000, 200_000, limit = UsageLimit("five_hour", "allowed", 10.0, now - 5)), now)[1])
  }

  @Test
  fun `claude's rate limit note is read whatever fields it has`() {
    assertEquals(
      UsageLimit("five_hour", "allowed_warning", 91.0, 1_800_000_500),
      limitFromMeta("""{"_claude/rateLimit":{"status":"allowed_warning","rateLimitType":"five_hour","resetsAt":1800000500,"utilization":91}}"""),
    )
    // A fraction means "part of 1"; milliseconds are told from seconds by their size.
    assertEquals(
      UsageLimit("seven_day", null, 50.0, 1_800_000_500),
      limitFromMeta("""{"_claude/rateLimit":{"rateLimitType":"seven_day","resetsAt":1800000500000,"utilization":0.5}}"""),
    )
    assertNull(limitFromMeta("""{"other":1}"""))
    assertNull(limitFromMeta("""{"_claude/rateLimit":"soon"}"""))
    assertNull(limitFromMeta(null))
    assertNull(limitFromMeta("not json"))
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
        ThreadUsage(24_300, 200_000, cost = 0.42, currency = "USD", limit = UsageLimit("five_hour", "allowed", 42.0, 1_800_007_800)),
        store.get(id)!!.usage,
      )
      // It is saved with the thread, so it is still there after a restart.
      assertEquals(24_300, ThreadStore().get(id)!!.usage!!.used)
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
