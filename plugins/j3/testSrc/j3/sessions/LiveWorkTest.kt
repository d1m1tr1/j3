package j3.sessions

import j3.threads.LiveCounts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class LiveWorkTest {
  private val owner = Owner(1, "s1")
  private val other = Owner(2, "s1")
  private val pid = ProcIdentity(4242, Instant.parse("2026-12-21T10:00:00.123456789Z"))

  private fun entry(key: String = "bg-a", kind: LiveKind = LiveKind.COMMAND, at: Long = 100, provider: LiveProvider = LiveProvider.CLAUDE, identity: ProcIdentity? = pid) =
    LiveEntry(key, "task-$key", kind, provider, owner, "sleep 60", "sleep 60", at, identity = identity)

  private fun LiveWorkState.with(vararg signals: LiveSignal): LiveWorkState = signals.fold(this) { s, signal -> apply(s, signal) }
  private fun LiveWorkState.of(key: String = "bg-a") = entries.single { it.key == key }

  /** A reply 1 that started at 10 and ended at 50, with the entry [e] running. */
  private fun afterReply(e: LiveEntry = entry()) = LiveWorkState().with(LiveSignal.TurnStarted(1, 10), LiveSignal.Started(e), LiveSignal.TurnEnded(1, 50))

  private fun stopping(e: LiveEntry = entry(), step: StopStep = StopStep.ASKED) =
    afterReply(e).with(LiveSignal.StopAsked(e.key, owner, StopAttempt(7, StopStep.ASKED), 200)).let {
      if (step == StopStep.ASKED) it else it.with(LiveSignal.StopStepDone(e.key, owner, 7, step, 250))
    }

  @Test
  fun `a start adds a RUNNING entry once, and a second start of the same key changes nothing`() {
    val once = LiveWorkState().with(LiveSignal.Started(entry()))
    assertEquals(LiveState.RUNNING, once.of().state)
    val twice = once.with(LiveSignal.Started(entry().copy(label = "other")))
    assertSame(once, twice)
  }

  @Test
  fun `the first end wins and writes endedAt once`() {
    val s = afterReply().with(
      LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 300),
      LiveSignal.RecordEnded("bg-a", owner, LiveState.FAILED, 1, 400),
      LiveSignal.ToolStopped("bg-a", owner, 500),
    )
    assertEquals(LiveState.ENDED, s.of().state)
    assertEquals(300L, s.of().endedAt)
    assertEquals(0, s.of().exit)
    assertEquals(EndedBy.RECORD, s.of().endedBy)
  }

  @Test
  fun `a STOPPING entry that ends by the record reads STOPPED and keeps its exit`() {
    val s = stopping(step = StopStep.TERM).with(LiveSignal.RecordEnded("bg-a", owner, LiveState.FAILED, 143, 300))
    assertEquals(LiveState.STOPPED, s.of().state)
    assertEquals(143, s.of().exit)
    assertEquals(EndedBy.STOP_TERM, s.of().endedBy)
  }

  @Test
  fun `a kill by the agent's tool is STOPPED with source TOOL`() {
    val s = afterReply().with(LiveSignal.ToolStopped("bg-a", owner, 300))
    assertEquals(LiveState.STOPPED, s.of().state)
    assertEquals(EndedBy.TOOL, s.of().endedBy)
    assertEquals(300L, s.of().endedAt)
  }

  @Test
  fun `a check end waits - it is applied only with a record round after it`() {
    val none = afterReply().with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, seenAtRound = 4, afterRound = null))
    assertEquals(LiveState.RUNNING, none.of().state)
    val same = afterReply().with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, seenAtRound = 4, afterRound = 4))
    assertEquals(LiveState.RUNNING, same.of().state)
    val later = afterReply().with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, seenAtRound = 4, afterRound = 5))
    assertEquals(LiveState.ENDED, later.of().state)
    assertEquals(EndedBy.CHECK, later.of().endedBy)
    assertNull(later.of().exit)
    assertTrue(later.of().correctable)
  }

  @Test
  fun `a record end after a check end fills state and exit, and nothing else`() {
    val checked = afterReply().with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, 4, 5))
    val s = checked.with(LiveSignal.RecordEnded("bg-a", owner, LiveState.FAILED, 2, 900))
    assertEquals(checked.of().copy(state = LiveState.FAILED, exit = 2, endedBy = EndedBy.RECORD, correctable = false), s.of())
    assertEquals(300L, s.of().endedAt)
  }

  @Test
  fun `a tool stop after a check end corrects it to stopped and keeps endedAt and the notice key`() {
    val checked = afterReply().with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, 4, 5))
    val s = checked.with(LiveSignal.ToolStopped("bg-a", owner, 900))
    assertEquals(LiveState.STOPPED, s.of().state)
    assertEquals(EndedBy.TOOL, s.of().endedBy)
    assertEquals(300L, s.of().endedAt)
    assertEquals("bg-a", s.of().key)
  }

  @Test
  fun `a check end is corrected once, and not after the next turn starts`() {
    val checked = afterReply().with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, 4, 5))
    val twice = checked.with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 900), LiveSignal.ToolStopped("bg-a", owner, 950))
    assertEquals(LiveState.ENDED, twice.of().state)
    val control = checked.with(LiveSignal.TurnStarted(2, 800, control = true))
    assertTrue(control.of().correctable)
    val next = checked.with(LiveSignal.TurnStarted(2, 800), LiveSignal.RecordEnded("bg-a", owner, LiveState.FAILED, 1, 900))
    assertTrue(next.entries.none { it.key == "bg-a" })
  }

  @Test
  fun `a command that a signal ended after the user's Stop is stopped, also when its agent says that it failed`() {
    // As Codex 0.180.0 told it in the trial of #89 and #90: it was asked to stop the command, and said failed with 130.
    val asked = afterReply().with(LiveSignal.StopAsked("bg-a", owner, StopAttempt(7, StopStep.ASKED), 400))
    fun end(exit: Int?, from: LiveWorkState = asked, by: EndedBy = EndedBy.CODEX) = from.with(LiveSignal.RecordEnded("bg-a", owner, LiveState.FAILED, exit, 900, by)).of().let { it.state to it.endedBy }
    for (exit in listOf(129, 130, 137, 143)) assertEquals(LiveState.STOPPED to EndedBy.STOP_AGENT, end(exit), "$exit")
    assertEquals(LiveState.STOPPED to EndedBy.STOP_AGENT, end(143, by = EndedBy.RECORD))
    // It failed by itself in that moment, or nobody pressed Stop.
    assertEquals(LiveState.FAILED to EndedBy.CODEX, end(1))
    assertEquals(LiveState.FAILED to EndedBy.CODEX, end(null))
    assertEquals(LiveState.FAILED to EndedBy.CODEX, end(130, from = afterReply()))
  }

  @Test
  fun `a Codex end does not correct a check end`() {
    val checked = afterReply().with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, 4, 5))
    assertSame(checked, checked.with(LiveSignal.CodexEnded("bg-a", owner, LiveState.FAILED, 1, 900)))
  }

  @Test
  fun `an ended entry never goes back to RUNNING, and STOPPING goes back only with OUTLIVED`() {
    val ended = afterReply().with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 300))
    for (signal in listOf(
      LiveSignal.StopAsked("bg-a", owner, StopAttempt(1, StopStep.ASKED), 400),
      LiveSignal.StopFailed("bg-a", owner, 1, StopFailure.OUTLIVED, 400),
      LiveSignal.ProcessSeen("bg-a", owner, pid, 400),
      LiveSignal.StopWithdrawn("bg-a", owner, 1),
    )) assertSame(ended, ended.with(signal), "$signal")
    val outlived = stopping(step = StopStep.KILL).with(LiveSignal.StopFailed("bg-a", owner, 7, StopFailure.OUTLIVED, 400))
    assertEquals(LiveState.RUNNING, outlived.of().state)
    assertEquals(StopFailure.OUTLIVED, outlived.of().stop?.failure)
    assertNull(outlived.of().endedAt)
  }

  @Test
  fun `a stop that was not taken goes back to RUNNING with no failure`() {
    val s = stopping().with(LiveSignal.StopWithdrawn("bg-a", owner, 7))
    assertEquals(LiveState.RUNNING, s.of().state)
    assertNull(s.of().stop)
  }

  @Test
  fun `a stop step of an old attempt does nothing`() {
    val s = stopping()
    assertSame(s, s.with(LiveSignal.StopStepDone("bg-a", owner, 6, StopStep.TERM, 300)))
    assertSame(s, s.with(LiveSignal.StopFailed("bg-a", owner, 6, StopFailure.OUTLIVED, 300)))
    assertSame(s, s.with(LiveSignal.StopWithdrawn("bg-a", owner, 6)))
  }

  @Test
  fun `an end from an old owner does nothing`() {
    val s = afterReply()
    for (signal in listOf(
      LiveSignal.RecordEnded("bg-a", other, LiveState.ENDED, 0, 300),
      LiveSignal.ToolStopped("bg-a", other, 300),
      LiveSignal.CodexEnded("bg-a", other, LiveState.ENDED, 0, 300),
      LiveSignal.ProcessGone("bg-a", other, pid, 300, 1, 2),
      LiveSignal.AgentExited(other, 300),
    )) assertSame(s, s.with(signal), "$signal")
  }

  @Test
  fun `a signal for an unknown key does nothing`() {
    val s = afterReply()
    assertSame(s, s.with(LiveSignal.RecordEnded("bg-x", owner, LiveState.ENDED, 0, 300)))
  }

  @Test
  fun `a command that ended by itself before the agent got the stop reads ended`() {
    val s = stopping().with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 300))
    assertEquals(LiveState.ENDED, s.of().state)
    assertEquals(EndedBy.RECORD, s.of().endedBy)
    assertEquals(0, s.of().exit)
  }

  @Test
  fun `a stopping entry that the agent ended reads STOPPED by the agent`() {
    val byRecord = stopping().with(LiveSignal.RecordEnded("bg-a", owner, LiveState.STOPPED, 137, 300))
    assertEquals(LiveState.STOPPED, byRecord.of().state)
    assertEquals(EndedBy.STOP_AGENT, byRecord.of().endedBy)
    val byTool = stopping().with(LiveSignal.ToolStopped("bg-a", owner, 300))
    assertEquals(EndedBy.STOP_AGENT, byTool.of().endedBy)
  }

  @Test
  fun `a stopping entry ends STOPPED by the last signal that j3 sent`() {
    assertEquals(EndedBy.STOP_KILL, stopping(step = StopStep.KILL).with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, 1, 2)).of().endedBy)
    val term = stopping(step = StopStep.TERM).with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, 1, 2)).of()
    assertEquals(LiveState.STOPPED, term.state)
    assertEquals(EndedBy.STOP_TERM, term.endedBy)
    assertFalse(term.correctable)
  }

  @Test
  fun `a stopping entry whose process the check finds gone before any signal reads STOPPED, until a record says another end`() {
    val s = stopping().with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, 1, 2))
    assertEquals(LiveState.STOPPED to EndedBy.STOP_AGENT, s.of().state to s.of().endedBy)
    assertTrue(s.of().correctable)
    assertEquals(LiveState.ENDED, s.with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 900)).of().state)
  }

  @Test
  fun `a stop failure without authority or with an agent that did not end it reads RUNNING with the failure`() {
    for (failure in listOf(StopFailure.NO_AUTHORITY, StopFailure.AGENT_DID_NOT_END)) {
      val s = stopping().with(LiveSignal.StopFailed("bg-a", owner, 7, failure, 400))
      assertEquals(LiveState.RUNNING, s.of().state)
      assertEquals(failure, s.of().stop?.failure)
    }
  }

  @Test
  fun `the agent's exit ends a live entry GONE, but one whose own process lives stays`() {
    val gone = afterReply(entry(identity = null)).with(LiveSignal.AgentExited(owner, 300))
    assertEquals(LiveState.GONE, gone.of().state)
    assertEquals(EndedBy.SESSION, gone.of().endedBy)
    val lives = afterReply(entry(identity = pid)).with(LiveSignal.AgentExited(owner, 300, alive = setOf(pid)))
    assertEquals(LiveState.RUNNING, lives.of().state)
    assertFalse(lives.of().agentAlive)
    assertEquals(LiveProvider.CLAUDE, lives.of().provider)
    val stopped = stopping(step = StopStep.TERM).with(LiveSignal.AgentExited(owner, 300))
    assertEquals(LiveState.STOPPED, stopped.of().state)
  }

  @Test
  fun `the identity is set once, and another identity is not this entry's`() {
    val seen = afterReply(entry(identity = null)).with(LiveSignal.ProcessSeen("bg-a", owner, pid, 300))
    assertEquals(pid, seen.of().identity)
    val otherPid = ProcIdentity(4242, Instant.parse("2026-12-21T10:00:00.123456788Z"))
    assertSame(seen, seen.with(LiveSignal.ProcessSeen("bg-a", owner, otherPid, 400)))
    assertSame(seen, seen.with(LiveSignal.ProcessGone("bg-a", owner, otherPid, 400, 1, 2)))
  }

  @Test
  fun `a late Codex exit code fills the exit only`() {
    val e = entry(provider = LiveProvider.CODEX)
    val ended = afterReply(e).with(LiveSignal.CodexEnded("bg-a", owner, LiveState.FAILED, null, 300))
    val s = ended.with(LiveSignal.CodexExit("bg-a", owner, 2))
    assertEquals(ended.of().copy(exit = 2), s.of())
    assertSame(s, s.with(LiveSignal.CodexExit("bg-a", owner, 3)))
    val claude = afterReply().with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, null, 300))
    assertSame(claude, claude.with(LiveSignal.CodexExit("bg-a", owner, 3)))
  }

  @Test
  fun `done is true only with no turn and no RUNNING or STOPPING entry`() {
    assertTrue(LiveWorkState().done)
    assertFalse(LiveWorkState().with(LiveSignal.TurnStarted(1, 10)).done)
    assertFalse(afterReply().done)
    assertFalse(stopping().done)
    assertTrue(afterReply().with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 300)).done)
  }

  @Test
  fun `counts count live commands and subagents apart`() {
    val s = LiveWorkState().with(
      LiveSignal.TurnStarted(1, 10),
      LiveSignal.Started(entry("bg-a")), LiveSignal.Started(entry("bg-b")), LiveSignal.Started(entry("bg-c", LiveKind.SUBAGENT)),
      LiveSignal.Started(entry("bg-d")), LiveSignal.RecordEnded("bg-d", owner, LiveState.ENDED, 0, 30),
    )
    assertEquals(LiveCounts(commands = 2, subagents = 1, since = 10), s.counts)
    assertEquals(LiveCounts(), LiveWorkState().counts)
  }

  @Test
  fun `the Ended of the reply is newest first and clears at the next turn's start, but not at a control turn`() {
    val s = LiveWorkState().with(
      LiveSignal.TurnStarted(1, 10),
      LiveSignal.Started(entry("bg-a")), LiveSignal.Started(entry("bg-b")), LiveSignal.Started(entry("bg-c")),
      LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 30),
      LiveSignal.RecordEnded("bg-b", owner, LiveState.FAILED, 1, 40),
    )
    assertEquals(listOf("bg-b", "bg-a"), s.endedOfReply().map { it.key })
    assertEquals(listOf("bg-b", "bg-a"), s.with(LiveSignal.TurnEnded(1, 50), LiveSignal.TurnStarted(2, 60, control = true)).endedOfReply().map { it.key })
    val next = s.with(LiveSignal.TurnEnded(1, 50), LiveSignal.TurnStarted(2, 60))
    assertEquals(emptyList<String>(), next.endedOfReply().map { it.key })
    assertEquals(listOf("bg-c"), next.entries.map { it.key })
    assertEquals(Reply(2, 60), next.reply)
  }

  @Test
  fun `the last end with no turn open marks the reply pending done, and not a GONE end`() {
    val s = afterReply().with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 300))
    assertEquals(1L, s.pendingDone)
    assertNull(s.with(LiveSignal.DoneWritten(1)).pendingDone)
    assertEquals(1L, s.with(LiveSignal.DoneWritten(0)).pendingDone)
    assertNull(afterReply().with(LiveSignal.AgentExited(owner, 300)).pendingDone)
    val inTurn = LiveWorkState().with(LiveSignal.TurnStarted(1, 10), LiveSignal.Started(entry()), LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 30))
    assertNull(inTurn.pendingDone)
  }

  @Test
  fun `pendingDone is cleared by a turn start and by a new start`() {
    val s = afterReply().with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 300))
    assertNull(s.with(LiveSignal.TurnStarted(2, 400)).pendingDone)
    assertNull(s.with(LiveSignal.TurnStarted(2, 400, control = true)).pendingDone)
    assertNull(s.with(LiveSignal.Started(entry("bg-b"))).pendingDone)
  }

  @Test
  fun `a turn's end writes the reply's end only for its own generation`() {
    val s = LiveWorkState().with(LiveSignal.TurnStarted(2, 10), LiveSignal.TurnEnded(1, 20))
    assertNull(s.reply?.endedAt)
    assertTrue(s.turnRuns)
    val ended = s.with(LiveSignal.TurnEnded(2, 30))
    assertEquals(30L, ended.reply?.endedAt)
    assertFalse(ended.turnRuns)
  }

  @Test
  fun `a late end of an old turn does not end the turn that runs`() {
    val s = afterReply().with(LiveSignal.TurnStarted(2, 60), LiveSignal.TurnEnded(1, 70))
    assertTrue(s.turnRuns)
    assertFalse(s.done)
    val own = afterReply().with(LiveSignal.TurnStarted(-5, 60, control = true), LiveSignal.TurnEnded(1, 70))
    assertTrue(own.turnRuns)
    assertFalse(own.with(LiveSignal.TurnEnded(-5, 80)).turnRuns)
  }

  @Test
  fun `a check end needs the established identity on both sides`() {
    val noIdentity = afterReply(entry(identity = null)).with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, 1, 2))
    assertEquals(LiveState.RUNNING, noIdentity.of().state)
    val established = afterReply(entry(identity = pid))
    assertEquals(LiveState.RUNNING, established.with(LiveSignal.ProcessGone("bg-a", owner, null, 300, 1, 2)).of().state)
    assertEquals(LiveState.ENDED, established.with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, 1, 2)).of().state)
  }

  @Test
  fun `the last ends of one step decide pendingDone whatever their order or time`() {
    val two = LiveWorkState().with(LiveSignal.TurnStarted(1, 10), LiveSignal.Started(entry("bg-a")), LiveSignal.Started(entry("bg-b")), LiveSignal.TurnEnded(1, 50))
    // An earlier end at the same time as the last one, which is GONE: the last step decides.
    val s = two.with(LiveSignal.RecordEnded("bg-b", owner, LiveState.ENDED, 0, 300), LiveSignal.RecordEnded("bg-a", owner, LiveState.GONE, null, 300, EndedBy.SESSION))
    assertNull(s.pendingDone)
    val t = two.with(LiveSignal.RecordEnded("bg-a", owner, LiveState.GONE, null, 300, EndedBy.SESSION), LiveSignal.RecordEnded("bg-b", owner, LiveState.ENDED, 0, 300))
    assertEquals(1L, t.pendingDone)
  }

  @Test
  fun `stop steps never go back, and the strongest signal sent names the end`() {
    val killed = stopping(step = StopStep.KILL)
    assertSame(killed, killed.with(LiveSignal.StopStepDone("bg-a", owner, 7, StopStep.TERM, 300)))
    val done = killed.with(LiveSignal.StopStepDone("bg-a", owner, 7, StopStep.DONE, 300))
    assertEquals(StopStep.DONE, done.of().stop?.step)
    val end = done.with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 400)).of()
    assertEquals(LiveState.STOPPED, end.state)
    assertEquals(EndedBy.STOP_KILL, end.endedBy)
    val asked = stopping().with(LiveSignal.StopStepDone("bg-a", owner, 7, StopStep.DONE, 300), LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 400)).of()
    assertEquals(LiveState.ENDED, asked.state)
  }

  @Test
  fun `every signal has a result in every state`() {
    val states = listOf(
      afterReply(), stopping(), stopping(step = StopStep.TERM),
      afterReply().with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 300)),
      afterReply().with(LiveSignal.ProcessGone("bg-a", owner, pid, 300, 1, 2)),
      afterReply().with(LiveSignal.AgentExited(owner, 300)), LiveWorkState(),
    )
    val signals = listOf(
      LiveSignal.Started(entry()), LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 400), LiveSignal.ToolStopped("bg-a", owner, 400),
      LiveSignal.CodexEnded("bg-a", owner, LiveState.ENDED, 0, 400), LiveSignal.CodexExit("bg-a", owner, 1), LiveSignal.ProcessSeen("bg-a", owner, pid, 400),
      LiveSignal.ProcessGone("bg-a", owner, pid, 400, 1, 2), LiveSignal.StopAsked("bg-a", owner, StopAttempt(9, StopStep.ASKED), 400),
      LiveSignal.StopWithdrawn("bg-a", owner, 7), LiveSignal.StopStepDone("bg-a", owner, 7, StopStep.KILL, 400),
      LiveSignal.StopFailed("bg-a", owner, 7, StopFailure.OUTLIVED, 400), LiveSignal.AgentExited(owner, 400),
      LiveSignal.TurnStarted(3, 400), LiveSignal.TurnEnded(1, 400), LiveSignal.DoneWritten(1),
    )
    for (s in states) for (signal in signals) {
      val after = apply(s, signal)
      // No end goes back to a live state, except a stop that failed or was withdrawn.
      for (e in s.entries.filter { !it.state.live }) after.entries.firstOrNull { it.key == e.key }?.let { assertFalse(it.state.live, "$signal on $e") }
    }
  }

  @Test
  fun `a turn that is withdrawn leaves the work as before it, and the Done that waited is told`() {
    val lives = afterReply()
    val started = lives.with(LiveSignal.TurnStarted(9, 900))
    assertEquals(lives.copy(pendingDone = null), started.with(LiveSignal.TurnWithdrawn(9, lives)))
    // A late withdrawal of another turn does nothing.
    assertEquals(started, started.with(LiveSignal.TurnWithdrawn(8, lives)))
    // The last work ended while the turn was open, and before it: both are told.
    val endedIn = started.with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 950, EndedBy.RECORD)).with(LiveSignal.TurnWithdrawn(9, lives))
    assertEquals(LiveState.ENDED to lives.reply?.generation, endedIn.of().state to endedIn.pendingDone)
    val over = lives.with(LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 890, EndedBy.RECORD))
    val back = over.with(LiveSignal.TurnStarted(9, 900)).with(LiveSignal.TurnWithdrawn(9, over))
    assertEquals(over.pendingDone to false, back.pendingDone to back.of().correctable)
  }

  @Test
  fun `a Done that waits goes with its reply when a rewind hides it`() {
    val waits = LiveWorkState(reply = Reply(2, 10, 20), pendingDone = 2)
    assertEquals(2L, apply(waits, LiveSignal.EndsShown(Reply(2, 10), emptyList())).pendingDone)
    assertEquals(null, apply(waits, LiveSignal.EndsShown(Reply(1, 5), emptyList())).pendingDone)
    assertEquals(null, apply(waits, LiveSignal.EndsShown(null, emptyList())).pendingDone)
  }
}
