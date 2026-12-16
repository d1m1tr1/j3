package j3.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import j3.dev.ThreadListSamples
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class ThreadsPanelUiTest {
  companion object {
    /** Skia's cleaner thread lives as long as the process: started before the tests, it is no test's leak. */
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  /** Lets a frame that the closed scene left on a Swing timer end before the test does. */
  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  private val opened = ArrayList<String>()
  private val openedAt = ArrayList<Pair<String, String>>()
  private val menus = ArrayList<String>()
  private val asked = ArrayList<String>()
  private val actions = ThreadsPanelActions(
    newThread = { asked += "new" },
    open = { opened += it },
    openAt = { id, key -> openedAt += id to key },
    menu = { menus += it },
    listMenu = { _, _ -> asked += "list menu" },
  )

  private fun androidx.compose.ui.test.ComposeUiTest.panel(state: ThreadsPanelState = ThreadListSamples.frame3State(), hits: MessageHits = MessageHits(), typeQuery: String? = null) {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Box(Modifier.size(316.dp, 900.dp)) { ThreadsPanel(state, actions, hits = hits, typeQuery = typeQuery) }
      }
    }
  }

  private fun androidx.compose.ui.test.ComposeUiTest.row(title: String) = onNodeWithContentDescription(title, substring = true)

  @Test
  fun `the header has the field, Group and sort and New Thread, in Tab order`() = runComposeUiTest {
    panel()
    onNodeWithContentDescription("Filter threads").requestFocus()
    onNodeWithContentDescription("Filter threads").performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithContentDescription("Group and sort").assertIsFocused()
    onNodeWithContentDescription("Group and sort").performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithContentDescription("New Thread", substring = true).assertIsFocused()
    onNodeWithContentDescription("New Thread", substring = true).performClick()
    onNodeWithContentDescription("Group and sort").performClick()
    waitForIdle()
    assertEquals(listOf("new", "list menu"), asked)
  }

  @Test
  fun `Tab enters the list once and Enter opens the focused thread`() = runComposeUiTest {
    panel()
    onNodeWithContentDescription("New Thread", substring = true).requestFocus()
    onNodeWithContentDescription("New Thread", substring = true).performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithTag(THREAD_LIST).assertIsFocused()
    // The first item is the head of Pinned; the row of Improvements is under it.
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("imp"), opened)
    // One stop: the next Tab leaves the list (for the buttons of the focused row), it does not go to the next row.
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.DirectionDown); pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("imp", "pay"), opened)
  }

  @Test
  fun `a head folds with a click, Enter, Left and Right`() = runComposeUiTest {
    panel()
    fun shown(title: String) = onAllNodesWithText(title, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    assertTrue(shown("Improvements"))
    onNodeWithTag(THREAD_LIST).requestFocus()
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.MoveHome); pressKey(Key.DirectionLeft) }
    waitForIdle()
    assertEquals(false, shown("Improvements"), "Left closes the head")
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.DirectionRight) }
    waitForIdle()
    assertEquals(true, shown("Improvements"), "Right opens it")
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(false, shown("Improvements"), "Enter folds it")
    onNodeWithContentDescription("Pinned", substring = true).performClick()
    waitForIdle()
    assertEquals(true, shown("Improvements"), "a click folds it")
    assertEquals(emptyList<String>(), opened)
  }

  @Test
  fun `a press on a child row opens its line`() = runComposeUiTest {
    panel()
    onNodeWithContentDescription("Measure image weights", substring = true).performClick()
    waitForIdle()
    assertEquals(listOf("img" to "k2"), openedAt)
  }

  @Test
  fun `the right press and Control-press open the menu`() = runComposeUiTest {
    panel()
    row("Cart totals with tax").performMouseInput { moveTo(center); press(MouseButton.Secondary); release(MouseButton.Secondary) }
    waitForIdle()
    assertEquals(listOf("tax"), menus)
    assertEquals(emptyList<String>(), opened, "the right press opens no thread")
    // Control with the left button is the right press on macOS ([opensRowMenu]); elsewhere it opens the thread.
    row("Cart totals with tax").performKeyInput { keyDown(Key.CtrlLeft) }
    row("Cart totals with tax").performMouseInput { moveTo(center); press(MouseButton.Primary); release(MouseButton.Primary) }
    row("Cart totals with tax").performKeyInput { keyUp(Key.CtrlLeft) }
    waitForIdle()
    if (com.intellij.openapi.util.SystemInfo.isMac) {
      assertEquals(listOf("tax", "tax"), menus)
      assertEquals(emptyList<String>(), opened)
    }
    else assertEquals(listOf("tax"), opened)
  }

  @Test
  fun `a search shows In messages with the snippet`() = runComposeUiTest {
    val hits = MessageHits("tax", listOf(j3.palette.PaletteItem.MessageItem("rel", "t2-a", "…the tax rules change in the release notes…", "Release 0.2.0")))
    panel(hits = hits, typeQuery = "tax")
    waitForIdle()
    assertTrue(onAllNodesWithText("In messages", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    assertTrue(onAllNodesWithText("…the tax rules change in the release notes…", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    assertEquals("tax", onNodeWithContentDescription("Filter threads").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
  }

  @Test
  fun `Codex on 1f957ef - an open head says it is expanded, with or without its chevron`() = runComposeUiTest {
    panel()
    // Done has no chevron while open; Settled would have one.
    onNodeWithContentDescription("Done, 3, expanded").assertExists()
    onNodeWithContentDescription("Needs you, 4, expanded").assertExists()
  }

  @Test
  fun `Codex on 1f957ef - until the card, a row's tooltip says why it keeps its worktree, its agent, place and checks`() {
    val row = ThreadRow("a", "Fix it", "", ThreadStatus.IDLE, "2d", kind = RowKind.SETTLED, agentId = "claude", agentName = "Claude Code", model = "Opus 5.5",
      branch = "c/fix", place = "own worktree", checkedBy = listOf("Codex"), tip = "Keeps its worktree: 2 files not committed")
    val tip = rowTipText(row).lines()
    assertEquals("Keeps its worktree: 2 files not committed", tip.first())
    assertTrue("Claude Code · Opus 5.5" in tip, tip.toString())
    assertTrue("c/fix · own worktree" in tip, tip.toString())
    assertTrue("Checked by Codex" in tip, tip.toString())
  }

  private val archivedRows = listOf(
    j3.threads.ArchivedRow("old", "Old onboarding flow", "shop", "3d ago"),
    j3.threads.ArchivedRow("lay", "Try the second layout", "PaperSpace", "2w ago"),
  )
  private val restored = ArrayList<String>()
  private val deleted = ArrayList<String>()
  private val scopes = ArrayList<Boolean>()
  private var closed = 0
  private val archiveActions = ThreadsPanelActions(
    restore = { restored += it }, delete = { deleted += it }, archivedScope = { scopes += it }, closeArchived = { closed++ },
  )

  private fun androidx.compose.ui.test.ComposeUiTest.archive(width: Int = 316) {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Box(Modifier.size(width.dp, 600.dp)) {
          ThreadsPanel(ThreadListSamples.frame3State(), archiveActions, archived = ArchivedList("Archived · 14", archivedRows, scopes = true, all = true, empty = null))
        }
      }
    }
  }

  @Test
  fun `the archived list restores and deletes from the keyboard`() = runComposeUiTest {
    archive()
    onNodeWithContentDescription("Back to threads").requestFocus()
    // Back, the scope (one stop), then Restore and Delete… of the first row.
    onNodeWithContentDescription("Back to threads").performKeyInput { pressKey(Key.Tab); pressKey(Key.Tab); pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("old"), restored)
    onRoot().performKeyInput { pressKey(Key.Tab); pressKey(Key.Spacebar) }
    waitForIdle()
    assertEquals(listOf("old"), deleted)
  }

  @Test
  fun `the scope is one Tab stop with Left and Right`() = runComposeUiTest {
    archive()
    onNodeWithContentDescription("Back to threads").requestFocus()
    onNodeWithContentDescription("Back to threads").performKeyInput { pressKey(Key.Tab); pressKey(Key.DirectionRight) }
    waitForIdle()
    assertEquals(listOf(false), scopes)
    onRoot().performKeyInput { pressKey(Key.Tab); pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("old"), restored, "the next Tab is the first row's Restore, not the other option")
  }

  @Test
  fun `back returns to the list`() = runComposeUiTest {
    archive()
    onNodeWithContentDescription("Back to threads").performClick()
    waitForIdle()
    assertEquals(1, closed)
  }

  @Test
  fun `narrow, the buttons stand under the words, and wide beside them`() {
    for ((width, under) in listOf(240 to true, 316 to false)) runComposeUiTest {
      archive(width)
      val words = onAllNodesWithText("Old onboarding flow", useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
      val restore = onAllNodesWithText("Restore", useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
      if (under) assertTrue(restore.top >= words.bottom, "$width: $words $restore")
      else assertTrue(restore.left >= words.right && restore.top < words.bottom, "$width: $words $restore")
    }
  }

  private val pageActions = ArrayList<String>()
  private val pagesActions = ThreadsPanelActions(
    undoSettle = { pageActions += "undo $it" }, barAct = { pageActions += "act ${it.words}" }, cancelClone = { pageActions += "clone" },
    addProject = { pageActions += "add" }, startWithoutProject = { pageActions += "without" }, openArchived = { pageActions += "archived" },
  )

  private fun androidx.compose.ui.test.ComposeUiTest.page(
    state: ThreadsPanelState = ThreadListSamples.frame3State(), bar: SettleBar? = null, clone: j3.projects.CloneNotice? = null, width: Int = 316,
  ) {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Box(Modifier.size(width.dp, 700.dp)) { ThreadsPanel(state, pagesActions, bar = bar, clone = clone) }
      }
    }
  }

  private fun androidx.compose.ui.test.ComposeUiTest.layoutOf(words: String): androidx.compose.ui.text.TextLayoutResult {
    val node = onAllNodesWithText(words, substring = true, useUnmergedTree = true).fetchSemanticsNodes().first()
    val results = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
    node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
    return results.single()
  }

  @Test
  fun `Undo and Add project are buttons with their words`() = runComposeUiTest {
    var bar by androidx.compose.runtime.mutableStateOf<SettleBar?>(SettleBar("upd", "Settled “Update button in Settings › Agents” · worktree removed", canUndo = true))
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Box(Modifier.size(316.dp, 700.dp)) { ThreadsPanel(ThreadListSamples.frame3State(), pagesActions, bar = bar) }
      }
    }
    onNode(androidx.compose.ui.test.hasContentDescription("Undo") and androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button)).performClick()
    waitForIdle()
    bar = SettleBar("n", "A link names a thread of PaperSpace, which is out of j3.", canUndo = false, act = BarAct.AddProject("/w/PaperSpace", "n"))
    waitForIdle()
    onNode(androidx.compose.ui.test.hasContentDescription("Add project") and androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button)).performClick()
    waitForIdle()
    assertEquals(listOf("undo upd", "act Add project"), pageActions)
    // A settled thread's line is one line, cut.
    bar = SettleBar("upd", "Settled “Audit image sizes on product pages and in the cart and the checkout” · worktree removed", canUndo = true)
    waitForIdle()
    assertEquals(1, layoutOf("Settled “Audit").lineCount)
  }

  @Test
  fun `a removal bar wraps to four lines`() = runComposeUiTest {
    val words = "PaperSpace is out of j3 and out of every workspace. Its 4 threads are out of sight, not deleted. The folder, its files, worktrees and branches stay."
    page(bar = SettleBar(REMOVAL_BAR, words, canUndo = false, act = BarAct.UndoRemoval(j3.projects.RemovedPlaces("/w/PaperSpace", 1, emptyMap()), "PaperSpace")), width = 240)
    val layout = layoutOf("PaperSpace is out of j3")
    assertEquals(4, layout.lineCount)
    assertTrue(layout.hasVisualOverflow)
  }

  @Test
  fun `the clone notice says its problem in danger and Dismiss`() = runComposeUiTest {
    page(clone = j3.projects.CloneNotice("shop", "the address asks for a sign-in that git does not have."))
    assertEquals(kitValues(KitMode.Light).colors.danger, layoutOf("Could not clone shop:").layoutInput.style.color)
    onNodeWithContentDescription("Dismiss").performClick()
    waitForIdle()
    assertEquals(listOf("clone"), pageActions)
  }

  @Test
  fun `the empty page has its two buttons and the archived link`() = runComposeUiTest {
    page(state = ThreadsPanelState(emptyList(), archivedLink = "Archived · 2"))
    onNodeWithContentDescription("Add project").performClick()
    onNodeWithContentDescription("Start without a project").performClick()
    onNodeWithContentDescription("Archived · 2").performClick()
    waitForIdle()
    assertEquals(listOf("add", "without", "archived"), pageActions)
    assertEquals(kitValues(KitMode.Light).colors.ink, layoutOf("What should we work on?").layoutInput.style.color)
  }

  @Test
  fun `Codex on 5200f5e - the keyboard reaches the whole words of a cut bar`() = runComposeUiTest {
    val words = "PaperSpace is out of j3 and out of every workspace. Its 4 threads are out of sight, not deleted. The folder, its files, worktrees and branches stay."
    page(bar = SettleBar(REMOVAL_BAR, words, canUndo = false, act = BarAct.UndoRemoval(j3.projects.RemovedPlaces("/w/PaperSpace", 1, emptyMap()), "PaperSpace")), width = 240)
    onNodeWithContentDescription(words).requestFocus()
    waitForIdle()
    onNodeWithContentDescription(words).assertIsFocused()
    val layout = layoutOf("PaperSpace is out of j3")
    assertTrue(layout.lineCount > 4 && !layout.hasVisualOverflow, "${layout.lineCount}")
  }

  @Test
  fun `Codex on 5200f5e - a button too narrow for its words ends them in an ellipsis and says them whole`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light, base = 18)) {
        Box(Modifier.size(120.dp, 100.dp)) { j3.ui.kit.KitButton("Start without a project", {}) }
      }
    }
    onNodeWithContentDescription("Start without a project").assertExists()
    val cut = layoutOf("Start without")
    // One line, cut where the button ends, with the ellipsis (Skia does not report the ellipsis back).
    assertEquals(androidx.compose.ui.text.style.TextOverflow.Ellipsis, cut.layoutInput.overflow)
    assertEquals(false, cut.layoutInput.softWrap)
    assertTrue(cut.getLineEnd(0, visibleEnd = true) < "Start without a project".length)
    assertEquals(1, cut.lineCount)
  }
}
