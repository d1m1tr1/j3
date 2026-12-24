package j3.ui.chat

import j3.talk.ThreadWait
import j3.talk.WaitKind
import j3.threads.AskedQuestion
import j3.threads.CONTINUE_AFTER_LIMIT_WORDS
import j3.threads.CONTINUE_AFTER_STOP_WORDS
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.DurableState
import j3.threads.J3Thread
import j3.threads.QuestionSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FluentCardStatesTest {
  @Test
  fun questionsCardStateTracksPicksOpenWarningsAndErrorWithoutScreen() {
    val set = QuestionSet(
      id = "s1",
      questions = listOf(
        AskedQuestion("q1", "Layout?", listOf("A", "B")),
        AskedQuestion("q2", "Color?"),
      ),
      pictureCopy = "/tmp/pic.png",
      pictureName = "pic.png",
    )
    val initial = QuestionsCardState(set)
    assertEquals("2 questions", initial.heading)
    assertFalse(initial.canSend)
    assertEquals(2, initial.openCount)
    assertEquals("2 questions are open. They go as not answered.", initial.openWarning)
    assertTrue("drew the picture" in initial.noticeLine)

    val onePicked = initial.selectOption("q1", "B")
    assertTrue(onePicked.canSend)
    assertEquals(1, onePicked.openCount)
    assertEquals("1 question is open. It goes as not answered.", onePicked.openWarning)

    val errored = onePicked.withSaveError()
    assertEquals("Could not send the answers. Try again.", errored.errorLine)
    assertEquals("B", errored.picks["q1"])

    val allDone = errored.setFreeText("q2", "Blue")
    assertNull(allDone.errorLine)
    assertNull(allDone.openWarning)
    assertEquals(listOf("B", "Blue"), allDone.toAnswers().map { it.answer })
  }

  @Test
  fun waitsPanelAndContinueStripStatesMatchWords() {
    val thread = J3Thread(
      id = "t1",
      projectPath = "/repo",
      agentId = "worker",
      modelId = null,
      sessionId = null,
      title = "Wait",
      createdAt = 0L,
      updatedAt = 0L,
      waits = listOf(
        ThreadWait("w1", WaitKind.RUN, "42", "acme/shop", "b1", 0L, 3_600_000L),
        ThreadWait("w2", WaitKind.CHECKS, "12", "acme/shop", "b2", 0L, 3_600_000L, lastErrorAt = 60_000L),
      ),
      continueWaiting = true,
      durableMessages = listOf(DurableMessage("m1", "done", DurableKind.AUTO_CONTINUATION, DurableState.WAITING)),
    )
    val panel = WaitsPanelState.from(thread, nowMs = 240_000L)
    assertTrue(panel.visible)
    assertEquals("Waiting · 2", panel.heading)
    assertTrue("4m · at most 60m" in panel.rows[0].label)
    assertTrue("GitHub cannot be reached" in panel.rows[1].label)

    val strip = ContinueStripState.from(thread)
    assertTrue(strip.visible)
    assertEquals(CONTINUE_AFTER_LIMIT_WORDS, strip.words)
    assertEquals("Continue", strip.buttonLabel)

    val stopStrip = ContinueStripState.from(thread, afterStop = true)
    assertNotNull(stopStrip)
    assertEquals(CONTINUE_AFTER_STOP_WORDS, stopStrip.words)
  }
}
