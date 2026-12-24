package j3.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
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
import kotlinx.coroutines.runBlocking
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** A suggestion that was taken with Tab is no answer, and leaves the box when the moment it was for is over (#91, M5). */
@OptIn(ExperimentalTestApi::class)
class ComposerTakeUiTest {
  companion object {
    private const val OFFERED = "Run the tests"

    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private var shown by mutableStateOf(true)
  private var strip by mutableStateOf<SwitchLine?>(null)

  /** A thread whose first turn has ended, with [OFFERED] in its empty box while nothing runs. */
  private fun box(test: ComposeUiTest.(ChatViewModel, ThreadSession) -> Unit) = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val agent = AgentDefinitions.replay
      val id = store.create(home.toString(), "replay", null, "Take test").id
      val session = ThreadSession(id, store, agent, background)
      session.send("count")
      val model = ChatViewModel(id, store, session, agent.name, agent.modes, background).loaded()
      val kit = kitValues(KitMode.Dark)
      try {
        runComposeUiTest {
          setContent {
            val state by model.state.collectAsState()
            JewelTheme(testTheme(kit), swingCompatMode = false) {
              CompositionLocalProvider(LocalKit provides kit) {
                Box(Modifier.size(700.dp, 500.dp)) {
                  if (shown) Composer(state.copy(suggestions = if (state.running || state.suggestionsOf == null) emptyList() else listOf(OFFERED, "Continue"), switchLine = strip), model)
                }
              }
            }
          }
          waitUntil("the suggestion is offered", 15_000) { !model.state.value.running }
          waitForIdle()
          test(model, session)
        }
      }
      finally {
        session.stop()
        DraftWrites.await(id)
      }
    }
  }

  private fun ComposeUiTest.field() = onNode(hasSetTextAction())
  private fun ComposeUiTest.typed(): String = field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text
  private fun ComposeUiTest.key(key: Key) = field().performKeyInput { pressKey(key) }
  private fun ComposeUiTest.take() {
    field().requestFocus()
    key(Key.Tab)
    waitForIdle()
    assertEquals(OFFERED, typed())
  }

  private fun ChatViewModel.said() = state.value.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text }

  /** The agent asks something in a turn that did not come from the box. */
  private fun ComposeUiTest.asks(model: ChatViewModel) {
    model.send("question")
    waitUntil("the question waits", 15_000) { model.state.value.question != null }
    waitForIdle()
  }

  @Test
  fun `a question that comes after Tab empties the box, and Enter answers and sends nothing`() = box { model, _ ->
    take()
    asks(model)
    assertEquals("", typed())
    key(Key.Enter)
    // Tab has nothing to take: it is the key it always is.
    key(Key.Tab)
    waitForIdle()
    assertEquals("", typed().trim())
    assertEquals(true, model.state.value.question != null)
    assertEquals(listOf("count", "question") to 0, model.said() to model.state.value.queued.size)
  }

  @Test
  fun `what the user wrote or changed stays when a question comes, also the very words of the suggestion`() = box { model, _ ->
    field().requestFocus()
    field().performTextInput(OFFERED)
    waitForIdle()
    asks(model)
    assertEquals(OFFERED, typed())
  }

  @Test
  fun `a take that was changed and changed back is the user's`() = box { model, _ ->
    take()
    // Both in one frame: no look at the box in between sees the change.
    mainClock.autoAdvance = false
    field().performTextInput("x")
    key(Key.Backspace)
    mainClock.autoAdvance = true
    waitForIdle()
    assertEquals(OFFERED, typed())
    asks(model)
    assertEquals(OFFERED, typed())
  }

  @Test
  fun `a turn that comes and goes between the press and the session takes the words out, however they were sent`() {
    for (way in listOf("Enter", "Steer", "Try again")) box { model, session ->
      take()
      if (way == "Try again") {
        strip = SwitchLine("replay", "Replay", true, "Replay did not start.", listOf(SwitchLink.TRY_AGAIN))
        waitForIdle()
      }
      model.beforeSubmit = { model.beforeSubmit = null; runBlocking { session.send("count") } }
      when (way) {
        "Enter" -> key(Key.Enter)
        "Steer" -> field().performKeyInput { withKeyDown(Key.MetaLeft) { pressKey(Key.Enter) } }
        else -> onNodeWithText("Try again").performClick()
      }
      waitUntil("the other turn is over", 15_000) { model.said().size >= 2 && !model.state.value.running && !session.busy }
      waitUntil("the box is empty after $way", 15_000) { typed().isEmpty() }
      waitForIdle()
      assertEquals(listOf("count", "count") to 0, model.said() to model.state.value.queued.size, way)
      strip = null
    }
  }

  @Test
  fun `words that are typed while a take is on its way stay when it is refused`() = box { model, session ->
    take()
    val pressed = java.util.concurrent.CountDownLatch(1)
    val typedOn = java.util.concurrent.CountDownLatch(1)
    model.beforeSubmit = {
      model.beforeSubmit = null
      pressed.countDown()
      typedOn.await()
      runBlocking { session.send("count") }
    }
    key(Key.Enter)
    pressed.await()
    field().performTextInput(" and more")
    typedOn.countDown()
    waitUntil("the other turn is over", 15_000) { model.said().size == 2 && !model.state.value.running }
    waitForIdle()
    assertEquals("$OFFERED and more", typed())
    assertEquals(listOf("count", "count") to 0, model.said() to model.state.value.queued.size)
  }

  @Test
  fun `a take with nothing in between is sent once by Enter`() = box { model, _ ->
    take()
    key(Key.Enter)
    waitUntil("it is sent", 15_000) { model.said().size == 2 }
    waitForIdle()
    assertEquals(listOf("count", OFFERED), model.said())
    assertEquals("", typed())
  }

  @Test
  fun `an unchanged take is no draft, and does not come back with the box`() = box { model, _ ->
    take()
    mainClock.advanceTimeBy(1_000)
    Thread.sleep(700)
    runBlocking { DraftWrites.await(model.threadId) }
    assertEquals("", Drafts().read(model.threadId))
    shown = false
    waitForIdle()
    runBlocking { DraftWrites.await(model.threadId) }
    assertEquals("", Drafts().read(model.threadId))
    shown = true
    waitForIdle()
    assertEquals("", typed())
  }

  @Test
  fun `Esc in one box ends the suggestions of the thread`() = box { model, session ->
    val number = session.replies.now.value!!.reply.number
    field().requestFocus()
    key(Key.Escape)
    waitForIdle()
    assertEquals(true, session.replies.now.value!!.over)
    assertEquals(number, session.offers.value)
    assertEquals(emptyList<String>(), model.state.value.suggestions)
  }
}
