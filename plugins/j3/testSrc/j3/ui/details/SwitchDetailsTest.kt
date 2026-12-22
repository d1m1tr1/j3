package j3.ui.details

import j3.threads.AgentIdentity
import j3.threads.AgentSegment
import j3.threads.J3Thread
import j3.threads.PreviousAgent
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.ui.AgentBefore
import j3.ui.TipKind
import j3.ui.TipLine
import j3.ui.agentsBefore
import j3.ui.threadAgents
import j3.ui.threadsPanelState
import j3.ui.tipLines
import j3.usage.ThreadUsage
import j3.usage.UsageLimit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.ZoneOffset

/** Details and the card of the thread row, in a thread that had more than one agent (#82, S6). */
class SwitchDetailsTest {
  private val names = mapOf("claude" to "Claude Code", "codex" to "Codex")
  private fun user(turn: Int, agent: String?) = TranscriptItem.UserMessage("t$turn-u", "m$turn", agentId = agent)

  private val one = J3Thread("t1", "Totals", "/x/shop", "claude", null, ThreadState.IDLE, null, 0, 0)
  private val two = one.copy(
    agentId = "codex", segment = 1, usage = ThreadUsage(18_000, 272_000, limits = listOf(UsageLimit("five_hour", null, 12.0, 13_200)), limitsAt = 1),
    segments = listOf(AgentSegment(0, AgentIdentity("claude"), "Claude Code", ThreadUsage(90_000, 200_000, cost = 0.42, currency = "USD", limits = listOf(UsageLimit("five_hour", null, 77.0, 3_600)), limitsAt = 1))),
  )
  private val items = listOf(user(1, null), user(2, null), user(3, null), user(4, "codex"), user(5, "codex"))

  private fun agents(thread: J3Thread = two, visible: List<TranscriptItem> = items) = threadAgents(thread, visible, names::get)
  private fun grid(thread: J3Thread = two, visible: List<TranscriptItem> = items) = usage(thread.usage, 0, "/status", visible.size, agents(thread, visible))!!.grid
  private fun rows(thread: J3Thread = two, visible: List<TranscriptItem> = items) =
    threadRows(thread, "Codex", visible.size, 3_600_000, ZoneOffset.UTC, true, agents = agents(thread, visible)).filter { it.name == "Agent" || it.name == "Before" }

  @Test
  fun `Usage has one line for each agent, with its cost and its visible turns, and names who reported the context and the limits`() {
    assertEquals(listOf(FactRow("Codex", "not reported", "· 2 turns"), FactRow("Claude Code", "$0.42", "· 3 turns")), grid())
    val usage = usage(two.usage, 0, null, 5, agents())!!
    assertEquals("of 272k · Codex", usage.size)
    assertEquals(listOf("Codex 5-hour limit: 12% used · resets in 3h 40m"), usage.lines)
  }

  @Test
  fun `two segments of one agent are one line, and costs in two currencies are not added`() {
    val back = two.copy(
      agentId = "claude", segment = 2, usage = ThreadUsage(1, 10, cost = 0.10, currency = "USD"),
      segments = two.segments + AgentSegment(1, AgentIdentity("codex"), "Codex", ThreadUsage(1, 10, cost = 1.5, currency = "EUR")) +
                 AgentSegment(1, AgentIdentity("codex"), "Codex", ThreadUsage(1, 10, cost = 2.0, currency = "USD")),
    )
    val visible = items + user(6, "claude")
    assertEquals(listOf(FactRow("Claude Code", "$0.52", "· 4 turns"), FactRow("Codex", "$2.00 + 1.50 EUR", "· 2 turns")), grid(back, visible))
    assertEquals(listOf(FactRow("Agent", "Claude Code", "· since turn 6", agent = "claude"), FactRow("Before", "Codex", "· turns 4–5", agent = "codex")), rows(back, visible))
  }

  @Test
  fun `Thread says since which turn the agent answers and who did the turns before, the newest first`() {
    assertEquals(listOf(FactRow("Agent", "Codex", "· since turn 4", agent = "codex"), FactRow("Before", "Claude Code", "· turns 1–3", agent = "claude")), rows())
    val three = two.copy(agentId = "gemini", segment = 2, segments = two.segments + AgentSegment(1, AgentIdentity("codex"), "Codex"))
    assertEquals(listOf("Codex" to "· turns 4–5", "Claude Code" to "· turns 1–3"), rows(three, items + user(6, "gemini")).drop(1).map { it.value to it.dim })
    // An agent that is gone from Settings keeps its name, and turns that do not follow each other are counted.
    val mixed = listOf(user(1, "claude"), user(2, "codex"), user(3, "claude"), user(4, "codex"))
    assertEquals("· 2 turns", rows(two, mixed).last().dim)
  }

