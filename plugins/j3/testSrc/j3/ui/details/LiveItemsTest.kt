package j3.ui.details

import j3.sessions.EndedBy
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveProvider
import j3.sessions.LiveSignal
import j3.sessions.LiveState
import j3.sessions.LiveWorkState
import j3.sessions.Owner
import j3.sessions.ProcIdentity
import j3.sessions.StopAttempt
import j3.sessions.StopFailure
import j3.sessions.StopStep
import j3.sessions.apply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/** The items and groups of live work in Details › Now, as board #79 L2 to L4 draws them (#79 Task 10). */
class LiveItemsTest {
  private val owner = Owner(1, "s-1")
  private val pid = ProcIdentity(48211, Instant.parse("2026-12-21T10:00:00Z"))
  private val dev = "npm run dev -- --port 5173 --host 127.0.0.1"
  private val min = 60_000L

  private fun entry(key: String = "bg-a", what: String = dev, kind: LiveKind = LiveKind.COMMAND, startedAt: Long = 0, identity: ProcIdentity? = pid) =
    LiveEntry(key, "task-$key", kind, LiveProvider.CLAUDE, owner, what, what, startedAt, identity = identity)

  /** A reply that started at 0 and ended at 1 minute, with [entries] started in it. */
  private fun state(vararg entries: LiveEntry, ended: Boolean = true): LiveWorkState {
    var s = apply(LiveWorkState(), LiveSignal.TurnStarted(1, 0))
    for (e in entries) s = apply(s, LiveSignal.Started(e))
    return if (ended) apply(s, LiveSignal.TurnEnded(1, min)) else s
  }

  private fun LiveWorkState.with(vararg signals: LiveSignal) = signals.fold(this) { s, x -> apply(s, x) }

  private fun item(s: LiveWorkState, key: String = "bg-a", now: Long = 14 * min + 2_000, turnRuns: Boolean = false, queued: Boolean = false, agent: Boolean = true) =
    liveItem(s.entries.single { it.key == key }, s, turnRuns, queued, agent, now)

  private fun ends(item: LiveItem) = item.end.joinToString(" · ") { it.text }

  @Test
  fun `Running shows only its time - Stopping shows Stopping…`() {
    val running = item(state(entry()))
    assertEquals("14m 02s", ends(running))
    assertEquals(ItemMark.Ring, running.mark)
    assertFalse(running.ended)
    val stopping = item(state(entry()).with(LiveSignal.StopAsked("bg-a", owner, StopAttempt(1, StopStep.ASKED), 2 * min)))
    assertEquals("Stopping…", ends(stopping))
    assertEquals(ItemMark.Ring, stopping.mark)
  }

  @Test
  fun `the said text is Command, the command, Running, 14 minutes`() {
    assertEquals("Command, $dev, Running, 14 minutes", item(state(entry())).said)
    assertEquals("Subagent, Check the changelog against the tags, Running, 6 minutes",
                 item(state(entry(what = "Check the changelog against the tags", kind = LiveKind.SUBAGENT)), now = 6 * min + 11_000).said)
  }

