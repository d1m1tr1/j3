package j3.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import j3.withTempHome
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** What counts as sent from the message box (#95), with Replay as the agent. */
@OptIn(ExperimentalTestApi::class)
class ComposerSentUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private var sent by mutableIntStateOf(0)
  /** What the test changes in the state that the box is given. */
  private var change by mutableStateOf<(ChatState) -> ChatState>({ it })
  private var chosen: List<Path> = emptyList()

  private fun box(test: ComposeUiTest.(ChatViewModel, ThreadSession, Path) -> Unit) = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val agent = AgentDefinitions.replay
      val id = store.create(home.toString(), "replay", null, "Sent test").id
      val session = ThreadSession(id, store, agent, background)
      val model = ChatViewModel(id, store, session, agent.name, agent.modes, background).loaded()
      val kit = kitValues(KitMode.Dark)
      try {
        runComposeUiTest {
          setContent {
            val state by model.state.collectAsState()
            JewelTheme(testTheme(kit), swingCompatMode = false) {
              CompositionLocalProvider(LocalKit provides kit) {
                Box(Modifier.size(700.dp, 500.dp)) { Composer(change(state), model, chooseFiles = { chosen }, onSent = { sent++ }) }
              }
            }
          }
          test(model, session, home)
        }
      }
      finally {
        session.stop()
        DraftWrites.await(id)
      }
    }
  }

  private fun ComposeUiTest.field() = onNode(hasSetTextAction())
  private fun ComposeUiTest.type(words: String) {
    field().requestFocus()
    field().performTextInput(words)
    waitForIdle()
  }

  private fun ComposeUiTest.typed(): String = field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text
  private fun ComposeUiTest.enter() = field().performKeyInput { pressKey(Key.Enter) }
  private fun ComposeUiTest.await(what: String, done: () -> Boolean) = waitUntil(what, 15_000) { done() }

  /** Starts a turn that stays at an approval, past the box. */
  private fun ComposeUiTest.busy(model: ChatViewModel, prompt: String = "two-asks") {
    model.send(prompt)
    await("the turn runs") { model.state.value.running && model.state.value.items.any { it is TranscriptItem.UserMessage } }
    // A press while the agent still starts is another case.
    await("it waits for an answer") { model.state.value.openRequests > 0 }
  }

  @Test
  fun `sent, queued and steered from the box each call onSent once`() = box { model, _, _ ->
    type("two-asks")
    enter()
    await("the message is sent") { sent == 1 && model.state.value.running }
    type("count")
    enter()
    await("the message waits") { model.state.value.queued.size == 1 }
    await("the queue counts") { sent == 2 }
    type("steer this")
    field().performKeyInput { withKeyDown(Key.MetaLeft) { pressKey(Key.Enter) } }
    await("the box is empty again") { typed().isEmpty() }
    await("steer counts") { sent == 3 }
    waitForIdle()
    assertEquals(3, sent)
  }

  @Test
  fun `Try again sends the box and calls it`() = box { model, _, _ ->
    change = { it.copy(startProblem = "The agent did not start.") }
    type("count")
    onNodeWithText(TRY_AGAIN).performClick()
    await("the message is sent") { model.state.value.items.any { it is TranscriptItem.UserMessage } }
    await("it counts") { sent == 1 }
  }

  @Test
  fun `words typed while the message leaves do not suppress it`() = box { model, _, _ ->
    val gate = java.util.concurrent.CountDownLatch(1)
    model.whileSubmitting = { gate.await(10, java.util.concurrent.TimeUnit.SECONDS) }
    type("count")
    enter()
    waitForIdle()
    field().performTextInput(" and more")
    waitForIdle()
    gate.countDown()
    await("it counts") { sent == 1 }
    waitForIdle()
    assertEquals("count and more", typed())
  }

  @Test
  fun `an answer in words counts`() = box { model, _, _ ->
    model.send("question")
    await("the question") { model.state.value.question != null }
    assertEquals(0, sent)
    type("java.time, as everywhere")
    enter()
    await("it counts") { sent == 1 }
    await("the answer is there") { model.state.value.question == null }
  }

  @Test
  fun `a refused message, a missing file and a settled thread do not`() = box { model, _, home ->
    type("count")
    val real = model.takeComments
    // The box was written on while the comments were read: the session takes nothing.
    model.takeComments = { model.saveDraft("other words"); real() }
    mainClock.autoAdvance = false
    enter()
    reason(NOT_TAKEN_REFUSAL)
    model.takeComments = real
    val file = Files.writeString(home.resolve("gone.txt"), "x")
    chosen = listOf(file)
    onNodeWithContentDescription("Attach a file or picture").performClick()
    await("the chip") { ComposerDev.chips[model.threadId].orEmpty().isNotEmpty() }
    // The box keeps a copy of its own: that one goes.
    Files.walk(home).use { all -> all.filter { it.fileName.toString() == "gone.txt" }.toList() }.forEach(Files::delete)
    field().requestFocus()
    mainClock.autoAdvance = false
    enter()
    reason("Remove it from the message, or put the file back.")
    change = { it.copy(settled = true) }
    waitForIdle()
    mainClock.autoAdvance = false
    enter()
    reason(SETTLED_REFUSAL)
    assertEquals(0, sent)
    assertTrue(model.state.value.items.none { it is TranscriptItem.UserMessage })
  }

  @Test
  fun `Send now on a message of the user that waits counts`() = box { model, _, _ ->
    busy(model)
    model.send("count")
    await("it waits") { model.state.value.queued.size == 1 }
    assertEquals(0, sent)
    onNodeWithContentDescription("message 1 of 1", substring = true).performClick()
    onNodeWithText("Send now").performClick()
    await("it left the queue") { model.state.value.queued.isEmpty() }
    waitForIdle()
    assertEquals(1, sent)
  }

  @Test
  fun `Send now on a message of another thread does not`() = box { model, session, _ ->
    busy(model)
    session.deliverFromThread(j3.talk.ThreadFacts("other", "Plan the release", "Codex", "/tmp", j3.threads.ThreadState.IDLE, null, false), "It has ended.", onDropped = {})
    await("it waits") { model.state.value.queued.size == 1 }
    onNodeWithContentDescription("message 1 of 1", substring = true).performClick()
    onNodeWithText("Send now").performClick()
    await("it left the queue") { model.state.value.queued.isEmpty() }
    waitForIdle()
    assertEquals(0, sent)
  }

  @Test
  fun `Try again on the message that waits for an agent that did not start counts`() = box { model, _, _ ->
    busy(model)
    model.send("count")
    await("it waits") { model.state.value.queued.size == 1 }
    val id = model.state.value.queued.single().id
    change = { it.copy(queued = emptyList(), switchLine = SwitchLine("replay", "Replay", true, "Replay did not start.", listOf(SwitchLink.TRY_AGAIN), queued = id)) }
    onNodeWithText("Try again").performClick()
    await("it left the queue") { model.state.value.queued.isEmpty() }
    waitForIdle()
    assertEquals(1, sent)
  }

  @Test
  fun `the first message, the form goes and the conversation shows its end`() = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val agent = AgentDefinitions.replay
      val id = store.create(home.toString(), "replay", null, "First message").id
      val session = ThreadSession(id, store, agent, background)
      val model = ChatViewModel(id, store, session, agent.name, agent.modes, background).loaded()
      val kit = kitValues(KitMode.Dark)
      val list = LazyListState()
      val follow = ListFollow(list)
      try {
        runComposeUiTest {
          setContent {
            val state by model.state.collectAsState()
            val sends = remember { mutableIntStateOf(0) }
            // As in [ChatView]: the box stands above both, and the list is only in the conversation.
            val box = remember { movableContentOf<ChatState> { Composer(it, model, onSent = { sends.intValue++ }) } }
            JewelTheme(testTheme(kit), swingCompatMode = false) {
              CompositionLocalProvider(LocalKit provides kit) {
                if (state.items.isEmpty()) Box(Modifier.size(700.dp, 400.dp)) { box(state) }
                else Column(Modifier.size(700.dp, 700.dp)) {
                  LaunchedEffect(Unit) { follow.leave() }
                  SentShowsEnd(sends.intValue, follow, { 39 }) {}
                  LazyColumn(Modifier.fillMaxWidth().height(200.dp), state = list) { items(40) { Box(Modifier.fillMaxWidth().height(30.dp)) } }
                  box(state)
                }
              }
            }
          }
          type("count")
          enter()
          await("the conversation") { model.state.value.items.isNotEmpty() }
          await("its end") { list.layoutInfo.totalItemsCount == 40 && !list.canScrollForward }
          assertTrue(runOnIdle { follow.on })
        }
      }
      finally {
        session.stop()
        DraftWrites.await(id)
      }
    }
  }

  /** The reason is shown for a few seconds: the clock of the test goes by single frames, or it would be gone at once. */
  private fun ComposeUiTest.reason(words: String) {
    fun there() = onAllNodes(hasText(words, substring = true)).fetchSemanticsNodes().isNotEmpty()
    mainClock.autoAdvance = false
    var tries = 0
    while (!there() && tries++ < 200) {
      mainClock.advanceTimeByFrame()
      Thread.sleep(10)
    }
    assertTrue(there(), words)
    mainClock.autoAdvance = true
    waitForIdle()
  }
}
