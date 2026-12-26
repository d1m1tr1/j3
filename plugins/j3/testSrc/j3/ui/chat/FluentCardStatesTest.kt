package j3.ui.chat

import j3.talk.ThreadWait
import j3.talk.WaitKind
import j3.threads.AskedQuestion
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.DurableState
import j3.threads.J3Thread
import j3.threads.QuestionSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
    val panel = WaitsPanelState.from(thread.waits, nowMs = 240_000L) { "14:32" }
    assertTrue(panel.visible)
    assertEquals(listOf("Waiting for run 42 on GitHub · 4m · at most 1h", "Waiting for the checks of PR #12. GitHub cannot be reached since 14:32."), panel.rows.map { it.label })
    assertEquals(listOf(false, true), panel.rows.map { it.offline })

    val strip = ContinueStripState.from(thread)
    assertEquals("The agent has gone on by itself 10 times since your last message. Now it waits for you.", strip?.words)
    assertEquals("Continue", strip?.buttonLabel)
    assertEquals("You stopped the agent. It goes on when you say so.", ContinueStripState.from(thread.copy(stopHeld = true))?.words)
    assertNull(ContinueStripState.from(thread.copy(continueWaiting = false)))
  }

  @Test
  fun `only a page of GitHub is opened for a wait`() {
    assertEquals("https://github.com/acme/shop/actions/runs/7", githubLink("https://github.com/acme/shop/actions/runs/7"))
    for (each in listOf("https://github.com.evil.example/x", "http://github.com/x", "file:///etc/passwd", null)) assertNull(githubLink(each))
  }

  @Test
  fun `Codex on e2116001be64 - words that begin as an option are the user's own`() {
    val set = QuestionSet("s", listOf(j3.threads.AskedQuestion("q1", "Which colour?", listOf("Blue", "Red"))))
    val typed = QuestionsCardState(set).setFreeText("q1", "Blue")
    assertEquals(null to "Blue", typed.option("q1") to typed.ownWords("q1"))
    val more = typed.setFreeText("q1", "Blue sky")
    assertEquals("Blue sky", more.toAnswers().single().answer)
    val picked = more.selectOption("q1", "Blue")
    assertEquals("Blue" to "", picked.option("q1") to picked.ownWords("q1"))
  }
}
