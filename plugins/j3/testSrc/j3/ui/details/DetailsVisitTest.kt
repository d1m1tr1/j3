package j3.ui.details

import j3.sessions.QueueHold
import j3.sessions.QueueView
import j3.sessions.QueuedMessage
import j3.threads.J3Thread
import j3.threads.TerminalVisit
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.threads.VisitState
import j3.threads.WaitingMessage
import j3.threads.WorkRead
import j3.ui.kit.DotState
import j3.ui.panel.threadPanelState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** #30: what Details says of a thread that goes on in the agent's own terminal program. */
class DetailsVisitTest {
  @TempDir lateinit var folder: Path

  private fun thread(state: VisitState?, outcome: TurnOutcome = TurnOutcome.DONE) =
    J3Thread("t", "Cart totals", folder.toString(), "replay", null, ThreadState.IDLE, "s", 0, 0, outcome = outcome, lastSaid = "The totals are right.", problem = "It broke.".takeIf { outcome == TurnOutcome.FAILED },
             turnDurationMs = 125_000, finishedAt = 100, visit = state?.let { TerminalVisit("v", "replay", "s", startedAt = 1, state = it) })

  /** As the window has them: the session knows the reply that ended, and nothing lives. */
  private fun facts(thread: J3Thread, live: LiveGroups? = LiveGroups(true, null, null, false, null, null)): DetailsFacts {
    val model = DetailsModel(thread = { thread }, threads = { listOf(thread) }, projects = { emptyList() }, repos = { emptyList() }, transcript = { listOf(TranscriptItem.UserMessage("t1-u", "Fix the totals")) })
    return model.facts(DetailsAsk(threadPanelState(thread, null, null), emptyList(), null, null)).copy(live = live)
  }

  private val there = listOf(VisitState.IN_TERMINAL, VisitState.RETURNING)

  @Test
  fun `a thread in the terminal is called that, with no dot and no time of a turn`() {
    for (state in there) for (outcome in TurnOutcome.entries) for (live in listOf(null, LiveGroups(true, null, null, false, null, null))) {
      val facts = facts(thread(state, outcome), live)
      val header = shownHeader(facts)
      assertEquals(ActivityHeader("In terminal", null, "turn 1"), header, "$state $outcome")
      assertEquals(null, workDot(facts.copy(isLimited = true), header), "$state $outcome")
    }
  }

  @Test
  fun `under the word stands no step and nothing of the turn before`() {
    for (state in there) for (outcome in TurnOutcome.entries) {
      val facts = facts(thread(state, outcome), live = null)
      assertEquals(WorkLead.NOTHING, workLead(facts, shownHeader(facts)), "$state $outcome")
      assertEquals(WorkLead.NOTHING, workLead(facts.copy(isLimited = true), shownHeader(facts)), "$state $outcome")
    }
  }

  @Test
  fun `a message that waits is held, with no Send now, while the thread takes none`() {
    val queued = listOf(QueuedMessage("q1", "And the tax line", queuedAt = 5))
    val fromFile = listOf(WaitingMessage("q2", "The build is green", "other", "Build", "codex", "/repo", queuedAt = 6))
    for (state in there + VisitState.CANNOT_RETURN) {
      val thread = thread(state)
      assertEquals(listOf(WorkRead.HELD, WorkRead.HELD), threadWork(thread, emptyList(), queued = queued, waitingFiles = fromFile, takesSteer = true).waiting.map { it.read }, "$state")
      // The session says of no hold: nobody picks a message now.
      val before = facts(thread).let { it.copy(work = threadWork(thread, emptyList(), waitingFiles = fromFile)) }
      val drawn = withLiveWork(before, null, QueueView(queued, null), takesSteer = true, waitingForUser = false)
      assertEquals(listOf(WorkRead.HELD, WorkRead.HELD), drawn.work.waiting.map { it.read }, "$state")
      assertFalse(sendsNow(WorkRead.HELD, drawn.takesNoMessage), "$state")
    }
    for (state in listOf(null, VisitState.BACK)) {
      val drawn = withLiveWork(facts(thread(state)), null, QueueView(queued, QueueHold.STOPPED), takesSteer = false, waitingForUser = false)
      assertTrue(sendsNow(drawn.work.waiting.single().read, drawn.takesNoMessage), "$state")
      assertFalse(sendsNow(WorkRead.AFTER_ANSWER, drawn.takesNoMessage), "$state")
    }
  }

  @Test
  fun `the counts take a thread in the terminal as one that works`() {
    for (state in there) {
      assertEquals("1 working" to "· 1 done", threadCounts(listOf(thread(state), thread(null))), "$state")
      assertEquals("1 working", spaceRowWords(listOf(thread(state), thread(null))), "$state")
    }
    assertEquals("2 done" to "", threadCounts(listOf(thread(VisitState.BACK), thread(null))))
  }

  @Test
  fun `a thread that came back, or could not, is told by its last turn as before`() {
    for (state in listOf(null, VisitState.BACK, VisitState.CANNOT_RETURN)) {
      val facts = facts(thread(state))
      assertEquals(ActivityHeader("Done", DotState.Idle, "turn 1 · 2m", "The totals are right."), shownHeader(facts), "$state")
      assertEquals(WorkLead.LAST_WORDS, workLead(facts, shownHeader(facts)), "$state")
    }
  }
}
