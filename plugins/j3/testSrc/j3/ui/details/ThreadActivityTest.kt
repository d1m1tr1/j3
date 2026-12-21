package j3.ui.details

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.ui.ThreadNow
import j3.ui.kit.DotState
import j3.ui.panel.threadPanelState
import j3.ui.waitingLine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ThreadActivityTest {
  private val thread = J3Thread("id", "Message", "/project", "replay", null, ThreadState.IDLE, "session", 0, 0)
  private val done = thread.copy(outcome = TurnOutcome.DONE, lastSaid = "Checks passed.\nNext step", finishedAt = 100)
  private fun header(record: J3Thread) = activityHeader(record, 39, true, 60_000)

  @Test
  fun modelKeepsTurnNumberWhenThereIsNoActivityBody(@TempDir directory: Path) {
    val record = done.copy(projectPath = directory.toString())
    val model = DetailsModel(
      thread = { record }, threads = { listOf(record) }, projects = { emptyList() }, repos = { emptyList() },
      transcript = { listOf(TranscriptItem.UserMessage("t1-u", "test")) },
    )
    val facts = model.facts(DetailsAsk(threadPanelState(record, null, null), emptyList(), null, null))
    assertNull(facts.now)
    assertEquals(ActivityHeader("Done", DotState.Idle, "turn 1", "Checks passed."), facts.activity)
    assertEquals(BlockId.NOW, detailsBlocks(facts, DEFAULT_FOLDED).first().id)
  }

  @Test
  fun aReadTurnHasAnOutcomeEvenWithoutTools() {
    assertEquals(ActivityHeader("Done", DotState.Idle, "turn 39", "Checks passed."), header(done.copy(readAt = 200)))
    assertEquals("Not started", activityHeader(thread, 0, false, 0).label)
    assertEquals("Idle", header(thread).label)
    assertEquals("Stopped", header(done.copy(outcome = TurnOutcome.STOPPED)).label)
    assertEquals("Settled", header(done.copy(state = ThreadState.SETTLED)).label)
    assertEquals("Limited", header(done.copy(outcome = TurnOutcome.LIMITED, limitedUntil = 3600)).label)
  }

  @Test
  fun aNewTurnDoesNotRepeatThePreviousAnswer() {
    assertEquals(ActivityHeader("Working", DotState.Working, "turn 39"), header(done.copy(state = ThreadState.WORKING)))
    assertEquals(ActivityHeader("Working in background", DotState.Working, "turn 39"), header(done.copy(live = j3.threads.LiveCounts(subagents = 1))))
    assertEquals(ActivityHeader("Needs you", DotState.Waiting, "turn 39"), header(done.copy(state = ThreadState.WAITING)))
  }

  @Test
  fun aRequestKeepsTheTurnClockAndOnlyOneWait() {
    val waiting = ThreadNow.ForUser(ThreadNow.Ask.APPROVAL, 0)
    val now = Now("turn 39 · 8m", null, emptyList(), 0, emptyList(), "", doing = waiting, waiting = waitingLine(waiting, 60_000))
    val card = NeedsYou("request", "Run", "./check", "", "1m", "yes", "no")
    val facts = DetailsFacts("T", "id", needsYou = card, now = now, activity = header(done))
    assertEquals(ActivityHeader("Needs you", DotState.Waiting, "turn 39 · 8m"), activityShown(facts))
    assertNull(activityBody(now, card).waiting)
    assertEquals(now.waiting, activityBody(now, null).waiting)
    val resource = ThreadNow.ForResource("device", "Another thread", null)
    val blocked = facts.copy(needsYou = null, now = now.copy(doing = resource, waiting = waitingLine(resource, 0)))
    assertEquals(ActivityHeader("Waiting", DotState.Waiting, "turn 39 · 8m"), activityShown(blocked))
  }

  @Test
  fun failureAndRunningCommandMaskSecrets() {
    val failed = header(done.copy(outcome = TurnOutcome.FAILED, problem = "failed token=sensitive"))
    assertEquals(DotState.Failed, failed.dot)
    assertFalse(checkNotNull(failed.detail).contains("sensitive"))
    val running = ThreadNow.Running("build token=sensitive", 0)
    val now = Now("turn 39", null, emptyList(), 0, emptyList(), "", doing = running, waiting = waitingLine(running, 60_000))
    val line = checkNotNull(activityBody(now, null).waiting)
    assertFalse(line.text.contains("sensitive"))
    assertTrue(line.text.startsWith("Running build"))
    assertEquals(now.waiting?.dim, line.dim)
  }

  @Test
  fun `a Done thread's last words are the small muted line under the header, as The reply ended 3m ago is`() {
    assertEquals(DetailLook.Line, detailLook(header(done.copy(readAt = 200))))
    assertEquals(DetailLook.Line, detailLook(header(done)))
    // A failure's problem stays in the body's words.
    assertEquals(DetailLook.Body, detailLook(header(thread.copy(outcome = TurnOutcome.FAILED, problem = "Agent process exited (code 1)"))))
  }
}
