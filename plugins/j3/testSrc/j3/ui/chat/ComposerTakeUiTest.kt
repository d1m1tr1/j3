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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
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
import j3.ui.kit.runJ3ComposeUiTest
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
  /** Nothing is offered yet, as while the box waits for the agent's own. */
  private var waiting by mutableStateOf(false)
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
        runJ3ComposeUiTest {
          setContent {
            val state by model.state.collectAsState()
            JewelTheme(testTheme(kit), swingCompatMode = false) {
              CompositionLocalProvider(LocalKit provides kit) {
                Box(Modifier.size(700.dp, 500.dp)) {
                  if (shown) Composer(state.copy(suggestions = if (state.running || waiting || state.suggestionsOf == null) emptyList() else listOf(OFFERED, "Continue"), switchLine = strip), model)
                }
              }
            }
          }
          waitUntil("the suggestion is offered", 15_000) { model.state.value.let { !it.running && it.suggestionsOf != null } }
          // The model can be ahead of the box: Tab takes what the box has drawn.
          waitUntil("the suggestion is drawn", 15_000) { onAllNodesWithText(OFFERED, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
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

  @Test
  fun `Codex on 41b9fcb04dd2 - a file that was attached to a take and taken out again does not make it the user's`() = box { model, _ ->
    take()
    val file = java.nio.file.Files.createTempFile("take", ".txt").also { java.nio.file.Files.writeString(it, "x") }
    ComposerRequests.attach(model.threadId, listOf(file))
    waitUntil("the chip is there", 15_000) { ComposerDev.chips[model.threadId].orEmpty().isNotEmpty() }
    assertEquals(OFFERED, typed())
    asks(model)
    assertEquals("", typed())
    java.nio.file.Files.delete(file)
  }

  @Test
  fun `Codex on 41b9fcb04dd2 - while the draft is being read nothing is taken, and the user's words of before come`() {
    var goes = java.util.concurrent.CountDownLatch(1)
    box { model, _ ->
      shown = false
      waitForIdle()
      Drafts().write(model.threadId, "My words of before", emptyList())
      model.beforeDraftRead = { goes.await() }
      shown = true
      waitForIdle()
      field().requestFocus()
      key(Key.Tab)
      waitForIdle()
      assertEquals("", typed(), "taken before the draft was there")
      goes.countDown()
      waitUntil("the draft is there", 15_000) { "My words of before" in typed() }
    }
  }

  /**
   * Draft reads and view-model flows run off the UI thread. Without a test dispatcher for effects, they resume on
   * those background threads and write Compose state while the test observes snapshots.
   */
  @Test
  fun `the state of the box changes on a thread of the test`() {
    val goes = java.util.concurrent.CountDownLatch(1)
    box { model, _ ->
      val elsewhere = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
      val own = setOf(Thread.currentThread(), runOnUiThread { Thread.currentThread() })
      val writes = androidx.compose.runtime.snapshots.Snapshot.registerGlobalWriteObserver {
        if (Thread.currentThread() !in own) elsewhere += Thread.currentThread().name
      }
      try {
        shown = false
        waitForIdle()
        Drafts().write(model.threadId, "My words of before", emptyList())
        model.beforeDraftRead = { goes.await() }
        shown = true
        waitForIdle()
        field().requestFocus()
        key(Key.Tab)
        waitForIdle()
        goes.countDown()
        waitUntil("the draft is there", 15_000) { "My words of before" in typed() }
        waitForIdle()
      }
      finally {
        writes.dispose()
      }
      assertEquals(emptySet<String>(), elsewhere)
    }
  }

  @Test
  fun `Codex on 41b9fcb04dd2 - a word typed before anything is offered ends the wait in every window`() = box { model, session ->
    // The next reply, with nothing offered.
    waiting = true
    runBlocking { session.send("count") }
    waitUntil("its end is known", 15_000) { model.state.value.suggestionsOf == session.offers.value }
    waitForIdle()
    assertEquals(false, session.replies.now.value?.over)
    field().requestFocus()
    field().performTextInput("a")
    waitForIdle()
    assertEquals(true, session.replies.now.value?.over)
  }

  @Test
  fun `Codex on 41b9fcb04dd2 - what the box sends says what of it the user wrote, and nothing of what came back into it`() = box { model, session ->
    // A message that waits, with a comment in it, comes back for an edit.
    model.send("two-asks")
    waitUntil("it waits for an approval", 15_000) { model.state.value.running && model.state.value.openRequests > 0 }
    session.queue(j3.agents.Message("src/App.kt:3 val key = 1", typed = null))
    waitUntil("it waits", 15_000) { model.state.value.queued.size == 1 }
    val back = model.state.value.queued.single()
    onNodeWithContentDescription("message 1 of 1", substring = true).performClick()
    onNodeWithText("Edit").performClick()
    waitForIdle()
    assertEquals(back.text, typed())
    field().performTextInput(" and mine")
    waitForIdle()
    field().performKeyInput { pressKey(Key.Enter) }
    waitUntil("it waits again", 15_000) { model.state.value.queued.size == 1 }
    assertEquals(null, session.queued.value.single().typed)
    waitForIdle()
    field().performTextInput("Round the totals")
    waitForIdle()
    field().performKeyInput { pressKey(Key.Enter) }
    waitUntil("both wait", 15_000) { model.state.value.queued.size == 2 }
    assertEquals("Round the totals", session.queued.value.last().typed)
  }

  @Test
  fun `second review - a file that is still being looked at ends the suggestions from its first moment`() = box { model, session ->
    waiting = true
    runBlocking { session.send("count") }
    waitUntil("its end is known", 15_000) { model.state.value.suggestionsOf == session.offers.value }
    waitForIdle()
    assertEquals(false, session.replies.now.value?.over)
    // It is there and cannot be taken in yet: the look at it takes long.
    val goes = java.util.concurrent.CountDownLatch(1)
    model.beforeAttach = { goes.await() }
    val file = java.nio.file.Files.createTempFile("slow", ".txt").also { java.nio.file.Files.writeString(it, "x") }
    ComposerRequests.attach(model.threadId, listOf(file))
    waitUntil("the reply is over for the box", 5_000) { session.replies.now.value?.over == true }
    assertEquals(emptyList<String>(), ComposerDev.chips[model.threadId].orEmpty())
    assertEquals(false, session.boxOpen())
    goes.countDown()
    waitUntil("the chip is there", 15_000) { ComposerDev.chips[model.threadId].orEmpty().isNotEmpty() }
    java.nio.file.Files.delete(file)
  }

  @Test
  fun `a file that is refused leaves the box as empty as it was`() = box { model, session ->
    waitUntil("the box is seen", 5_000) { session.boxOpen() }
    // Not there: refused at once, before the box is drawn again.
    ComposerRequests.attach(model.threadId, listOf(java.nio.file.Path.of("/tmp/j3-no-such-file.txt")))
    waitUntil("it was looked at", 15_000) { session.replies.now.value?.over == true }
    waitUntil("the box is empty again", 5_000) { session.boxOpen() }
  }

  @Test
  fun `a file that is still being looked at when the next reply ends leaves nothing to take`() = box { model, session ->
    val goes = java.util.concurrent.CountDownLatch(1)
    model.beforeAttach = { goes.await() }
    val file = java.nio.file.Files.createTempFile("slow", ".txt").also { java.nio.file.Files.writeString(it, "x") }
    ComposerRequests.attach(model.threadId, listOf(file))
    waitUntil("it is taken in", 5_000) { session.replies.now.value?.over == true }
    runBlocking { session.send("count") }
    waitUntil("the next reply is known", 15_000) { model.state.value.suggestionsOf == session.offers.value }
    waitForIdle()
    field().requestFocus()
    key(Key.Tab)
    waitForIdle()
    assertEquals(false, OFFERED in typed())
    goes.countDown()
    waitUntil("the chip is there", 15_000) { ComposerDev.chips[model.threadId].orEmpty().isNotEmpty() }
    java.nio.file.Files.delete(file)
  }
}
