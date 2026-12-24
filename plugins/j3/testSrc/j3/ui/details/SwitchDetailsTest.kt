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

  private val program = j3.agents.InstalledProgram("codex", "/x/bin/codex", "/x/bin/codex", j3.agents.FileMark("/x/bin/codex", 1, 1), located = false, script = false)
  private fun ready(version: String?, updates: Boolean = true, minimum: String? = null) = j3.agents.Readiness("codex", j3.agents.ProgramFound.There(program), version, minimum, null, updates)
  private fun version(
    ran: String? = "2.1.352", installed: String? = ran, out: String? = null, live: List<j3.sessions.LiveEntry> = emptyList(), canResume: Boolean = true, connected: Boolean = true, updates: Boolean = true,
    of: String = "codex", minimum: String? = null, press: j3.ui.chat.UpdatePress = j3.ui.chat.UpdatePress("Runs: codex update", true),
  ) = versionRow(VersionFacts("codex", "Codex", j3.sessions.RanVersion(of, ran, canResume), connected, live, ready(installed, updates, minimum), out?.let { j3.agents.Offer.Newer(it) }, press))
  private fun live(label: String, kind: j3.sessions.LiveKind = j3.sessions.LiveKind.COMMAND) = j3.sessions.LiveEntry(label, label, kind, j3.sessions.LiveProvider.entries.first(), j3.sessions.Owner(1, "s"), label, label, 0)

  @Test
  fun `N90 - the row Version, word for word`() {
    assertEquals(FactRow("Version", "2.1.352"), version())
    val out = version(out = "2.1.357")!!
    assertEquals("2.1.352" to "· 2.1.357 is out", out.value to out.dim)
    assertEquals(FactLink("Update", "codex", j3.settings.UpdateOffer("codex", "Codex", program, "2.1.352", "2.1.357"), true, "Runs: codex update"), out.link)
    val noCommand = version("0.60.0", out = "0.74.1", updates = false)!!
    assertEquals(listOf("0.60.0", "· 0.74.1 is out", FactLink("How to update", "codex")), listOf(noCommand.value, noCommand.dim, noCommand.link))
    fun next(live: List<j3.sessions.LiveEntry> = emptyList(), canResume: Boolean = true, connected: Boolean = true) =
      version(installed = "2.1.357", live = live, canResume = canResume, connected = connected).also { assertNull(it?.link) }?.let { "${it.value} ${it.dim}" }
    assertEquals("2.1.352 · 2.1.357 from your next message", next())
    assertEquals("2.1.352 · 2.1.357 when npm run dev has ended", next(listOf(live("npm run dev"))))
    assertEquals("2.1.352 · 2.1.357 when its background work has ended", next(listOf(live("npm run dev"), live("npm test"))))
    assertEquals("2.1.352 · 2.1.357 when its background work has ended", next(listOf(live("Look", j3.sessions.LiveKind.SUBAGENT))))
    assertEquals("2.1.352 · 2.1.357 when its agent starts again", next(canResume = false))
    // Nothing lives, but a start or an end of work is still expected: the restart waits for it.
    assertEquals("· 2.1.357 when its background work has ended", versionRow(VersionFacts("codex", "Codex", j3.sessions.RanVersion("codex", "2.1.352", true), true, emptyList(), ready("2.1.357"), null, unsettled = true))?.dim)
    // The agent is gone: the next message starts the installed one, whatever it could do.
    assertEquals("2.1.352 · 2.1.357 from your next message", next(canResume = false, connected = false))
  }

  @Test
  fun `N90 - no row before the agent has run or without a version, and none of the agent before`() {
    assertNull(version(ran = null, installed = "2.1.357"))
    assertNull(versionRow(VersionFacts("codex", "Codex", null, false, emptyList(), ready("2.1.357"), null)))
    assertNull(version(of = "claude"))
    // What j3 would not start is not promised, and an unreadable version says nothing.
    assertEquals(FactRow("Version", "2.1.352"), version(installed = "2.1.290", minimum = "2.1.327"))
    assertEquals(FactRow("Version", "2.1.352"), version(installed = null))
  }

  @Test
  fun `N90 - Update of the row is dim while threads work, and says why`() {
    val link = version(out = "2.1.357", press = j3.ui.chat.updatePress(program, "Codex", j3.agents.GateHeld(turns = 2), null))!!.link!!
    assertEquals(false to "2 Codex threads are working. Update when they have finished, so no turn loses its agent midway.", link.enabled to link.tip)
  }

  @Test
  fun `N90 - the version stands after the agents of the thread`() {
    val row = FactRow("Version", "2.1.352")
    assertEquals(listOf("Agent", "Before", "Version"), threadRows(two, "Codex", 5, 0, ZoneOffset.UTC, true, agents = agents(), version = row).map { it.name }.take(3))
    assertEquals(listOf("Agent", "Version"), threadRows(one, "Claude", 3, 0, ZoneOffset.UTC, true, version = row).map { it.name }.take(2))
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
