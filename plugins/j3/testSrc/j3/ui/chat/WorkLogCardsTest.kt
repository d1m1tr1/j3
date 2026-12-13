package j3.ui.chat

import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkLogCardsTest {
  private fun agent(
    id: String, kind: String?, status: ToolStatus = ToolStatus.DONE, output: String? = null, ms: Long = 240_000, title: String = "Review the last commit",
    interrupted: Boolean = false, answered: Boolean = status == ToolStatus.DONE || status == ToolStatus.FAILED,
  ) = TranscriptItem.ToolCall(
    "t1-tool-$id", title, "think", status, output, startedAt = 1_000,
    endedAt = (1_000 + ms).takeIf { status == ToolStatus.DONE || status == ToolStatus.FAILED }, toolName = "Agent", subject = kind, interrupted = interrupted, answered = answered,
  )

  private fun step(id: String, parent: String, status: ToolStatus = ToolStatus.DONE) =
    TranscriptItem.ToolCall("t1-tool-$id", "make test", "execute", status, startedAt = 1_000, endedAt = 1_300, parent = "t1-tool-$parent", toolName = "Bash")

  private fun rows(vararg items: TranscriptItem, running: Boolean = false, now: Long = 121_000, behind: Map<String, BackgroundRow> = emptyMap()) =
    workLog(items.toList(), "/w", "/h", now, running, behind = behind).second

  private fun card(vararg items: TranscriptItem, running: Boolean = false, behind: Map<String, BackgroundRow> = emptyMap()) =
    (rows(*items, running = running, behind = behind).single() as WorkRow.Agent).card

  /** How the one subagent of [items] stands, and its time. */
  private fun stands(vararg items: TranscriptItem, running: Boolean = false, now: Long = 121_000, behind: Map<String, BackgroundRow> = emptyMap()): Pair<String, String> =
    (rows(*items, running = running, now = now, behind = behind).first { it !is WorkRow.Ask } as WorkRow.Agent).let { it.state to it.time }

  private val receipt = j3.threads.TRIAL_RECEIPT

  /** The background subagent that the call `t1-tool-a` started, in [state]. It ran for [seconds], when it has an end time. */
  private fun behind(state: j3.threads.BackgroundState, seconds: Long? = null) = BackgroundRow(
    "a2c56e17aeb4150b0", "Wait and say ok", 5_000, state, null, seconds?.let { 5_000 + it * 1000 }, "/p/s/tasks/a2c56e17aeb4150b0.output", "s",
    j3.threads.BackgroundKind.SUBAGENT, "t1-tool-a",
  )

  @Test
  fun `the receipt of a background subagent is never the result of its card`() {
    // A call on the disk from before this part has the receipt as its answer. A new call does not. An old call does not say.
    for (answered in listOf<Boolean?>(true, false, null)) {
      val call = agent("a", "general-purpose", output = receipt).copy(answered = answered)
      assertNull(card(call)!!.result, "answered = $answered")
      assertNull(card(call, behind = mapOf("t1-tool-a" to behind(j3.threads.BackgroundState.RUNNING)))!!.result, "answered = $answered")
      // With no background row, the state is the state of today, and no finding is counted in the receipt.
      assertEquals("done" to "4m 0s", stands(call), "answered = $answered")
    }
    assertNull(card(agent("a", "general-purpose", output = "```\n$receipt\n```"))!!.result)
    // A call that failed with the receipt as its text does not show the receipt as the reason.
    val failed = card(agent("a", "general-purpose", ToolStatus.FAILED, output = receipt))!!
    assertEquals("It did not say why.", failed.failure)
    // A subagent that answered is as before. Its answer says plainly that it found nothing (#14).
    val answered = agent("a", "general-purpose", output = "No findings.")
    assertEquals("no findings" to "4m 0s", stands(answered))
    assertEquals("No findings.", card(answered)!!.result)
  }

  @Test
  fun `the card of a background subagent says that it runs in the background, and then how it ended`() {
    val call = agent("a", "general-purpose", output = receipt, answered = false)
    fun state(row: BackgroundRow, now: Long = 121_000) = stands(call, now = now, behind = mapOf("t1-tool-a" to row))
    // It started at 5 s.
    assertEquals("running in the background" to "1m 0s", state(behind(j3.threads.BackgroundState.RUNNING), now = 65_000))
    assertEquals("finished" to "35m 0s", state(behind(j3.threads.BackgroundState.FINISHED, 2_100)))
    assertEquals("failed" to "2m 0s", state(behind(j3.threads.BackgroundState.FAILED, 120)))
    assertEquals("stopped" to "35m 0s", state(behind(j3.threads.BackgroundState.STOPPED, 2_100)))
    assertEquals("ended with its session" to "", state(behind(j3.threads.BackgroundState.GONE)))
    assertEquals("ended with its session" to "", state(behind(j3.threads.BackgroundState.GONE, 180)))
    // An end with no time has no time.
    assertEquals("finished" to "", state(behind(j3.threads.BackgroundState.FINISHED)))
    // The row of another call changes nothing.
    assertEquals("done" to "4m 0s", stands(call, behind = mapOf("t1-tool-b" to behind(j3.threads.BackgroundState.RUNNING))))
  }

  @Test
  fun `a background subagent with no kind has its state too, and its time counts while it runs`() {
    val call = agent("a", null, output = receipt, answered = false)
    val row = rows(call, now = 65_000, behind = mapOf("t1-tool-a" to behind(j3.threads.BackgroundState.RUNNING))).single() as WorkRow.Agent
    assertNull(row.card)
    assertEquals("running in the background" to "1m 0s", row.state to row.time)
    // The call ended long ago. The clock of the row runs, also when no turn does.
    assertTrue(hasClock(listOf(row)))
    val ended = rows(call, behind = mapOf("t1-tool-a" to behind(j3.threads.BackgroundState.FINISHED, 60))).single()
    assertFalse(hasClock(listOf(ended)))
  }

  @Test
  fun `the subagent rows behind the cards are by the key of their call, and a running one that is not followed reads as gone`() {
    val running = behind(j3.threads.BackgroundState.RUNNING)
    val command = BackgroundRow("b1", "npm test", 1, j3.threads.BackgroundState.RUNNING, null, null, "/p", "s", j3.threads.BackgroundKind.COMMAND, "t1-tool-c")
    assertEquals(mapOf("t1-tool-a" to running), subagentsBehind(listOf(command, running), setOf("b1", "a2c56e17aeb4150b0")))
    assertEquals(mapOf("t1-tool-a" to running.copy(state = j3.threads.BackgroundState.GONE)), subagentsBehind(listOf(command, running), setOf("b1")))
    val finished = behind(j3.threads.BackgroundState.FINISHED, 60)
    assertEquals(mapOf("t1-tool-a" to finished), subagentsBehind(listOf(finished), emptySet()))
    assertEquals(emptyMap<String, BackgroundRow>(), subagentsBehind(listOf(command), setOf("b1")))
    assertEquals("running in the background", backgroundCardState(running))
    assertEquals("stopped · 1h 5m", backgroundCardState(behind(j3.threads.BackgroundState.STOPPED, 3_900)))
  }


  private val findings = "Read the commit.\n\n## Findings\n\n1. First\n2. Second\n3. Third\n"

  @Test
  fun `a check by another agent is a card that says who checks and for how long`() {
    val running = agent("a", "codex:codex-rescue", ToolStatus.RUNNING, output = "The prompt it was given")
    assertEquals(AgentCard("Codex check", "Cx", null, null), card(running, running = true))
    assertEquals("running" to "2m 0s", stands(running, running = true))
    val done = agent("a", "codex:codex-rescue", output = findings)
    assertEquals(AgentCard("Codex check", "Cx", null, findings), card(done))
    assertEquals("3 findings" to "4m 0s", stands(done))
    // One that the agent gave no kind is counted and timed the same way.
    assertEquals("3 findings" to "4m 0s", stands(agent("a", null, output = findings)))
    assertEquals("running" to "2m 0s", stands(agent("a", null, ToolStatus.RUNNING), running = true))
  }

  @Test
  fun `the count of findings is left out when the result has no list to count`() {
    assertEquals("done" to "4m 0s", stands(agent("a", "codex:codex-rescue", output = "Looks fine to me.")))
    assertEquals("1 finding" to "4m 0s", stands(agent("a", "codex:codex-rescue", output = "## Findings\n- one")))
  }

  @Test
  fun `#14 - a check that says it found nothing stands as no findings`() {
    assertEquals("no findings" to "4m 0s", stands(agent("a", "codex:codex-rescue", output = "## Findings\n\nNone.")))
    assertEquals("done" to "4m 0s", stands(agent("a", "codex:codex-rescue", output = "## Open questions\n\nNone.")))
  }

  @Test
  fun `while it runs what a card holds is what it was asked, not a result`() {
    assertNull(card(agent("a", "codex:codex-rescue", ToolStatus.RUNNING, output = findings), running = true)!!.result)
    assertEquals("running" to "2m 0s", stands(agent("a", "codex:codex-rescue", ToolStatus.PENDING, output = findings), running = true))
  }

  @Test
  fun `a check that failed says why in one line`() {
    val call = agent("a", "codex:codex-rescue", ToolStatus.FAILED, output = "\nThe companion command was not found.\nTried twice.", ms = 9_000)
    val failed = card(call)!!
    assertEquals("failed" to "9s", stands(call))
    assertEquals("The companion command was not found.", failed.failure)
    assertNull(failed.result)
    assertEquals("It did not say why.", card(agent("a", "codex:codex-rescue", ToolStatus.FAILED, output = " \n"))!!.failure)
    // One the end of the turn cut off did not fail by itself.
    val cut = agent("a", "codex:codex-rescue", ToolStatus.FAILED, interrupted = true)
    assertEquals("interrupted", stands(cut).first)
    assertNull(card(cut)!!.failure)
    // One that the user refused ran for no time.
    val choices = listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))
    val refused = TranscriptItem.Permission("perm-a", "t1-tool-a", "Run it?", choices, "reject", true)
    assertEquals("rejected" to "", stands(cut, refused))
    // The clock does not count the time of the user.
    assertEquals("", stands(agent("a", "Explore", ToolStatus.PENDING), refused.copy(chosenId = null, resolved = false), running = true).second)
  }

  @Test
  fun `a subagent of any plugin, and one with a kind of its own, has a card by its role`() {
    assertEquals("Superpowers · code reviewer" to "Sp", card(agent("a", "superpowers:code-reviewer"))!!.let { it.title to it.mark })
    assertEquals("acme · lint" to null, card(agent("a", "acme:lint"))!!.let { it.title to it.mark })
    assertEquals("Explore" to null, card(agent("a", "Explore"))!!.let { it.title to it.mark })
  }

  @Test
  fun `a subagent with no kind stays an ordinary subagent row`() {
    val row = rows(agent("a", null)).single() as WorkRow.Agent
    assertNull(row.card)
    assertEquals("Subagent" to "Review the last commit", row.line.verb to row.line.target)
    assertNull((rows(agent("a", "  ")).single() as WorkRow.Agent).card)
  }

  @Test
  fun `the steps of a check stay under its card`() {
    val row = rows(agent("a", "codex:codex-rescue", output = findings), step("s1", "a"), step("s2", "a")).single() as WorkRow.Agent
    assertEquals(2, row.steps)
    assertEquals("Review the last commit", row.line.target)
  }

  @Test
  fun `several subagents in a row are one group that counts them, the running ones first`() {
    val rows = rows(
      agent("a", "codex:codex-rescue", output = findings), agent("b", null, ToolStatus.RUNNING), agent("c", "Explore"), step("s", "b", ToolStatus.RUNNING),
      running = true,
    )
    val group = rows.single() as WorkRow.Agents
    assertEquals("3 subagents · 1 running", group.title)
    assertEquals(listOf("t1-tool-b", "t1-tool-a", "t1-tool-c"), group.agents.map { it.line.key })
    assertEquals("group:t1-tool-a", group.key)
    assertEquals("2 subagents", (rows(agent("a", "Explore"), agent("b", null)).single() as WorkRow.Agents).title)
    // One subagent alone is no group.
    assertTrue(rows(agent("a", "Explore")).single() is WorkRow.Agent)
  }

  @Test
  fun `a group counts a subagent that runs in the background as one that runs, also when no turn is open`() {
    val launched = agent("a", "codex:codex-rescue", output = receipt, answered = false)
    fun group(state: j3.threads.BackgroundState, running: Boolean) =
      rows(agent("b", "Explore"), launched, running = running, behind = mapOf("t1-tool-a" to behind(state))).single() as WorkRow.Agents
    for (running in listOf(true, false)) {
      val group = group(j3.threads.BackgroundState.RUNNING, running)
      assertEquals("2 subagents · 1 running", group.title, "turn open: $running")
      assertEquals(listOf("t1-tool-a", "t1-tool-b"), group.agents.map { it.line.key })
      // It stays the group of its first call, and it is not held open.
      assertEquals("group:t1-tool-b" to false, group.key to group.forcedOpen)
    }
    for (state in listOf(j3.threads.BackgroundState.FINISHED, j3.threads.BackgroundState.STOPPED, j3.threads.BackgroundState.GONE)) {
      assertEquals("2 subagents", group(state, running = false).title, "$state")
    }
    // One of each kind: the call that is open, and the one in the background.
    val both = rows(agent("b", null, ToolStatus.RUNNING), launched, agent("c", "Explore"), running = true, behind = mapOf("t1-tool-a" to behind(j3.threads.BackgroundState.RUNNING)))
    assertEquals("3 subagents · 2 running", (both.single() as WorkRow.Agents).title)
  }

  @Test
  fun `thirty subagents are one line until it is opened, and a request inside opens it`() {
    val many = (1..30).map { agent("a$it", "Explore", ToolStatus.RUNNING) }.toTypedArray()
    val group = rows(*many, running = true).single() as WorkRow.Agents
    assertEquals("30 subagents · 30 running", group.title)
    assertFalse(group.openAtFirst)
    assertFalse(group.forcedOpen)
    assertFalse(agentsOpen(emptyMap(), group))
    assertTrue(agentsOpen(mapOf(group.key to true), group))
    val few = rows(agent("a", "Explore"), agent("b", "Explore")).single() as WorkRow.Agents
    assertTrue(agentsOpen(emptyMap(), few))
    assertFalse(agentsOpen(mapOf(few.key to false), few))
    val choices = listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))
    val asking = rows(
      *many, step("s", "a7", ToolStatus.PENDING), TranscriptItem.Permission("perm-s", "t1-tool-s", "Run it?", choices, null, false), running = true,
    ).single() as WorkRow.Agents
    assertTrue(asking.forcedOpen)
    assertTrue(agentsOpen(mapOf(asking.key to false), asking))
  }

  @Test
  fun `folded, a group shows only its subagents that must not be hidden, and a line in one is found through it`() {
    val rows = rows(agent("a", "Explore"), agent("b", "Explore"), step("s", "b", ToolStatus.FAILED))
    val group = rows.single() as WorkRow.Agents
    assertEquals(listOf("t1-tool-b"), outsideFold(rows).map { (it as WorkRow.Agent).line.key })
    assertEquals(listOf(group.key, "t1-tool-b", "t1-tool-s"), keysToOpen(rows, "t1-tool-s"))
    assertEquals(listOf(group.key, "t1-tool-a"), keysToOpen(rows, "t1-tool-a"))
    assertEquals(1, stepCount(rows))
  }

  @Test
  fun `a long result is folded to its first lines`() {
    val text = (1..20).joinToString("\n") { "line $it" }
    assertEquals(Folded((1..6).joinToString("\n") { "line $it" }, more = true), foldedResult(text))
    assertEquals(Folded("short\nanswer", more = false), foldedResult("short\nanswer"))
    val wide = "w".repeat(2_000)
    assertEquals(Folded("w".repeat(600) + "…", more = true), foldedResult(wide))
    assertEquals(Folded("", more = false), foldedResult(""))
  }

  @Test
  fun `a check that ended without an answer has no result, and what it was asked is not taken for one`() {
    val done = agent("a", "codex:codex-rescue", output = findings, answered = false)
    assertEquals("done" to "4m 0s", stands(done))
    assertNull(card(done)!!.result)
    val failed = card(agent("a", "codex:codex-rescue", ToolStatus.FAILED, output = "Review this:\n- one", answered = false))!!
    assertEquals("It did not say why.", failed.failure)
  }

  @Test
  fun `a closed group still shows its subagents that failed or have a failed step`() {
    val many = (1..30).map { agent("a$it", "Explore") }.toTypedArray()
    val group = rows(*many, agent("bad", "Explore", ToolStatus.FAILED, output = "broke"), step("s", "a7", ToolStatus.FAILED)).single() as WorkRow.Agents
    assertFalse(agentsOpen(emptyMap(), group))
    assertEquals(listOf("t1-tool-a7", "t1-tool-bad"), agentsShown(group, open = false).map { it.line.key })
    assertEquals(group.agents, agentsShown(group, open = true))
  }

  @Test
  fun `the result is drawn up to a length, and says so when it is longer`() {
    assertEquals("abc" to false, drawnResult("abc", 3))
    assertEquals("abc" to true, drawnResult("abcd", 3))
  }

  @Test
  fun `a call saved before j3 knew whether it was answered shows its saved text as its result`() {
    val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    val line = """{"type":"ToolCall","key":"t1-tool-a","title":"Review the last commit","kind":"think","status":"DONE","output":"## Findings\n\n1. First\n","startedAt":1000,"endedAt":241000,"toolName":"Agent","subject":"codex:codex-rescue"}"""
    val saved = json.decodeFromString(TranscriptItem.serializer(), line) as TranscriptItem.ToolCall
    assertNull(saved.answered)
    val done = card(saved)!!
    // Shown, and not counted: the text may be what the subagent was asked, and a count of that is no count of findings.
    assertEquals("## Findings\n\n1. First\n", done.result)
    assertEquals("done" to "4m 0s", stands(saved))
    assertEquals("1 finding" to "4m 0s", stands(saved.copy(answered = true)))
    val failed = card(saved.copy(status = ToolStatus.FAILED, output = "It broke.\nmore"))!!
    assertEquals("It broke.", failed.failure)
    // What the reducer makes is known not to be answered until it is.
    val reducer = j3.threads.TranscriptReducer(1)
    val made = reducer.apply(j3.agents.AgentEvent.ToolCallStarted("a", "Review", "think", toolName = "Agent", subject = "codex:codex-rescue")) as TranscriptItem.ToolCall
    assertEquals(false, made.answered)
    val late = j3.threads.TranscriptReducer(1).apply(j3.agents.AgentEvent.ToolCallUpdated("b", ToolStatus.RUNNING, null, null, null)) as TranscriptItem.ToolCall
    assertEquals(false, late.answered)
  }

  @Test
  fun `the counts kept are bounded by the text they hold, and a result too long to count is not kept`() {
    val cache = FindingsCache(maxChars = 1_000)
    val small = "## Findings\n- one\n" + "x".repeat(300)
    assertEquals(1, cache.of(small))
    assertEquals(small.length, cache.retained)
    assertEquals(1, cache.of(small))
    assertEquals(small.length, cache.retained)
    // A result over the limit of what is counted is answered without being kept, however much may be kept.
    val huge = "## Findings\n- one\n" + "y".repeat(250_000)
    assertNull(cache.of(huge))
    assertEquals(small.length, cache.retained)
    val wide = FindingsCache(maxChars = 10_000_000)
    assertNull(wide.of(huge))
    assertEquals(0, wide.retained)
    assertEquals(1, wide.of(small))
    assertEquals(small.length, wide.retained)
    // More than the bound: what was kept is let go.
    repeat(10) { n -> cache.of("## Findings\n- $n\n" + "z".repeat(300)) }
    assertTrue(cache.retained <= 1_000, cache.retained.toString())
  }
}