  @Test
  fun `an ended item with an exit says it and its time`() {
    val s = state(entry(what = "pytest -q tests/live --maxfail=1")).with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 72_000))
    val it = item(s)
    assertEquals("exit 0 · 1m 12s", ends(it))
    assertEquals(ItemMark.Closed, it.mark)
    assertTrue(it.ended)
    assertEquals("Command, pytest -q tests/live --maxfail=1, Ended, exit 0, 1m 12s", it.said)
    // It ended after the reply: the fold says the agent was not woken.
    assertEquals("Ended after the reply · the agent was not woken.", it.note)
    assertNull(it.stop)
  }

  @Test
  fun `an ended item with no result says Ended and its time`() {
    val s = state(entry(identity = pid)).with(LiveSignal.ProcessGone("bg-a", owner, pid, 72_000, 0, 1))
    assertEquals("Ended · 1m 12s", ends(item(s)))
  }

  @Test
  fun `a Stop of the user reads Stopped, with Stopped in ink, and its fold says the signal`() {
    val s = state(entry()).with(
      LiveSignal.StopAsked("bg-a", owner, StopAttempt(1, StopStep.ASKED), 57 * min),
      LiveSignal.StopStepDone("bg-a", owner, 1, StopStep.TERM, 57 * min + 5_000),
      LiveSignal.ProcessGone("bg-a", owner, pid, 57 * min + 29_000, 0, 1),
    )
    val it = item(s)
    assertEquals("Stopped · 57m 29s", ends(it))
    assertEquals(EndTone.Ink, it.end.first().tone)
    assertEquals("Stopped by you · the process ended on SIGTERM.", it.note)
    assertEquals("Command, $dev, Stopped, 57m 29s", it.said)
    val agent = state(entry()).with(LiveSignal.StopAsked("bg-a", owner, StopAttempt(1, StopStep.ASKED), 57 * min), LiveSignal.RecordEnded("bg-a", owner, LiveState.STOPPED, 137, 57 * min + 3_000))
    assertEquals("Stopped by you · the agent ended it.", item(agent).note)
  }

  @Test
  fun `a kill by the agent's tool reads killed, and its fold says so with the exit when known`() {
    val tool = state(entry()).with(LiveSignal.ToolStopped("bg-a", owner, 57 * min + 22_000))
    assertEquals("killed · 57m 22s", ends(item(tool)))
    assertEquals("The agent ended it: its output says [killed].", item(tool).note)
    assertEquals("Command, $dev, Ended, killed, 57m 22s", item(tool).said)
    val record = state(entry()).with(LiveSignal.RecordEnded("bg-a", owner, LiveState.STOPPED, 137, 57 * min + 22_000))
    assertEquals("The agent ended it: its output says [killed]. Exit 137.", item(record).note)
  }

  @Test
  fun `a failure reads Failed in danger with its exit, and its mark is the failed ring`() {
    val s = state(entry(what = "cargo test -p j3-core --release")).with(LiveSignal.RecordEnded("bg-a", owner, LiveState.FAILED, 101, 2 * min + 3_000))
    val it = item(s)
    assertEquals("Failed · exit 101 · 2m 03s", ends(it))
    assertEquals(EndTone.Danger, it.end.first().tone)
    assertEquals(ItemMark.Failed, it.mark)
  }

  @Test
  fun `an item that ended with its session says so`() {
    val s = state(entry()).with(LiveSignal.AgentExited(owner, 3 * min))
    assertEquals("ended with session", ends(item(s)))
  }

  @Test
  fun `a subagent has the dashed mark while it runs, and the closed or failed ring once it ended`() {
    val agent = entry(what = "Check the changelog", kind = LiveKind.SUBAGENT, identity = null)
    assertEquals(ItemMark.Dashed, item(state(agent)).mark)
    assertEquals(ItemMark.Closed, item(state(agent).with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, null, 3 * min))).mark)
    assertEquals(ItemMark.Failed, item(state(agent).with(LiveSignal.RecordEnded("bg-a", owner, LiveState.FAILED, null, 3 * min))).mark)
    assertFalse(item(state(agent)).code)
    assertTrue(item(state(entry())).code)
  }

  @Test
  fun `Stop's tooltip asks the agent, ends the process with no agent, and waits for the turn`() {
    val s = state(entry())
    assertEquals("Stop · asks the agent, then ends it", item(s).stopTip)
    assertTrue(item(s).stop!!.enabled)
    assertEquals("Stop · ends the process", item(s, agent = false).stopTip)
    assertEquals("Stop the turn first", item(s, turnRuns = true).stopTip)
    assertFalse(item(s, turnRuns = true).stop!!.enabled)
    assertEquals("Send or remove the queued messages first", item(s, queued = true).stopTip)
    // No kept identity (Rulings 13, 16): asks only; with no agent, off.
    val none = state(entry(identity = null))
    assertEquals("Stop · asks the agent; j3 cannot end this one", item(none).stopTip)
    assertTrue(item(none).stop!!.enabled)
    assertEquals("Stop · j3 cannot end this process", item(none, agent = false).stopTip)
    assertFalse(item(none, agent = false).stop!!.enabled)
    val stopping = item(s.with(LiveSignal.StopAsked("bg-a", owner, StopAttempt(1, StopStep.ASKED), 2 * min)))
    assertEquals("Stopping…", stopping.stopTip)
    assertFalse(stopping.stop!!.enabled)
  }

  @Test
  fun `the stop notices show under the item`() {
    val asked = state(entry()).with(LiveSignal.StopAsked("bg-a", owner, StopAttempt(1, StopStep.ASKED), 2 * min), LiveSignal.StopStepDone("bg-a", owner, 1, StopStep.TERM, 2 * min + 5_000))
    assertEquals(Notice("Asked the agent 5 s ago; ending the process.", warning = false), item(asked).notice)
    val outlived = asked.with(LiveSignal.StopFailed("bg-a", owner, 1, StopFailure.OUTLIVED, 2 * min + 9_000))
    assertEquals(Notice("Could not stop it: the process (pid 48211) still runs. Stop tries again.", warning = true), item(outlived).notice)
    val none = state(entry(identity = null)).with(LiveSignal.StopAsked("bg-a", owner, StopAttempt(1, StopStep.ASKED), 2 * min), LiveSignal.StopFailed("bg-a", owner, 1, StopFailure.NO_AUTHORITY, 2 * min + 9_000))
    assertEquals(Notice("Still running · the agent did not stop it", warning = true), item(none).notice)
  }

  @Test
  fun `during a turn ended items stay out - after the reply they gather under Ended, newest first`() {
    val during = state(entry("bg-a"), entry("bg-b"), ended = false).with(LiveSignal.RecordEnded("bg-b", owner, LiveState.ENDED, 0, 30_000))
    val g = liveGroups(during, turnRuns = true, queued = false, agentAlive = true, openedOnto = false, now = 40_000)
    assertFalse(g.reply)
    assertEquals(listOf("bg-a"), g.background!!.map { it.key })
    assertNull(g.ended)
    val after = state(entry("bg-a"), entry("bg-b"), entry("bg-c")).with(
      LiveSignal.RecordEnded("bg-b", owner, LiveState.ENDED, 0, 2 * min), LiveSignal.RecordEnded("bg-c", owner, LiveState.FAILED, 1, 3 * min),
    )
    val a = liveGroups(after, turnRuns = false, queued = false, agentAlive = true, openedOnto = false, now = 4 * min)
    assertTrue(a.reply)
    assertEquals(listOf("bg-a"), a.background!!.map { it.key })
    assertEquals(listOf("bg-c", "bg-b"), a.ended!!.map { it.key })
  }

  @Test
  fun `with no entry there is no group - Background 0 with the empty line only when opened onto it`() {
    val empty = liveGroups(LiveWorkState(), turnRuns = false, queued = false, agentAlive = true, openedOnto = true, now = 0)
    assertNull(empty.background)
    assertNull(empty.ended)
    val ended = state(entry()).with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 2 * min))
    val closed = liveGroups(ended, turnRuns = false, queued = false, agentAlive = true, openedOnto = false, now = 3 * min)
    assertNull(closed.background)
    assertFalse(closed.emptyLine)
    val opened = liveGroups(ended, turnRuns = false, queued = false, agentAlive = true, openedOnto = true, now = 3 * min)
    assertEquals(emptyList<LiveItem>(), opened.background)
    assertTrue(opened.emptyLine)
    assertEquals("Nothing runs in the background now.", LIVE_EMPTY_LINE)
  }

  @Test
  fun `the header says Working in background and The reply ended 3m ago while work lives`() {
    val g = liveGroups(state(entry()), turnRuns = false, queued = false, agentAlive = true, openedOnto = false, now = 4 * min)
    assertEquals("Working in background", g.header)
    assertEquals("The reply ended 3m ago.", g.headerLine)
    val done = liveGroups(state(entry()).with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 2 * min)), false, false, true, false, 4 * min)
    assertNull(done.header)
    assertNull(done.headerLine)
  }

  @Test
  fun `a command's words are one line with no control or direction character`() {
    val it = item(state(entry(what = "echo a\nb‮c\td")))
    assertEquals("echo a b c d", it.what)
    assertFalse(it.said.any { it == '\n' || it == '‮' })
  }

  @Test
  fun `the counts in the group heads equal the thread's live counts`() {
    val s = state(entry("bg-a"), entry("bg-b", kind = LiveKind.SUBAGENT, identity = null))
    val g = liveGroups(s, false, false, true, false, 4 * min)
    assertEquals(s.counts.commands + s.counts.subagents, g.background!!.size)
    assertEquals("Background", groupHead(LiveGroup.Background))
    assertEquals("Ended", groupHead(LiveGroup.Ended))
    assertEquals("Reply", groupHead(LiveGroup.Reply))
  }

  @Test
  fun `the buttons are named after the item`() {
    val it = item(state(entry()))
    assertEquals("Show in chat: $dev", it.showSaid)
    assertEquals("Stop: $dev", it.stopSaid)
  }

  @Test
  fun `a direct Stop with no agent says no ask, and an outlived Stop names the process that lives`() {
    // Codex on cce4ff44e135.
    val direct = state(entry()).with(
      LiveSignal.StopAsked("bg-a", owner, StopAttempt(1, StopStep.ASKED, asked = false), 2 * min), LiveSignal.StopStepDone("bg-a", owner, 1, StopStep.TERM, 2 * min),
    )
    assertNull(item(direct).notice)
    val outlived = direct.with(LiveSignal.StopFailed("bg-a", owner, 1, StopFailure.OUTLIVED, 2 * min + 9_000, pid = 48300))
    assertEquals("Could not stop it: the process (pid 48300) still runs. Stop tries again.", item(outlived).notice?.text)
  }

  @Test
  fun `a stopping item says no time, and an end with no result has no note`() {
    val stopping = item(state(entry()).with(LiveSignal.StopAsked("bg-a", owner, StopAttempt(1, StopStep.ASKED), 2 * min)))
    assertEquals("Command, $dev, Stopping…", stopping.said)
    val noResult = state(entry()).with(LiveSignal.ProcessGone("bg-a", owner, pid, 3 * min, 0, 1))
    assertNull(item(noResult).note)
  }

  @Test
  fun `Background 0 shows when opened onto it also after a restart, with no reply`() {
    val restored = apply(LiveWorkState(), LiveSignal.Started(entry())).with(LiveSignal.ProcessGone("bg-a", owner, pid, 3 * min, 0, 1))
    val g = liveGroups(restored, turnRuns = false, queued = false, agentAlive = false, openedOnto = true, now = 4 * min)
    assertEquals(emptyList<LiveItem>(), g.background)
    assertTrue(g.emptyLine)
  }

  @Test
  fun `a restored reply with live work still folds its steps under Reply · done`() {
    val restored = apply(LiveWorkState(), LiveSignal.Started(entry()))
    assertTrue(liveGroups(restored, false, false, false, false, 4 * min).reply)
  }

  @Test
  fun `the header follows the groups - Working in background while work lives, else no longer`() {
    val working = ActivityHeader("Working in background", j3.ui.kit.DotState.Working, "Turn 39")
    val live = liveGroups(state(entry()), false, false, true, false, 4 * min)
    assertEquals("Working in background", liveHeader(ActivityHeader("Working", j3.ui.kit.DotState.Working, "Turn 39"), live).label)
    val ended = liveGroups(state(entry()).with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 2 * min)), false, false, true, false, 4 * min)
    assertEquals(ActivityHeader("Done", j3.ui.kit.DotState.Idle, "Turn 39"), liveHeader(working, ended))
    val failed = ActivityHeader("Failed", j3.ui.kit.DotState.Failed, "Turn 39")
    assertEquals(failed, liveHeader(failed, live))
  }

  @Test
  fun `the whole command keeps all its lines, each plain and masked`() {
    val whole = j3.threads.wholeCommand("export TOKEN=ghp_abcdefghijklmnopqrstuvwxyz0123456789\nnpm run dev\tnow\n")!!
    assertEquals(2, whole.lines().size)
    assertFalse(whole.contains("ghp_abcdefghijklmnopqrstuvwxyz0123456789"))
    assertEquals("npm run dev now", whole.lines()[1])
    assertNull(j3.threads.wholeCommand(null))
  }

  @Test
  fun `a command line that was cut loses the word the cut goes through`() {
    val whole = j3.threads.wholeCommand("curl -H 'Authorization: Bearer abcdefgh…")!!
    assertFalse(whole.contains("abcdefgh"), whole)
    assertTrue(whole.endsWith("…"), whole)
  }

  @Test
  fun `a reused Codex id keeps both items while only the new one offers Stop`() {
    val first = entry("bg-first").copy(taskId = "command:one", provider = LiveProvider.CODEX)
    val second = entry("bg-second", startedAt = 2_000).copy(taskId = "command:one", provider = LiveProvider.CODEX)
    val ended = state(first).with(LiveSignal.CodexEnded("bg-first", owner, LiveState.ENDED, 0, 1_500))
    assertNull(liveItem(ended.entries.single { it.key == "bg-first" }, ended, false, false, true, 1_600).stop)
    // In the same reply the id is used again: both items, only the new one with Stop.
    val s = apply(ended, LiveSignal.Started(second))
    val g = liveGroups(s, false, false, true, false, 4_000)
    assertEquals(listOf("bg-second"), g.background!!.map { it.key })
    assertTrue(g.background!!.single().stop != null)
    assertEquals(listOf("bg-first"), g.ended!!.map { it.key })
  }
}
