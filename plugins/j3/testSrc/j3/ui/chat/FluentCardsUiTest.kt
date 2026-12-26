package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.sessions.ThreadSession
import j3.talk.ThreadWait
import j3.talk.WaitKind
import j3.talk.WaitOutcome
import j3.threads.AskedQuestion
import j3.threads.QuestionAnswer
import j3.threads.QuestionSet
import j3.threads.QuestionSetReply
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import j3.withTempHome
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The cards F2 and F3 of board FluentTools, drawn and pressed (#92). */
@OptIn(ExperimentalTestApi::class)
class FluentCardsUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  private val set = QuestionSet("s", listOf(
    AskedQuestion("q1", "Which layout should the cart have?", listOf("A, the total below", "B, the total beside")),
    AskedQuestion("q2", "Where does the voucher field go?", listOf("Above the total", "Behind a link")),
    AskedQuestion("q3", "Should the total stay in view when you scroll?", listOf("Always", "Only on a phone")),
  ))

  private fun ComposeUiTest.shows(mode: KitMode = KitMode.Light, width: Int = 640, height: Int = 420, content: @androidx.compose.runtime.Composable () -> Unit) {
    val kit = kitValues(mode, base = 13)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Column(Modifier.size(width.dp, height.dp).background(kit.colors.surfaceIsland).testTag("card").padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        }
      }
    }
  }

  private val card = SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("3 questions from the agent"))
  private fun ComposeUiTest.card() = onAllNodes(card, useUnmergedTree = true)[0]
  private fun ComposeUiTest.picked(text: String) = onNode(hasText(text)).fetchSemanticsNode().config[SemanticsProperties.Selected]

  @Test
  fun `by the keyboard - digits and arrows pick, Enter goes on and never sends, Command Enter sends, Esc gives the box the keyboard`() = runComposeUiTest {
    val sent = ArrayList<List<QuestionAnswer>?>()
    var toBox = 0
    shows { QuestionsPanel(set, aside = null, answerable = true, blocked = false, send = { _, answers -> sent += answers; true }) { toBox++ } }
    onNodeWithText("Send answers").assertIsNotEnabled()
    card().requestFocus()
    fun press(key: Key) = card().performKeyInput { pressKey(key) }
    press(Key.Two)
    assertTrue(picked("B, the total beside"))
    press(Key.DirectionUp)
    assertTrue(picked("A, the total below"))
    onNodeWithText("2 questions are open. They go as not answered.").assertExists()
    press(Key.Enter)
    waitForIdle()
    onNodeWithText("Above the total").assertExists()
    press(Key.DirectionDown)
    assertTrue(picked("Above the total"))
    press(Key.Enter)
    press(Key.Enter)
    runOnIdle { assertTrue(sent.isEmpty()) }
    // Also not when the button has the focus (the table of the board): Space presses it.
    onNodeWithText("Send answers").requestFocus()
    onNodeWithText("Send answers").performKeyInput { pressKey(Key.Enter) }
    onNodeWithText("Send answers").requestFocus()
    onNodeWithText("Send answers").performKeyInput { pressKey(Key.NumPadEnter) }
    runOnIdle { assertTrue(sent.isEmpty()) }
    press(Key.Escape)
    runOnIdle { assertEquals(1, toBox) }
    card().performKeyInput { withKeyDown(Key.MetaLeft) { pressKey(Key.Enter) } }
    waitForIdle()
    assertEquals(listOf(listOf(QuestionAnswer("q1", "A, the total below"), QuestionAnswer("q2", "Above the total"), QuestionAnswer("q3", null))), sent)
  }

  @Test
  fun `an answer in the user's own words takes the place of an option, a digit in it is a digit, and a failure keeps it`() = runComposeUiTest {
    var works = false
    shows { QuestionsPanel(set, aside = null, answerable = true, blocked = false, send = { _, _ -> works }) {} }
    onNodeWithText("B, the total beside").performClick()
    onNode(hasSetTextAction()).performClick()
    onNode(hasSetTextAction()).performTextInput("2 columns")
    onNode(hasSetTextAction()).performKeyInput { pressKey(Key.One) }
    waitForIdle()
    assertEquals(false, picked("B, the total beside"))
    onNodeWithText("Send answers").performClick()
    waitForIdle()
    onNodeWithText("Could not send the answers. Try again.").assertExists()
    assertTrue(onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text.startsWith("2 columns"))
    onNodeWithText("Send answers").assertIsEnabled()
  }

  @Test
  fun `a message makes it small, an approval stands before it, and the picks stay`() = runComposeUiTest {
    var aside by mutableStateOf<String?>(null)
    var blocked by mutableStateOf(false)
    val sent = ArrayList<List<QuestionAnswer>?>()
    shows { QuestionsPanel(set, aside, answerable = true, blocked, send = { _, answers -> sent += answers; true }) {} }
    onNodeWithText("B, the total beside").performClick()
    runOnIdle { blocked = true }
    onNodeWithText("Send answers").assertDoesNotExist()
    runOnIdle { blocked = false; aside = "t2-u" }
    waitForIdle()
    onNodeWithText("Send answers").assertDoesNotExist()
    onNodeWithText("· Which layout should the cart have?", useUnmergedTree = true).assertExists()
    // What is not in sight is not sent.
    card().requestFocus()
    for (with in listOf(Key.MetaLeft, Key.CtrlLeft)) card().performKeyInput { withKeyDown(with) { pressKey(Key.Enter) } }
    waitForIdle()
    assertTrue(sent.isEmpty())
    onNode(hasText("Expand") or SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Expand"))).performClick()
    waitForIdle()
    assertTrue(picked("B, the total beside"))
    // Small again after the next message, and it stays so.
    runOnIdle { aside = "t3-u" }
    waitForIdle()
    onNodeWithText("Send answers").assertDoesNotExist()
    onNodeWithText("Dismiss").performClick()
    waitForIdle()
    assertEquals(listOf<List<QuestionAnswer>?>(null), sent)
  }

  private fun wait(id: String, kind: WaitKind = WaitKind.RUN, target: String = "7", outcome: WaitOutcome? = null, min: Long = 12, change: (ThreadWait) -> ThreadWait = { it }) =
    change(ThreadWait(id, kind, target, "acme/shop", "1", 0, 3_600_000L, outcome, "https://github.com/acme/shop/actions/runs/7", name = "release.yml".takeIf { kind == WaitKind.RUN }, endedAt = min * 60_000L))

  @Test
  fun `the pictures of F2 and F3`() {
    for (mode in listOf(KitMode.Light, KitMode.Dark)) for (width in listOf(640, 320)) {
      val theme = mode.name.lowercase()
      runComposeUiTest {
        shows(mode, width, 460) {
          QuestionsCard(QuestionsCardState(set).selectOption("q1", "B, the total beside").setFreeText("q2", "Below the list of goods"), "q2", true, {}, {}, {}, {}, {})
          QuestionsCard(QuestionsCardState(set, collapsed = true), "q1", true, {}, {}, {}, {}, {})
          AnsweredQuestions(QuestionSetReply("s", listOf(QuestionAnswer("q1", "B, the total beside"), QuestionAnswer("q3", null)), 1), set)
        }
        capturePanel("card", "f2-$width-$theme", width, 460, "settings")
      }
      runComposeUiTest {
        shows(mode, width, 460) {
          for (row in listOf(WaitRowState("a", "Waiting for release.yml on GitHub · 4m · at most 1h", "https://github.com/x", false), WaitRowState("b", "Waiting for release.yml. GitHub cannot be reached since 14:32.", null, true))) WaitLiveLine(row) {}
          WaitEndLine(wait("1", outcome = WaitOutcome.PASSED))
          WaitEndLine(wait("2", outcome = WaitOutcome.FAILED, min = 9) { it.copy(failedCount = 1, total = 7) })
          WaitEndLine(wait("3", outcome = WaitOutcome.TIMED_OUT))
          WaitEndLine(wait("4", outcome = WaitOutcome.STOPPED))
          BoxStrip({ StripWarnDot() }, "The agent has gone on by itself 10 times since your last message. Now it waits for you.", listOf(StripLinkOf("Continue") {}))
        }
        capturePanel("card", "f3-$width-$theme", width, 460, "settings")
      }
    }
  }

  @Test
  fun `Stop waiting names its wait`() = runComposeUiTest {
    val stopped = ArrayList<String>()
    shows { WaitLines(listOf(wait("a").copy(endedAt = null), wait("b", WaitKind.CHECKS, "45").copy(endedAt = null))) { stopped += it } }
    onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Stop waiting")))[1].performClick()
    runOnIdle { assertEquals(listOf("b"), stopped) }
  }

  /** The box, the queue, the strip and the card are the real ones. The conversation is a list, as [VersionLineUiTest] has it. */
  @Test
  fun `the questions, the strip and a queue at 320 leave the box and Send answers in sight, and an approval takes the place of the questions`() = withTempHome { home ->
    agentTest { scope ->
      val store = ThreadStore()
      val agent = AgentDefinitions.replay
      val id = store.create(home.toString(), "replay", null, "Totals").id
      val session = ThreadSession(id, store, agent, scope)
      val model = ChatViewModel(id, store, session, "Claude Code", agent.modes, scope).loaded()
      session.send("count")
      store.append(id, TranscriptItem.Notice("qset-s", "3 questions", isError = false, questionSet = set))
      // The state comes from other threads: what is laid out stays on the thread of the test.
      runComposeUiTest(effectContext = kotlinx.coroutines.test.StandardTestDispatcher()) {
        val kit = kitValues(KitMode.Light, base = 13)
        val asked = mutableIntStateOf(0)
        setContent {
          JewelTheme(testTheme(kit), swingCompatMode = false) {
            CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
              val state by model.state.collectAsState()
              val list = rememberLazyListState()
              val follow = remember { ListFollow(list) }
              val open = state.openRequests > 0
              LaunchedEffect(open) { list.scrollToItem(20, Int.MAX_VALUE / 2) }
              KeepsEnd(list, follow) { 20 }
              Column(Modifier.size(320.dp, 560.dp).testTag("chat").background(kit.colors.surfaceIsland).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
                  items(20) { BasicText("A line of the reply") }
                  item { if (open) ApprovalPanel(ApprovalCard("Run the tests", "Ask", "./test", listOf(ApprovalButton("allow", "Allow once", true), ApprovalButton("deny", "Deny", false)), null), true, null) {} }
                }
                QuestionsPanel(state.questions, state.questionsAside, state.takesAnswers, blocked = open, model::answerQuestions, questionsRoom(536.dp)) { asked.intValue++ }
                Composer(state, model, focusAsked = asked.intValue)
              }
            }
          }
        }
        waitUntil(timeoutMillis = 10_000) { model.state.value.questions != null }
        waitForIdle()
        capturePanel("chat", "f2-chat-320", 320, 560, "settings")
        fun bottom(text: String) = onNodeWithText(text).getBoundsInRoot().bottom
        val box = onAllNodes(hasSetTextAction()).fetchSemanticsNodes().last().boundsInRoot
        assertTrue(box.bottom <= 560f && box.height >= 16f, "$box")
        assertTrue(bottom("Send answers").value <= box.top, "${bottom("Send answers")} over $box")
        // Esc in the card gives the keyboard to the box.
        card().requestFocus()
        card().performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onAllNodes(hasSetTextAction())[1].assertIsFocused()
        // A request for approval, and a message in the queue.
        session.start("two-asks")
        waitUntil(timeoutMillis = 15_000) { store.get(id)?.state == ThreadState.WAITING && model.state.value.openRequests > 0 }
        session.submit("Then add it to the changelog.")
        waitUntil(timeoutMillis = 10_000) { model.state.value.queued.size == 1 }
        waitForIdle()
        capturePanel("chat", "f2-approval-320", 320, 560, "settings")
        onNodeWithText("Send answers").assertDoesNotExist()
        assertTrue(bottom("Deny").value <= onAllNodes(hasSetTextAction()).fetchSemanticsNodes().single().boundsInRoot.top)
      }
      session.stop()
    }
  }
}
