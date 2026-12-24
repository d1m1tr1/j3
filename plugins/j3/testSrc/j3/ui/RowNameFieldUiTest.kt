package j3.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.agents.agentTest
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The name of a thread edited in its row (board `ThreadName`, N2 and N4). */
@OptIn(ExperimentalTestApi::class)
class RowNameFieldUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }

    private const val TITLE = "Round the totals per order, not per line"
    private const val FIELD = "Name of the thread"
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private val said = ArrayList<String>()
  private var renaming by mutableStateOf<Renaming?>(null)
  private var width by mutableIntStateOf(300)
  private var mode by mutableStateOf(KitMode.Light)
  private var focused: String? = null
  private var selected by mutableStateOf("t")
  private var bar by mutableStateOf<SettleBar?>(null)
  private var threads by mutableStateOf(listOf(
    J3Thread("t", TITLE, "/repo/shop", "claude", null, ThreadState.IDLE, "s", 0, 0).copy(finishedAt = 1, firstPrompt = TITLE),
    J3Thread("u", "Plan the release", "/repo/shop", "codex", null, ThreadState.IDLE, "s2", 0, 0).copy(finishedAt = 1, firstPrompt = "Plan"),
  ))

  private val actions = ThreadsPanelActions(
    open = { said += "open $it" }, menu = { said += "menu $it" },
    keepName = { of, name -> said += "keep ${of.threadId} $name"; renaming = null }, leaveName = { said += "leave ${it.threadId}"; if (renaming == it) renaming = null },
    focusedRow = { focused = it },
  )

  private fun list(test: ComposeUiTest.() -> Unit) = runComposeUiTest {
    setContent {
      val kit = kitValues(mode)
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Column(Modifier.size(width.dp, 260.dp).testTag("list").background(kit.colors.surfaceIsland)) {
            ThreadsPanel(threadsPanelState(threads, 100_000, selectedId = selected), actions, bar, renaming = renaming)
          }
        }
      }
    }
    test()
  }

  private fun ComposeUiTest.begin(id: String = "t", text: String = TITLE, automatic: String = TITLE) {
    runOnIdle { renaming = Renaming(id, text, automatic, RenamePlace.ROW) }
    waitForIdle()
  }

  private fun ComposeUiTest.field() = onNodeWithContentDescription(FIELD)
  private fun ComposeUiTest.typed() = field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text
  private fun ComposeUiTest.key(key: Key) { field().performKeyInput { pressKey(key) }; waitForIdle() }

  @Test
  fun `the whole name is picked, Enter keeps what was typed over it, and the list has the focus again on that row`() = list {
    val row = onNodeWithText("Plan the release").getBoundsInRoot()
    val words = onNodeWithText(TITLE, useUnmergedTree = true).getBoundsInRoot()
    begin()
    field().assertIsFocused()
    // The words stand where the title stood, and no row moves.
    assertEquals(words.left.value, field().getBoundsInRoot().left.value, 1f)
    assertEquals(row, onNodeWithText("Plan the release").getBoundsInRoot())
    field().performTextInput("Cart totals")
    assertEquals("Cart totals", typed())
    key(Key.Enter)
    assertEquals(listOf("keep t Cart totals"), said)
    field().assertDoesNotExist()
    onNodeWithTag(THREAD_LIST).assertIsFocused()
  }

  @Test
  fun `the focus of the list is on the row of the field, also when nothing in the list had it before`() = list {
    begin("u", "Plan the release", "Plan")
    field().assertIsFocused()
    assertEquals("u", focused)
    key(Key.Escape)
    onNodeWithTag(THREAD_LIST).assertIsFocused()
    assertEquals("u", focused)
  }

  @Test
  fun `Esc, a press on another row and one beside the field leave it, each once`() = list {
    begin()
    field().performTextInput("x")
    key(Key.Escape)
    assertEquals(listOf("leave t"), said)
    said.clear()
    begin()
    onNodeWithText("Plan the release").performClick()
    waitForIdle()
    assertEquals(listOf("leave t"), said.filter { it.startsWith("leave") })
    said.clear()
    begin()
    // On the row itself, under the field: it does not open the thread.
    val at = field().getBoundsInRoot()
    onNodeWithTag("list").performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(at.left.value + 20f, at.bottom.value + 12f)); press(); release() }
    waitForIdle()
    assertEquals(listOf("leave t"), said)
    field().assertDoesNotExist()
  }

  @Test
  fun `the keys and a press in the field are its own - no row is opened, jumped to or folded`() = list {
    begin()
    field().performMouseInput { moveTo(center); press(); release() }
    waitForIdle()
    field().assertIsFocused()
    for (key in listOf(Key.P, Key.DirectionDown, Key.DirectionLeft, Key.Spacebar, Key.Tab, Key.MoveHome)) key(key)
    field().assertIsFocused()
    assertEquals(emptyList<String>(), said)
  }

  @Test
  fun `an empty field shows the name that Enter brings back, and no more goes in than a name holds`() = list {
    begin(text = "Cart totals")
    onNodeWithText(TITLE, useUnmergedTree = true).assertDoesNotExist()
    key(Key.Backspace)
    assertEquals("", typed())
    onNodeWithText(TITLE, useUnmergedTree = true).assertExists()
    field().performTextInput("x".repeat(100))
    field().performTextInput("one\ntwo three four five six")
    assertEquals("x".repeat(100) + "one two three four f", typed())
    key(Key.Enter)
    assertEquals(1, said.size)
  }

  @Test
  fun `a paste over the whole name that ends as the old name did is taken from its start`() = list {
    begin(text = "Z")
    field().performTextInput("a".repeat(120) + "Z")
    assertEquals("a".repeat(120), typed())
  }

  @Test
  fun `Rename again on the same row begins again`() = list {
    begin()
    field().performTextInput("x")
    begin()
    field().assertIsFocused()
    assertEquals(TITLE, typed())
    assertEquals(TITLE, renaming?.text)
  }

  @Test
  fun `a field that is scrolled out of sight is left`() = list {
    runOnIdle { threads = threads + List(30) { J3Thread("m$it", "More $it", "/repo/shop", "claude", null, ThreadState.IDLE, "s$it", 0, 0).copy(finishedAt = 1, firstPrompt = "More") } }
    waitForIdle()
    begin()
    onNodeWithTag(THREAD_LIST).performMouseInput { moveTo(center); scroll(3f) }
    waitForIdle()
    assertEquals(emptyList<String>(), said.filter { it.startsWith("leave") && renaming != null })
    onNodeWithTag(THREAD_LIST).performMouseInput { moveTo(center); scroll(200f) }
    waitForIdle()
    assertEquals(listOf("leave t"), said)
    field().assertDoesNotExist()
  }

  @Test
  fun `the row that has the focus of the list is known, for the key of Rename`() = list {
    onNodeWithText("Plan the release").performClick()
    waitForIdle()
    assertEquals("u", focused)
  }

  @Test
  fun `in a narrow list the word of the row gives way to the field, and its dot stays`() = list {
    val works = threads[0].copy(state = ThreadState.WORKING, turnStartedAt = 1)
    runOnIdle { threads = listOf(works); width = 200 }
    // The section's head has the same word.
    fun words() = onAllNodesWithText("Working", useUnmergedTree = true).fetchSemanticsNodes().size
    waitForIdle()
    assertEquals(2, words())
    begin()
    assertEquals(1, words())
    runOnIdle { width = 300 }
    waitForIdle()
    assertEquals(2, words())
  }

  @Test
  fun `pictures`() = list {
    for (each in listOf(KitMode.Light, KitMode.Dark)) for (wide in listOf(300, 240, 200)) {
      runOnIdle { mode = each; width = wide }
      begin()
      capturePanel("list", "${each.name.lowercase()}-rename-$wide", wide, 260, "threads")
      field().performTextInput("Round the totals per order and keep the exact line prices for the three tax rates")
      waitForIdle()
      capturePanel("list", "${each.name.lowercase()}-rename-$wide-long", wide, 260, "threads")
      key(Key.Escape)
      begin(text = "Cart totals")
      key(Key.Backspace)
      capturePanel("list", "${each.name.lowercase()}-rename-$wide-empty", wide, 260, "threads")
      key(Key.Escape)
    }
  }

  @Test
  fun `pictures of every kind of thread`() = list {
    val done = threads
    val works = done[0].copy(state = ThreadState.WORKING, turnStartedAt = 1)
    val fresh = J3Thread("n", "New thread", "/repo/shop", "claude", null, ThreadState.IDLE, null, 0, 0)
    val settled = done[0].copy(state = ThreadState.SETTLED)
    val review = done[1].copy(id = "r", title = "Review: $TITLE", reviewOf = j3.review.ReviewOf("t", TITLE, ""))
    for (each in listOf(KitMode.Light, KitMode.Dark)) {
      fun shot(name: String, of: J3Thread, all: List<J3Thread>, wide: Int = 300) {
        runOnIdle { mode = each; width = wide; threads = all; selected = of.id }
        waitForIdle()
        if (name == "settled") { onNodeWithText("Settled", substring = true).performClick(); waitForIdle() }
        val at = renamingOf(of, RenamePlace.ROW)
        begin(of.id, at.text, at.automatic)
        field().assertIsFocused()
        capturePanel("list", "${each.name.lowercase()}-kind-$name", wide, 260, "threads")
        key(Key.Escape)
        if (name == "settled") { onNodeWithText("Settled", substring = true).performClick(); waitForIdle() }
      }
      shot("works", works, listOf(works, done[1]))
      shot("works-200", works, listOf(works, done[1]), 200)
      shot("fresh", fresh, listOf(fresh, done[0]))
      shot("settled", settled, listOf(settled, done[1]))
      shot("review", review, listOf(done[0], review))
      runOnIdle { threads = done; selected = "t"; bar = SettleBar(RENAME_BAR, renameWord("rename.failed", TITLE), canUndo = false) }
      capturePanel("list", "${each.name.lowercase()}-kind-refused", 300, 260, "threads")
      runOnIdle { bar = null }
    }
  }
}