  @Test
  fun `before the first message to the new agent it has no turn yet, and after a rewind the turns are those on show`() {
    val waits = one.copy(agentId = "codex", segment = 1, opening = true, previous = PreviousAgent(AgentIdentity("claude"), "Claude Code", 0, usage = ThreadUsage(1, 10, cost = 0.42)))
    val shown = items.take(3)
    assertEquals(listOf(FactRow("Agent", "Codex", "· no turn yet", agent = "codex"), FactRow("Before", "Claude Code", "· turns 1–3", agent = "claude")), rows(waits, shown))
    assertEquals(listOf(FactRow("Codex", "not reported"), FactRow("Claude Code", "$0.42", "· 3 turns")), grid(waits, shown))
    assertEquals("· turns 1–2", rows(two, listOf(items[0], items[1], items[3])).last().dim)
    // All turns of the one before are hidden: it is named with none.
    assertEquals(FactRow("Before", "Claude Code", "", agent = "claude"), rows(two, items.drop(3)).last())
  }

  @Test
  fun `the folded line names the agent whose cost it says`() {
    fun folded(thread: J3Thread) = usage(thread.usage, 0, null, 5, agents(thread))!!.summary
    assertEquals("Claude Code $0.42", folded(two.copy(usage = null)))
    assertEquals("Codex $1.00", folded(two.copy(usage = ThreadUsage(0, 0, cost = 1.0))))
    assertEquals("context 18k of 272k", folded(two))
  }

  @Test
  fun `an agent that is gone keeps the name with which it took the thread over`() {
    val sent = j3.threads.SentHandover(1, "a", "custom:mine", "My agent", "My agent", "text", j3.threads.HandoverState.TAKEN)
    val thread = two.copy(agentId = "custom:mine")
    val shown = items.take(3) + TranscriptItem.UserMessage("t4-u", "m4", agentId = "custom:mine", handover = sent)
    assertEquals("My agent", threadAgents(thread, shown, names::get)!!.now.name)
    assertEquals("My agent", j3.ui.chat.turnAgents(shown, thread, names::get)!!(shown.last())!!.name)
  }

  @Test
  fun `the turns before are read again after a rewind that comes behind its thread's record, and only for a thread that is asked for`() {
    val cache = j3.ui.AgentsBefore(names::get, { transcripts[it] }) { error("read") }
    transcripts["t1"] = items
    assertEquals("turns 1–3", cache.of(two).single().turns)
    transcripts["t1"] = items + TranscriptItem.Cut("cut-1", "t3-u", 1)
    assertEquals("turns 1–2", cache.of(two).single().turns)
    assertEquals(emptyList<AgentBefore>(), cache.of(one.copy(id = "never read")))
    // Not in memory: read once for each record.
    var reads = 0
    val cold = j3.ui.AgentsBefore(names::get, { null }) { reads++; items }
    repeat(3) { assertEquals("turns 1–3", cold.of(two).single().turns) }
    cold.of(two.copy(title = "x"))
    assertEquals(2, reads)
  }

  private val transcripts = HashMap<String, List<TranscriptItem>>()

  @Test
  fun `one agent - Details and the card are as before`() {
    assertNull(agents(one, items.take(3)))
    val usage = ThreadUsage(84_000, 200_000, cost = 0.42)
    assertEquals(usage(usage, 0, null, 3), usage(usage, 0, null, 3, agents(one, items.take(3))))
    assertEquals(threadRows(one, "Claude", 3, 0, ZoneOffset.UTC, true), threadRows(one, "Claude", 3, 0, ZoneOffset.UTC, true, agents = null))
    assertEquals(emptyList<AgentBefore>(), agentsBefore(one, items.take(3), names::get))
  }

  @Test
  fun `the card of the row names the agent before, and the row only the one that answers now`() {
    val before = agentsBefore(two, items, names::get)
    assertEquals(listOf(AgentBefore("claude", "Claude Code", "turns 1–3")), before)
    val row = threadsPanelState(listOf(two), nowMs = 0, before = { if (it.id == "t1") before else emptyList() }).groups.flatMap { it.rows }.single()
    assertEquals("codex", row.agentId)
    assertEquals(listOf(TipKind.Agent, TipKind.Agent), tipLines(row).take(2).map { it.kind })
    assertEquals(TipLine(TipKind.Agent, "Claude Code", "before, turns 1–3", agentId = "claude"), tipLines(row)[1])
    assertEquals(TipLine(TipKind.Agent, "Claude Code", "before", agentId = "claude"), tipLines(row.copy(before = listOf(AgentBefore("claude", "Claude Code", ""))))[1])
  }
}
