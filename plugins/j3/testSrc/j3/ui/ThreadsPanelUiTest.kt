package j3.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.click
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import j3.dev.ThreadListSamples
import j3.ui.kit.KitMode
import j3.ui.kit.KitSpace
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.motionFrames
import j3.ui.kit.motionSurface
import j3.ui.kit.passMs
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
    settle = { id, on -> asked += "settle $id $on" },
    pin = { id, on -> asked += "pin $id $on" },
    openAt = { id, key -> openedAt += id to key },
    menu = { menus += it },
    listMenu = { _, _ -> asked += "list menu" },
    filters = { _, _ -> asked += "filters" },
  )

  private fun androidx.compose.ui.test.ComposeUiTest.panel(state: ThreadsPanelState = ThreadListSamples.frame3State(), hits: MessageHits = MessageHits(), typeQuery: String? = null) {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Box(Modifier.size(316.dp, 900.dp)) { ThreadsPanel(state, actions, hits = hits, typeQuery = typeQuery) }
      }
    }
  }


  @Test
  fun `the row that takes a drop says so, and no other row does`() {
    for (mode in listOf(KitMode.Light, KitMode.Dark)) for (target in listOf(null, "row:lay", "projects")) {
      DropDev.shown.value = target
      runComposeUiTest {
        val kit = kitValues(mode)
        setContent {
          org.jetbrains.jewel.foundation.theme.JewelTheme(j3.ui.kit.testTheme(kit), swingCompatMode = false) {
            CompositionLocalProvider(LocalKit provides kit, androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f)) {
              Box(Modifier.size(316.dp, 420.dp).testTag("list").background(kit.colors.surfaceIsland)) { ThreadsPanel(ThreadListSamples.frame3State(), actions) }
            }
          }
        }
        waitForIdle()
        assertEquals(if (target == "row:lay") 1 else 0, onAllNodesWithText(dropWord("thread"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(if (target == "projects") 1 else 0, onAllNodesWithText(dropWord("project"), useUnmergedTree = true).fetchSemanticsNodes().size)
        val name = when (target) { null -> "threads-rest"; "projects" -> "threads-project"; else -> "threads-row" }
        run { capturePanel("list", "$name-${mode.name.lowercase()}", 316, 420, "drops") }
      }
      DropDev.shown.value = null
      awaitSwingTimers()
    }
  }

  /** The words of line 2 end before the tag, the tag has the place of the project, and the row keeps its height, for each kind of row. */
  @Test
  fun `the tag of a row that takes a drop lies over no words and moves nothing`() {
    val rows = ThreadListSamples.frame3State().groups.flatMap { it.rows }.associateBy { it.threadId }
    val samples = listOf(rows.getValue("upd"), rows.getValue("lay"), rows.getValue("pay"), rows.getValue("pay").copy(selected = true), rows.getValue("tax"), rows.getValue("rev"), rows.getValue("upd").copy(kind = RowKind.SETTLED))
    // A row with its buttons on line 2, as under the pointer, is lower than its chip.
    val withButtons = rows.getValue("img").copy(prTone = rows.getValue("tax").prTone, prNumber = "#41")
    for (row in samples + withButtons) for (width in listOf(200, 316)) runComposeUiTest {
      var over by mutableStateOf(false)
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light), androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f)) {
          Box(Modifier.width(width.dp).testTag("row")) { j3.ui.kit.KitThreadRow(row, inList = if (row == withButtons) j3.ui.kit.RowShown(over = false, ring = true, inside = false) else null, buttons = { Box(Modifier.size(16.dp)) }, onAnswer = {}, dropWords = if (over) dropWord("thread") else null) }
        }
      }
      waitForIdle()
      val what = "${row.threadId} ${row.kind} selected=${row.selected} at $width"
      val before = onNodeWithTag("row").fetchSemanticsNode().size
      over = true
      waitForIdle()
      assertEquals(before, onNodeWithTag("row").fetchSemanticsNode().size, what)
      val tag = onNodeWithText(dropWord("thread"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        .let { it.copy(left = it.left - KitSpace.s1_5, right = it.right + KitSpace.s1_5) }
      assertEquals(width - 8f, tag.right, 1f, what)
      val texts = onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
        .filter { it.layoutInfo.isPlaced && it.config[SemanticsProperties.Text].none { t -> t.text == dropWord("thread") } }
      assertEquals(emptyList<String>(), texts.filter { it.boundsInRoot.overlaps(tag) }.map { it.config[SemanticsProperties.Text].toString() }, what)
      assertEquals(0, onAllNodesWithText(row.projectLabel, useUnmergedTree = true).fetchSemanticsNodes().count { it.layoutInfo.isPlaced }, what)
    }
  }

  @Test
  fun `the header has search, direct filters, group and sort and new thread in Tab order`() = runComposeUiTest {
    panel()
    onNodeWithContentDescription("Filter threads").requestFocus()
    onNodeWithContentDescription("Filter threads").performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    val filters = onNodeWithContentDescription("Filter by project, label or unread")
    filters.assertIsFocused()
    filters.performKeyInput { pressKey(Key.Enter); pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithContentDescription("Group and sort").assertIsFocused()
    onNodeWithContentDescription("Group and sort").performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithContentDescription("New Thread", substring = true).assertIsFocused()
    onNodeWithContentDescription("New Thread", substring = true).performClick()
    onNodeWithContentDescription("Group and sort").performClick()
    waitForIdle()
    assertEquals(listOf("filters", "new", "list menu"), asked)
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
    rowOf("Cart totals with tax").performMouseInput { moveTo(center); press(MouseButton.Secondary); release(MouseButton.Secondary) }
    waitForIdle()
    assertEquals(listOf("tax"), menus)
    assertEquals(emptyList<String>(), opened, "the right press opens no thread")
    // Control with the left button is the right press on macOS ([opensRowMenu]); elsewhere it opens the thread.
    rowOf("Cart totals with tax").performKeyInput { keyDown(Key.CtrlLeft) }
    rowOf("Cart totals with tax").performMouseInput { moveTo(center); press(MouseButton.Primary); release(MouseButton.Primary) }
    rowOf("Cart totals with tax").performKeyInput { keyUp(Key.CtrlLeft) }
    waitForIdle()
    if (com.intellij.openapi.util.SystemInfo.isMac) {
      assertEquals(listOf("tax", "tax"), menus)
      assertEquals(emptyList<String>(), opened)
    }
    else assertEquals(listOf("tax"), opened)
  }

  @Test
  fun `Tab after New Thread skips the empty results and reaches the next visible action`() = runComposeUiTest {
    val bar = SettleBar("upd", "Settled", canUndo = true)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Box(Modifier.size(316.dp, 664.dp)) {
          ThreadsPanel(ThreadListSamples.frame3State(), pagesActions, bar = bar, hits = MessageHits("missing-thread-xyz"), typeQuery = "missing-thread-xyz")
        }
      }
    }
    waitForIdle()
    assertTrue(onAllNodesWithText("No thread matches.", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    val plus = onNodeWithContentDescription("New Thread", substring = true)
    plus.requestFocus()
    plus.performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithContentDescription("Undo").assertIsFocused()
    onRoot().performKeyInput { keyDown(Key.ShiftLeft); pressKey(Key.Tab); keyUp(Key.ShiftLeft) }
    waitForIdle()
    plus.assertIsFocused()
  }

  @Test
  fun `keep title matches visible while the message index catches up`() = runComposeUiTest {
    var hits by androidx.compose.runtime.mutableStateOf(MessageHits())
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Box(Modifier.size(200.dp, 664.dp)) {
          ThreadsPanel(ThreadListSamples.frame3State(), actions, hits = hits, typeQuery = "Improvements")
        }
      }
    }
    waitForIdle()
    onNodeWithContentDescription("Improvements", substring = true).assertExists()
    fun progress() = onAllNodesWithText("Searching messages…", useUnmergedTree = true).fetchSemanticsNodes().size
    assertEquals(1, progress())
    hits = MessageHits("Improvements", pending = true)
    waitForIdle()
    assertEquals(1, progress())
    hits = MessageHits("Improvements")
    waitForIdle()
    assertEquals(0, progress())
  }

  @Test
  fun `Done and Settled keep their folds when the list leaves and returns`() = runComposeUiTest {
    val sections = androidx.compose.runtime.mutableStateOf(INITIALLY_COLLAPSED)
    var visible by androidx.compose.runtime.mutableStateOf(true)
    val state = ThreadsPanelState(listOf(
      ThreadGroup("Done", listOf(ThreadRow("a", "Done thread", "", ThreadStatus.IDLE, "2h")), DONE_ID),
      ThreadGroup("Settled", listOf(ThreadRow("b", "Settled thread", "", ThreadStatus.SETTLED, "3d")), SETTLED_ID),
    ))
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        if (visible) Box(Modifier.size(240.dp, 664.dp)) { ThreadsPanel(state, actions, sections = sections) }
      }
    }
    val done = onNodeWithContentDescription("Done, 1, expanded")
    assertEquals("The agent finished its turn. Send a message to continue.", done.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    done.performClick()
    onNodeWithContentDescription("Settled, 1, collapsed").performClick()
    waitForIdle()
    visible = false
    waitForIdle()
    visible = true
    waitForIdle()
    onNodeWithContentDescription("Done, 1, collapsed").assertExists()
    val settled = onNodeWithContentDescription("Settled, expanded")
    assertEquals("You marked these threads as finished. Choose Reopen to continue.",
                 settled.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    assertEquals(setOf(DONE_ID), sections.value)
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
  fun `Codex on 1f957ef - a settled row's card says why it keeps its worktree, its agent, place and checks`() {
    val row = ThreadRow("a", "Fix it", "", ThreadStatus.IDLE, "2d", kind = RowKind.SETTLED, agentId = "claude", agentName = "Claude Code", model = "Opus 5.5",
      branch = "c/fix", place = "own worktree", checkedBy = listOf("Codex"), tip = "Keeps its worktree: 2 files not committed")
    val tip = tipLines(row).map { line -> tipParts(line).let { listOf(it.lead, it.text, it.tail).filter { part -> part.isNotEmpty() }.joinToString(" ") } }
    assertTrue("Keeps its worktree: 2 files not committed" in tip, tip.toString())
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

  private val answers = ArrayList<String>()
  private val answerActions = ThreadsPanelActions(answer = { id, key, choice, revision -> answers += "$id $key $choice $revision" })

  /** Frame 3 with the approval of `pay` in front, asking [ask] of [kind]. */
  private fun asking(ask: j3.ui.details.NeedsYou?, kind: String = "execute", chip: String = "Approval", unreadable: Boolean = false, question: Boolean = false): ThreadsPanelState {
    val threads = ThreadListSamples.frame3.map { if (it.id == "pay" && question) it.copy(question = true) else it }
    val waiting = ThreadListSamples.frame3Waiting + ("pay" to Waiting(chip, ask?.code ?: "two columns?", since = ThreadListSamples.NOW_MS - 120_000, answer = ask, unreadable = unreadable, kind = kind))
    return threadsPanelState(threads, ThreadListSamples.NOW_MS, selectedId = "pay", waiting = waiting, doing = ThreadListSamples.frame3Doing)
  }

  private fun command(code: String, revision: Int = 1) = j3.ui.details.NeedsYou("t1-c1", "Run", code, "", "2m", allowId = "allow", denyId = "deny", revision = revision)

  private fun androidx.compose.ui.test.ComposeUiTest.answering(state: () -> ThreadsPanelState, width: Int = 316, base: Int = 13) {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light, base = base)) {
        Box(Modifier.size(width.dp, 900.dp)) { ThreadsPanel(state(), answerActions) }
      }
    }
  }

  private fun androidx.compose.ui.test.ComposeUiTest.has(words: String) = onAllNodesWithText(words, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
  private fun androidx.compose.ui.test.ComposeUiTest.button(words: String) =
    onNode(androidx.compose.ui.test.hasContentDescription(words) and androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button))
  private fun androidx.compose.ui.test.ComposeUiTest.hasButton(words: String) =
    onAllNodes(androidx.compose.ui.test.hasContentDescription(words) and androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button))
      .fetchSemanticsNodes().isNotEmpty()

  @Test
  fun `Approve once sends the allow choice and the drawn revision, and a second press does nothing`() = runComposeUiTest {
    answering({ asking(command("npm install @pay/sdk@3.2.0", revision = 4)) })
    assertTrue(has("npm install @pay/sdk@3.2.0"))
    button("Approve once").performClick()
    waitForIdle()
    button("Approve once").performClick()
    button("Deny").performClick()
    waitForIdle()
    assertEquals(listOf("pay t1-c1 allow 4"), answers)
  }

  @Test
  fun `Deny sends the refusal`() = runComposeUiTest {
    answering({ asking(command("npm install @pay/sdk@3.2.0")) })
    button("Deny").performClick()
    waitForIdle()
    assertEquals(listOf("pay t1-c1 deny 1"), answers)
  }

  @Test
  fun `the same key with a new revision has live buttons again and the new words`() = runComposeUiTest {
    var ask by androidx.compose.runtime.mutableStateOf(command("npm install @pay/sdk@3.2.0", revision = 1))
    answering({ asking(ask) })
    button("Approve once").performClick()
    waitForIdle()
    ask = command("npm ci", revision = 2)
    waitForIdle()
    assertTrue(has("npm ci"))
    button("Approve once").performClick()
    waitForIdle()
    assertEquals(listOf("pay t1-c1 allow 1", "pay t1-c1 allow 2"), answers)
  }

  /** A command of 60 characters: whole in three lines at 316 and base 13, not at 200 and base 18. */
  private val long = "npm install @pay/sdk@3.2.0 @pay/react@3.2.0 && npm run build"

  @Test
  fun `a long command at 200 dp and base 18 overflows three lines - no buttons, Open the thread to answer`() = runComposeUiTest {
    assertEquals(60, long.length)
    answering({ asking(command(long)) }, width = 200, base = 18)
    assertEquals(false, hasButton("Approve once"))
    assertTrue(has("Open the thread to answer"))
  }

  @Test
  fun `the same command at 316 and base 13 fits and has buttons`() = runComposeUiTest {
    answering({ asking(command(long)) })
    assertTrue(hasButton("Approve once"))
    assertTrue(hasButton("Deny"))
    assertEquals(false, has("Open the thread to answer"))
    assertTrue(onNodeWithContentDescription("Approve once").fetchSemanticsNode().config.contains(SemanticsProperties.Role))
  }

  @Test
  fun `an edit, a delete and a read request show their words and path with buttons`() {
    for ((kind, lead) in listOf("edit" to "Edit the totals to round per order", "delete" to "Delete the old cart", "read" to "Read the settings")) runComposeUiTest {
      answering({ asking(j3.ui.details.NeedsYou("t1-c1", lead, "src/cart/totals.go", "", "2m", allowId = "allow", denyId = "deny", revision = 1), kind = kind) })
      assertTrue(has(lead), kind)
      assertTrue(has("src/cart/totals.go"), kind)
      assertTrue(hasButton("Approve once"), kind)
    }
  }

  @Test
  fun `a file request whose path does not fit gets none`() = runComposeUiTest {
    val path = "src/" + "very-long-folder-name/".repeat(8) + "totals.go"
    answering({ asking(j3.ui.details.NeedsYou("t1-c1", "Edit the totals", path, "", "2m", allowId = "allow", denyId = "deny", revision = 1), kind = "edit") }, width = 240)
    assertEquals(false, hasButton("Approve once"))
    assertTrue(has("Open the thread to answer"))
  }

  @Test
  fun `no buttons for a plan, a question, a move or an unreadable transcript`() {
    val cases = listOf<() -> ThreadsPanelState>(
      { asking(null, chip = "Plan") },
      { asking(null, chip = "Question", question = true) },
      { asking(j3.ui.details.NeedsYou("t1-c1", "Move the file", "a.go", "", "2m", allowId = null, denyId = null, revision = 1), kind = "move") },
      { asking(null, unreadable = true) },
    )
    for ((at, state) in cases.withIndex()) runComposeUiTest {
      answering(state)
      assertEquals(false, hasButton("Approve once"), "case $at")
      assertEquals(false, hasButton("Deny"), "case $at")
      if (at == 3) assertTrue(has("Open the thread to see the request")) else assertTrue(has("Open the thread to answer"), "case $at")
    }
  }

  @Test
  fun `the buttons follow the row in Tab order and have no key of their own`() = runComposeUiTest {
    answering({ asking(command("npm install @pay/sdk@3.2.0")) })
    onNodeWithTag(THREAD_LIST).requestFocus()
    // The focus on the approval's row (Pinned head, Improvements, Needs you head, then the row).
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.MoveHome); repeat(3) { pressKey(Key.DirectionDown) } }
    waitForIdle()
    var reached = false
    repeat(6) {
      if (!reached) {
        onRoot().performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        reached = button("Approve once").fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false }
      }
    }
    assertTrue(reached, "Tab reaches Approve once after the row")
    // No key of its own: the letters the list jumps by do not press it.
    onRoot().performKeyInput { pressKey(Key.A); pressKey(Key.D) }
    waitForIdle()
    assertEquals(emptyList<String>(), answers)
    onRoot().performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("pay t1-c1 allow 1"), answers)
  }

  @Test
  fun `Codex on 1a7021f - a selected approval keeps Pin and More beside its answer, and Tab reaches them`() = runComposeUiTest {
    answering({ asking(command("npm install @pay/sdk@3.2.0")) })
    onNodeWithTag(THREAD_LIST).requestFocus()
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.MoveHome); repeat(3) { pressKey(Key.DirectionDown) } }
    waitForIdle()
    assertTrue(hasButton("Approve once"))
    assertTrue(hasButton("More actions"), "the row's own buttons stay")
    // Tab goes from the row to its own buttons, then to the answer.
    val reached = ArrayList<String>()
    repeat(4) {
      onRoot().performKeyInput { pressKey(Key.Tab) }
      waitForIdle()
      reached += onAllNodes(androidx.compose.ui.test.isFocused()).fetchSemanticsNodes().flatMap { it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } }
    }
    assertEquals(listOf("Pin", "More actions", "Approve once", "Deny"), reached)
  }

  @Test
  fun `Codex on 1a7021f - Tab from a selected plan goes to its buttons, not into nothing`() = runComposeUiTest {
    answering({ asking(null, chip = "Plan") })
    onNodeWithTag(THREAD_LIST).requestFocus()
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.MoveHome); repeat(3) { pressKey(Key.DirectionDown) } }
    waitForIdle()
    onRoot().performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    button("Pin").assert(androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
  }

  /** The bounds of the empty page's two buttons, `Add project` and `Start without a project`, in a panel of [width]. */
  private fun emptyButtons(width: Int): Triple<androidx.compose.ui.geometry.Rect, androidx.compose.ui.geometry.Rect, Float> {
    var found: Triple<androidx.compose.ui.geometry.Rect, androidx.compose.ui.geometry.Rect, Float>? = null
    runComposeUiTest {
      page(state = ThreadsPanelState(emptyList(), archivedLink = "Archived · 2"), width = width)
      val add = onNodeWithContentDescription("Add project").fetchSemanticsNode().boundsInRoot
      val without = onNodeWithContentDescription("Start without a project").fetchSemanticsNode().boundsInRoot
      found = Triple(add, without, density.density)
    }
    return found!!
  }

  /** Side by side: one top, `Start without a project` after `Add project`, [gap] px between them. */
  private fun sideBySide(add: androidx.compose.ui.geometry.Rect, without: androidx.compose.ui.geometry.Rect, gap: Int) =
    kotlin.math.abs(add.top - without.top) < 1f && kotlin.math.abs(without.left - add.right - gap) < 1f

  /** One under the other: `Start without a project` under `Add project`, [gap] px between them. */
  private fun underEachOther(add: androidx.compose.ui.geometry.Rect, without: androidx.compose.ui.geometry.Rect, gap: Int) =
    kotlin.math.abs(without.top - add.bottom - gap) < 1f

  @Test
  fun `the empty page has its two buttons side by side where both fit, else one under the other, as A8 draws them`() {
    // The buttons are as wide as their words in the font of the machine: the panel's width where both fit is
    // reckoned from them. In a panel of 1000 each button has its whole width. The page has `s4` at each side, the
    // buttons `s2` between them. The layout rounds the panel, each side and the gap to whole px.
    val (wide, wideWithout, scale) = emptyButtons(1000)
    fun px(dp: Int) = with(androidx.compose.ui.unit.Density(scale)) { dp.dp.roundToPx() }
    val gap = px(j3.ui.kit.KitSpace.s2)
    assertTrue(sideBySide(wide, wideWithout, gap), "at 1000: $wide $wideWithout")
    val both = kotlin.math.ceil(wide.width).toInt() + gap + kotlin.math.ceil(wideWithout.width).toInt()
    fun fits(panel: Int) = both <= px(panel) - 2 * px(j3.ui.kit.KitSpace.s4)
    val (at316, without316) = emptyButtons(316)
    assertTrue(if (fits(316)) sideBySide(at316, without316, gap) else underEachOther(at316, without316, gap), "at 316, fits ${fits(316)}: $at316 $without316")
    // The least panel where both fit, and one less.
    val least = (1..1000).first { fits(it) }
    val (addAt, withoutAt) = emptyButtons(least)
    assertTrue(sideBySide(addAt, withoutAt, gap), "at $least: $addAt $withoutAt")
    val (addUnder, withoutUnder) = emptyButtons(least - 1)
    assertTrue(underEachOther(addUnder, withoutUnder, gap), "at ${least - 1}: $addUnder $withoutUnder")
  }

  @Test
  fun `an archived row says archived and its age, as A2 does`() = runComposeUiTest {
    archive()
    assertTrue(has("shop · archived 3d"))
    assertEquals(false, has("3d ago"))
  }

  // --- Task 16: the buttons under the pointer and the focus, and the card ------------------------------------------

  private fun saidFirst(title: String) = androidx.compose.ui.test.SemanticsMatcher("the row of $title") { node ->
    node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.any { it.startsWith("$title, ") }
  }
  private fun androidx.compose.ui.test.ComposeUiTest.rowOf(title: String) = onNode(saidFirst(title))
  private fun androidx.compose.ui.test.ComposeUiTest.hover(title: String) {
    rowOf(title).performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(width * 0.4f, 4f)) }
    waitForIdle()
  }
  private fun androidx.compose.ui.test.ComposeUiTest.buttons(words: String) =
    onAllNodes(androidx.compose.ui.test.hasContentDescription(words) and androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button))
      .fetchSemanticsNodes()

  @Test
  fun `a done row shows Settle, Pin and More on line 1 under the pointer and with the focus inside`() = runComposeUiTest {
    panel()
    assertEquals(0, buttons("Settle — moves to Settled").size)
    hover("Update button in Settings › Agents")
    val row = rowOf("Update button in Settings › Agents").fetchSemanticsNode().boundsInRoot
    for (words in listOf("Settle — moves to Settled", "Pin", "More actions")) {
      val shown = buttons(words).map { it.boundsInRoot }.filter { it.center.y in row.top..row.bottom }
      assertEquals(1, shown.size, words)
      assertTrue(shown.single().center.y < row.center.y, "$words stands on line 1")
    }
    // The pointer leaves; the focus comes to the row from the keyboard: the same buttons.
    onRoot().performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(1f, 899f)) }
    waitForIdle()
    assertEquals(0, buttons("Settle — moves to Settled").size)
    onNodeWithTag(THREAD_LIST).requestFocus()
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.U) }
    waitForIdle()
    assertEquals(1, buttons("Settle — moves to Settled").size)
  }

  @Test
  fun `a live row shows them on line 2 and keeps its word`() = runComposeUiTest {
    panel()
    hover("Fix the flaky terminal test")
    val row = rowOf("Fix the flaky terminal test").fetchSemanticsNode().boundsInRoot
    val settle = buttons("Settle — moves to Settled").single().boundsInRoot
    assertTrue(settle.center.y > row.center.y, "on line 2: $settle in $row")
    assertTrue(has("Failed"))
  }

  @Test
  fun `a settled row shows Reopen and More`() = runComposeUiTest {
    panel(ThreadListSamples.moreState())
    val list = onNode(androidx.compose.ui.test.hasScrollToIndexAction())
    list.performScrollToNode(androidx.compose.ui.test.hasContentDescription("Settled", substring = true))
    onNodeWithContentDescription("Settled", substring = true).performClick()
    waitForIdle()
    val title = "Move the docs to the new site"
    list.performScrollToNode(saidFirst(title))
    hover(title)
    assertEquals(1, buttons("Reopen thread").size)
    assertTrue(buttons("More actions").isNotEmpty())
    assertEquals(0, buttons("Settle — moves to Settled").size)
    onNode(androidx.compose.ui.test.hasContentDescription("Reopen thread")).performClick()
    waitForIdle()
    assertEquals(listOf("settle old false"), asked)
  }

  /** A starter, Release 0.2.0, and three threads it started: read, unread and working. And one whose starter is gone. */
  private fun starters(): ThreadsPanelState {
    val now = ThreadListSamples.NOW_MS
    val starter = ThreadListSamples.frame3.first { it.id == "rel" }
    fun started(id: String, title: String, change: (j3.threads.J3Thread) -> j3.threads.J3Thread) = change(
      j3.threads.J3Thread(id, title, "/work/j3", "claude", null, j3.threads.ThreadState.IDLE, "s-$id", 0, 0, startedBy = j3.threads.StartedBy("rel", "Release 0.2.0")),
    )
    val threads = listOf(
      starter,
      started("rd", "Check the read notes") { it.copy(finishedAt = now - 60_000, outcome = j3.threads.TurnOutcome.DONE, readAt = now) },
      started("un", "Note the unread change") { it.copy(finishedAt = now - 60_000, outcome = j3.threads.TurnOutcome.DONE, readAt = 0) },
      started("lv", "Keep the live index") { it.copy(state = j3.threads.ThreadState.WORKING, turnStartedAt = now - 60_000) },
      started("gn", "Go over the old plan") { it.copy(finishedAt = now - 60_000, outcome = j3.threads.TurnOutcome.DONE, readAt = 0, startedBy = j3.threads.StartedBy("nothere", "Old planning thread")) },
    )
    return j3.ui.threadsPanelState(threads, now)
  }

  @Test
  fun `a read row, an unread row and a live row with a starter each reach Open starter by pointer and by Tab`() = runComposeUiTest {
    panel(starters())
    for ((title, letter) in listOf("Check the read notes" to Key.C, "Note the unread change" to Key.N, "Keep the live index" to Key.K)) {
      hover(title)
      val row = rowOf(title).fetchSemanticsNode().boundsInRoot
      assertEquals(1, buttons("Open Release 0.2.0").count { it.boundsInRoot.center.y in row.top..row.bottom }, "pointer: $title")
      onRoot().performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(1f, 899f)) }
      waitForIdle()
      // The keyboard: the list's focus on the row, then Tab through its buttons.
      onNodeWithTag(THREAD_LIST).requestFocus()
      onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(letter) }
      waitForIdle()
      var reached = false
      repeat(4) {
        if (!reached) {
          onRoot().performKeyInput { pressKey(Key.Tab) }
          waitForIdle()
          reached = onAllNodes(androidx.compose.ui.test.isFocused()).fetchSemanticsNodes()
            .any { it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.contains("Open Release 0.2.0") }
        }
      }
      assertTrue(reached, "Tab: $title")
      onRoot().performKeyInput { pressKey(Key.Enter) }
      waitForIdle()
      assertEquals("rel", opened.lastOrNull(), title)
    }
  }

  @Test
  fun `a gone starter has no button`() = runComposeUiTest {
    panel(starters())
    hover("Go over the old plan")
    assertEquals(0, buttons("Open Old planning thread").size)
    assertTrue(has("Old planning thread"))
  }

  @Test
  fun `each button is a custom action`() = runComposeUiTest {
    panel()
    val node = rowOf("Update button in Settings › Agents").fetchSemanticsNode()
    val custom = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.let {
      node.config.getOrElse(androidx.compose.ui.semantics.SemanticsActions.CustomActions) { emptyList() }
    }
    assertEquals(listOf("Settle — moves to Settled", "Pin", "More actions"), custom.map { it.label })
    runOnIdle { custom.first { it.label == "Settle — moves to Settled" }.action() }
    runOnIdle { custom.first { it.label == "Pin" }.action() }
    assertEquals(listOf("settle upd true", "pin upd true"), asked)
  }

  private fun androidx.compose.ui.test.ComposeUiTest.showCard(title: String) {
    mainClock.autoAdvance = false
    hover(title)
    mainClock.advanceTimeBy(j3.ui.kit.TOOLTIP_DELAY_MS + 200L)
    waitForIdle()
  }

  @Test
  fun `the card's frame is radius-popup with 8 and 12 inside and stands 32 in`() = runComposeUiTest {
    panel()
    mainClock.autoAdvance = false
    hover("Audit image sizes on product pages")
    mainClock.advanceTimeBy(j3.ui.kit.TOOLTIP_DELAY_MS / 2L)
    waitForIdle()
    assertEquals(0, onAllNodesWithTag(j3.ui.kit.THREAD_ROW_CARD, useUnmergedTree = true).fetchSemanticsNodes().size, "not before the delay")
    mainClock.advanceTimeBy(j3.ui.kit.TOOLTIP_DELAY_MS.toLong())
    waitForIdle()
    val px = density.density
    val row = rowOf("Audit image sizes on product pages").fetchSemanticsNode().boundsInWindow
    val card = onNodeWithTag(j3.ui.kit.THREAD_ROW_CARD, useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
    assertEquals(row.left + 32 * px, card.left, 1f, "32 in: $row $card")
    assertEquals(row.bottom + 4 * px, card.top, 1f, "s1 under the row: $row $card")
    assertEquals(row.right - 8 * px, card.right, 1f, "8 from the row's right: $row $card")
    val first = onAllNodesWithTag(j3.ui.kit.THREAD_ROW_CARD_LINE, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInWindow
    assertEquals(card.left + 12 * px, first.left, 1f, "s3 inside: $card $first")
    assertEquals(card.top + 8 * px, first.top, 1f, "s2 inside: $card $first")
    assertTrue(first.height >= 20 * px - 0.5f, "a line is 20 high at least: $first")
  }

  @Test
  fun `the card shows only the lines that apply and takes no press`() = runComposeUiTest {
    panel()
    showCard("Audit image sizes on product pages")
    val lines = onAllNodesWithTag(j3.ui.kit.THREAD_ROW_CARD_LINE, useUnmergedTree = true).fetchSemanticsNodes()
    val said = lines.map { line -> line.children.flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() } }.joinToString("") { it.text } }
    assertEquals(listOf("Claude Code · Opus 5.5", "c/audit-images · own worktree", "Checked by Codex", "Talked to Cart totals with tax"), said)
    // The pointer goes down onto the card: the card goes, and the press is the row's under it.
    val card = onNodeWithTag(j3.ui.kit.THREAD_ROW_CARD, useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
    val at = androidx.compose.ui.geometry.Offset(card.left + 20, card.bottom - 6)
    onAllNodes(androidx.compose.ui.test.isRoot())[0].performMouseInput { moveTo(at) }
    mainClock.advanceTimeBy(100)
    waitForIdle()
    assertEquals(0, onAllNodesWithTag(j3.ui.kit.THREAD_ROW_CARD, useUnmergedTree = true).fetchSemanticsNodes().size, "the card goes")
    onAllNodes(androidx.compose.ui.test.isRoot())[0].performMouseInput { click(at) }
    mainClock.advanceTimeBy(100)
    waitForIdle()
    assertTrue(opened.isNotEmpty() || openedAt.isNotEmpty(), "the row under the card took the press")
    // A row with less to say has fewer lines.
    onAllNodes(androidx.compose.ui.test.isRoot())[0].performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(1f, 899f)) }
    mainClock.advanceTimeBy(100)
    showCard("Cart totals with tax")
    val tax = onAllNodesWithTag(j3.ui.kit.THREAD_ROW_CARD_LINE, useUnmergedTree = true).fetchSemanticsNodes()
    val row = ThreadListSamples.frame3State().groups.flatMap { it.rows }.first { it.threadId == "tax" }
    assertEquals(tipLines(row).size, tax.size)
  }

  @Test
  fun `the row says its card's lines`() = runComposeUiTest {
    panel()
    val said = rowOf("Audit image sizes on product pages").fetchSemanticsNode().config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString()
    for (line in listOf("Claude Code · Opus 5.5", "c/audit-images · own worktree", "Checked by Codex", "Talked to Cart totals with tax")) assertTrue(line in said, "$line in $said")
  }

  // --- Task 17: the hold and the keys ------------------------------------------------------------------------------

  private val shownLists = ArrayList<List<String>>()
  private val holdActions = ThreadsPanelActions(
    open = { opened += it }, menu = { menus += it }, shown = { shownLists += it },
    answer = { id, key, choice, revision -> asked += "$id $key $choice $revision" },
  )

  private fun holdThread(id: String, title: String, state: j3.threads.ThreadState) = j3.threads.J3Thread(
    id, title, "/work/j3", "claude", null, state, "s-$id", 0, 0, turnStartedAt = ThreadListSamples.NOW_MS - 60_000,
  )
  private val alpha = holdThread("a", "Alpha work", j3.threads.ThreadState.WORKING)
  private val beta = holdThread("b", "Beta work", j3.threads.ThreadState.WORKING)
  private val gamma = holdThread("c", "Gamma work", j3.threads.ThreadState.WORKING)
  private fun holdState(threads: List<j3.threads.J3Thread>, waiting: Map<String, Waiting> = emptyMap(), selected: String? = null) =
    j3.ui.threadsPanelState(threads, ThreadListSamples.NOW_MS, selectedId = selected, waiting = waiting)

  private fun androidx.compose.ui.test.ComposeUiTest.holding(state: () -> ThreadsPanelState, menuFor: () -> String? = { null }) {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Box(Modifier.size(316.dp, 900.dp)) { ThreadsPanel(state(), holdActions, menuFor = menuFor()) }
      }
    }
  }
  private fun androidx.compose.ui.test.ComposeUiTest.away() {
    onAllNodes(androidx.compose.ui.test.isRoot())[0].performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(1f, 899f)) }
    waitForIdle()
  }
  private val asks = Waiting("Question", "which port?", since = ThreadListSamples.NOW_MS - 30_000)

  @Test
  fun `the approval buttons stay in place when the pointer enters and leaves`() = runComposeUiTest {
    answering({ asking(command("npm install @pay/sdk@3.2.0")) }, width = 240)
    fun bounds() = button("Approve once").fetchSemanticsNode().boundsInRoot
    val before = bounds()
    hover("Move checkout to the new payments API")
    assertTrue(hasButton("Pin"))
    assertEquals(before, bounds())
    away()
    assertEquals(before, bounds())
  }

  @Test
  fun `hovering a live row leaves it and the next row in place`() = runComposeUiTest {
    holding({ holdState(listOf(alpha, beta, gamma)) })
    fun bounds() = listOf("Beta work", "Gamma work").map { rowOf(it).fetchSemanticsNode().boundsInRoot }
    val before = bounds()
    hover("Beta work")
    assertEquals(1, buttons("Pin").size)
    assertEquals(before, bounds())
    away()
    assertEquals(before, bounds())
  }

  @Test
  fun `a pointer click does not keep Pin over the project when the pointer leaves`() = runComposeUiTest {
    holding({ holdState(listOf(beta), selected = "b") })
    hover("Beta work")
    assertEquals(1, buttons("Pin").size)
    rowOf("Beta work").performMouseInput { click() }
    away()
    assertEquals(0, buttons("Pin").size)
    assertTrue(has("j3"))
    onNodeWithTag(THREAD_LIST).requestFocus()
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.B) }
    waitForIdle()
    assertEquals(1, buttons("Pin").size)
  }

  @Test
  fun `a row under the pointer that starts to wait changes its word and stays until the pointer leaves`() = runComposeUiTest {
    var threads by androidx.compose.runtime.mutableStateOf(listOf(alpha, beta, gamma))
    var waiting by androidx.compose.runtime.mutableStateOf(emptyMap<String, Waiting>())
    holding({ holdState(threads, waiting) })
    hover("Beta work")
    val before = rowOf("Beta work").fetchSemanticsNode().boundsInRoot
    threads = listOf(alpha, beta.copy(state = j3.threads.ThreadState.WAITING, question = true), gamma)
    waiting = mapOf("b" to asks)
    waitForIdle()
    assertTrue(has("Question"), "its word changes at once")
    assertEquals(before, rowOf("Beta work").fetchSemanticsNode().boundsInRoot, "it does not move under the pointer")
    assertEquals(listOf("a", "b", "c"), shownLists.last(), "Next and Previous go by the order drawn")
    away()
    assertEquals(listOf("b", "a", "c"), shownLists.last(), "it goes to Needs you when the pointer leaves")
  }

  @Test
  fun `a row stays while its menu is open and moves when it closes`() = runComposeUiTest {
    var threads by androidx.compose.runtime.mutableStateOf(listOf(alpha, beta, gamma))
    var waiting by androidx.compose.runtime.mutableStateOf(emptyMap<String, Waiting>())
    var menuFor by androidx.compose.runtime.mutableStateOf<String?>("b")
    holding({ holdState(threads, waiting) }, { menuFor })
    waitForIdle()
    threads = listOf(alpha, beta.copy(state = j3.threads.ThreadState.WAITING, question = true), gamma)
    waiting = mapOf("b" to asks)
    waitForIdle()
    assertEquals(listOf("a", "b", "c"), shownLists.last())
    menuFor = null
    waitForIdle()
    assertEquals(listOf("b", "a", "c"), shownLists.last())
  }

  @Test
  fun `after Approve once the row says Working and moves when the pointer leaves`() = runComposeUiTest {
    val ask = Waiting("Approval", "npm ci", since = ThreadListSamples.NOW_MS - 30_000, kind = "execute", command = "npm ci",
      answer = j3.ui.details.NeedsYou("p1", "Run", "npm ci", "", "1m", allowId = "allow", denyId = "deny", revision = 2))
    var threads by androidx.compose.runtime.mutableStateOf(listOf(alpha, beta.copy(state = j3.threads.ThreadState.WAITING), gamma))
    var waiting by androidx.compose.runtime.mutableStateOf(mapOf("b" to ask))
    holding({ holdState(threads, waiting, selected = "b") })
    waitForIdle()
    assertEquals(listOf("b", "a", "c"), shownLists.last())
    onNode(androidx.compose.ui.test.hasContentDescription("Approve once") and androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button))
      .performMouseInput { moveTo(center); press(MouseButton.Primary); release(MouseButton.Primary) }
    waitForIdle()
    assertEquals(listOf("b p1 allow 2"), asked)
    // The agent goes on: the thread works again.
    threads = listOf(alpha, beta, gamma)
    waiting = emptyMap()
    waitForIdle()
    assertTrue(onAllNodesWithText("Working", useUnmergedTree = true).fetchSemanticsNodes().size >= 4, "the row says Working")
    assertEquals(listOf("b", "a", "c"), shownLists.last(), "it stays under the pointer")
    away()
    assertEquals(listOf("a", "b", "c"), shownLists.last(), "and goes to Working when the pointer leaves")
  }

  @Test
  fun `the focus stays on its thread when a row above it moves away`() = runComposeUiTest {
    var threads by androidx.compose.runtime.mutableStateOf(listOf(alpha, beta, gamma))
    holding({ holdState(threads) })
    onNodeWithTag(THREAD_LIST).requestFocus()
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.G) }
    waitForIdle()
    threads = listOf(beta, gamma)
    waitForIdle()
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("c"), opened)
  }

  @Test
  fun `Shift+F10 and the menu key open the row's menu and the focus comes back`() = runComposeUiTest {
    holding({ holdState(listOf(alpha, beta, gamma)) })
    onNodeWithTag(THREAD_LIST).requestFocus()
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.B) }
    waitForIdle()
    onNodeWithTag(THREAD_LIST).performKeyInput { keyDown(Key.ShiftLeft); pressKey(Key.F10); keyUp(Key.ShiftLeft) }
    waitForIdle()
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.Menu) }
    waitForIdle()
    assertEquals(listOf("b", "b"), menus)
    onNodeWithTag(THREAD_LIST).assertIsFocused()
    onNodeWithTag(THREAD_LIST).performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("b"), opened)
  }

  @Test
  fun `Next and Previous follow the drawn order`() = runComposeUiTest {
    var threads by androidx.compose.runtime.mutableStateOf(listOf(alpha, beta, gamma))
    var waiting by androidx.compose.runtime.mutableStateOf(emptyMap<String, Waiting>())
    holding({ holdState(threads, waiting) })
    hover("Gamma work")
    threads = listOf(alpha, beta, gamma.copy(state = j3.threads.ThreadState.WAITING, question = true))
    waiting = mapOf("c" to asks)
    waitForIdle()
    // Drawn: Gamma is held in Working, after Alpha and Beta.
    assertEquals(listOf("a", "b", "c"), shownLists.last())
    assertEquals("b", neighbourThread(shownLists.last(), "c", forward = false))
    assertEquals("a", neighbourThread(shownLists.last(), "b", forward = false))
  }

  @Test
  fun `Group and sort has no dot while a filter is on, as ThreadListA A8 draws it, and says the filter in its name`() = runComposeUiTest {
    panel(ThreadsPanelState(emptyList(), filtered = true, archivedLink = "Archived · 14"))
    val accent = kitValues(KitMode.Light).colors.accent
    val pixels = onNodeWithContentDescription(groupAndSortName(true)).captureToImage().toPixelMap()
    var dot = 0
    for (x in 0 until pixels.width) for (y in 0 until pixels.height) {
      val c = pixels[x, y]
      if (kotlin.math.abs(c.red - accent.red) < 0.05f && kotlin.math.abs(c.green - accent.green) < 0.05f && kotlin.math.abs(c.blue - accent.blue) < 0.05f) dot++
    }
    assertEquals(0, dot, "no accent dot")
  }

  @Test
  fun `Codex on 43a2cca - the card never stands over its own row, goes with a scroll and with the row's menu, and wraps long words`() = runComposeUiTest(effectContext = kotlinx.coroutines.test.StandardTestDispatcher()) {
    // Where it stands: under, else over, else under even where it is cut; never on the row.
    fun at(top: Int, bottom: Int, window: Int, height: Int) = j3.ui.kit.CardPlace(32, 4).calculatePosition(
      androidx.compose.ui.unit.IntRect(0, top, 300, bottom), androidx.compose.ui.unit.IntSize(316, window), androidx.compose.ui.unit.LayoutDirection.Ltr,
      androidx.compose.ui.unit.IntSize(260, height),
    ).y
    assertEquals(64, at(20, 60, 400, 100))
    assertEquals(196, at(300, 340, 400, 100))
    assertEquals(64, at(20, 60, 120, 100), "no room either side: under, where it is cut")
    assertEquals(64, at(30, 60, 140, 100), "more room under than over: under")
    assertEquals(16, at(120, 150, 160, 100), "more room over: over, not on the row")
    // A scroll takes it away.
    var menuFor by androidx.compose.runtime.mutableStateOf<String?>(null)
    val long = ThreadListSamples.frame3.map {
      if (it.id == "img") it.copy(talked = listOf(j3.threads.Talked("tax", "Cart totals with tax, rounding per order line and per store, for every country we ship to"))) else it
    }
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Box(Modifier.size(316.dp, 900.dp)) {
          ThreadsPanel(j3.ui.threadsPanelState(long, ThreadListSamples.NOW_MS, waiting = ThreadListSamples.frame3Waiting), actions, menuFor = menuFor)
        }
      }
    }
    fun card() = onAllNodesWithTag(j3.ui.kit.THREAD_ROW_CARD, useUnmergedTree = true).fetchSemanticsNodes().size
    showCard("Audit image sizes on product pages")
    assertEquals(1, card())
    val talk = onAllNodesWithTag(j3.ui.kit.THREAD_ROW_CARD_LINE, useUnmergedTree = true).fetchSemanticsNodes().last().boundsInWindow
    assertTrue(talk.height > 30 * density.density, "long words wrap: $talk")
    rowOf("Audit image sizes on product pages").performMouseInput { scroll(1f) }
    mainClock.advanceTimeBy(100)
    waitForIdle()
    assertEquals(0, card(), "a scroll takes it away")
    // The row's menu takes it away.
    away()
    showCard("Audit image sizes on product pages")
    assertEquals(1, card())
    menuFor = "img"
    mainClock.advanceTimeBy(100)
    waitForIdle()
    assertEquals(0, card(), "its menu takes it away")
  }

  @Test
  fun `Codex on ba504b2 - a row with its menu open keeps its height, and Locate finds a held row where it is drawn`() = runComposeUiTest {
    var threads by androidx.compose.runtime.mutableStateOf(listOf(alpha, beta, gamma))
    var menuFor by androidx.compose.runtime.mutableStateOf<String?>(null)
    var locate by androidx.compose.runtime.mutableStateOf<LocateRequest?>(null)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Box(Modifier.size(316.dp, 900.dp)) { ThreadsPanel(holdState(threads), holdActions, locate = locate, menuFor = menuFor) }
      }
    }
    menuFor = "b"
    waitForIdle()
    val before = rowOf("Beta work").fetchSemanticsNode().boundsInRoot
    // Beta ends and is read while its menu is open: the row stays in Working at its height.
    threads = listOf(alpha, beta.copy(state = j3.threads.ThreadState.IDLE, finishedAt = ThreadListSamples.NOW_MS - 1_000, outcome = j3.threads.TurnOutcome.DONE,
      readAt = ThreadListSamples.NOW_MS), gamma)
    waitForIdle()
    assertEquals(before, rowOf("Beta work").fetchSemanticsNode().boundsInRoot, "its height stays while its menu is open")
    // Settled starts closed; Beta is drawn in Working all the same: Locate opens no section for it.
    threads = listOf(alpha, beta.copy(state = j3.threads.ThreadState.SETTLED, finishedAt = ThreadListSamples.NOW_MS - 1_000, outcome = j3.threads.TurnOutcome.DONE,
      readAt = ThreadListSamples.NOW_MS), gamma)
    waitForIdle()
    locate = LocateRequest("b", 1)
    waitForIdle()
    assertEquals(0, onAllNodes(androidx.compose.ui.test.hasContentDescription("Settled", substring = true) and androidx.compose.ui.test.hasContentDescription("expanded", substring = true))
      .fetchSemanticsNodes().size, "Settled stays closed")
  }

  @Test
  fun `Codex on the whole of 47 - at 200 and base 18 Approve once and Deny both stay whole`() = runComposeUiTest {
    answering({ asking(command("ls")) }, width = 200, base = 18)
    val approve = button("Approve once").fetchSemanticsNode().boundsInRoot
    val deny = button("Deny").fetchSemanticsNode().boundsInRoot
    val px = density.density
    assertTrue(approve.right <= 200 * px + 0.5f && deny.right <= 200 * px + 0.5f, "inside the panel: $approve $deny")
    val text = onAllNodesWithText("Deny", useUnmergedTree = true).fetchSemanticsNodes().single()
    val layouts = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
    text.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    assertEquals("Deny".length, layouts[0].getLineEnd(0, visibleEnd = true), "Deny is whole")
  }

  @Test
  fun `at 200 and base 18 a row whose state word gave way has it on its card`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light, base = 18)) {
        Box(Modifier.size(200.dp, 900.dp)) { ThreadsPanel(ThreadListSamples.frame3State(), actions) }
      }
    }
    showCard("Release 0.2.0")
    val lines = onAllNodesWithTag(j3.ui.kit.THREAD_ROW_CARD_LINE, useUnmergedTree = true).fetchSemanticsNodes()
      .map { line -> line.children.flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() } }.joinToString("") { it.text } }
    assertEquals("Working · 13h 21m", lines.first())
    assertTrue(rowOf("Release 0.2.0").fetchSemanticsNode().config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString().contains("Working"))
  }

  // --- #74: motion ----------------------------------------------------------------------------------------------------

  /** Where the row [title] is drawn, or null while the list has not composed it. */
  private fun androidx.compose.ui.test.ComposeUiTest.topOf(title: String): Float? =
    onAllNodes(androidx.compose.ui.test.hasContentDescription(title, substring = true)).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top

  @Test
  fun `locate scrolls at once under Off, and glides when motion may run`() {
    for (allowed in listOf(false, true)) runComposeUiTest {
      val rig = j3.ui.kit.MotionRig()
      rig.allowed.value = allowed
      val threads = (0 until 60).map { holdThread("t$it", "Work number $it.", j3.threads.ThreadState.IDLE).copy(finishedAt = ThreadListSamples.NOW_MS - 1_000L * it, outcome = j3.threads.TurnOutcome.DONE, readAt = ThreadListSamples.NOW_MS) }
      var locate by androidx.compose.runtime.mutableStateOf<LocateRequest?>(null)
      val state = holdState(threads)
      motionSurface(rig, KitMode.Light) { Box(Modifier.size(316.dp, 900.dp)) { ThreadsPanel(state, holdActions, locate = locate) } }
      motionFrames()
      assertEquals(null, topOf("Work number 40."))
      locate = LocateRequest("t40", 1)
      motionFrames(6)
      val early = topOf("Work number 40.")
      passMs(rig, 3_000)
      val end = topOf("Work number 40.")
      assertTrue(end != null, "it is in sight at the end")
      if (allowed) assertTrue(early != end, "it glides: $early $end") else assertEquals(end, early)
    }
  }

  @Test
  fun `a row that goes to Done settles the rows under it in 150 ms, and at once under Off or in a window behind`() {
    fun ended(thread: j3.threads.J3Thread) = thread.copy(state = j3.threads.ThreadState.IDLE, finishedAt = ThreadListSamples.NOW_MS - 1_000, outcome = j3.threads.TurnOutcome.DONE)
    for (still in listOf<((j3.ui.kit.MotionRig) -> Unit)?>(null, { it.allowed.value = false }, { it.window.focusedState = false }, { it.panel.value = false })) runComposeUiTest {
      val rig = j3.ui.kit.MotionRig()
      still?.invoke(rig)
      var threads by androidx.compose.runtime.mutableStateOf(listOf(alpha, beta, gamma))
      motionSurface(rig, KitMode.Light) { Box(Modifier.size(316.dp, 900.dp)) { ThreadsPanel(androidx.compose.runtime.remember(threads) { holdState(threads) }, holdActions) } }
      passMs(rig, 400)
      motionFrames()
      val order = listOf("Alpha work", "Beta work", "Gamma work").associateWith { topOf(it)!! }
      val first = order.minBy { it.value }.key
      val last = order.maxBy { it.value }.key
      threads = threads.map { if (it.title == first) ended(it) else it }
      motionFrames(3)
      val early = topOf(last)!!
      passMs(rig, 400)
      val end = topOf(last)!!
      assertTrue(end < order.getValue(last), "it moved up")
      if (still == null) assertTrue(early > end && early < order.getValue(last), "on its way: $early $end") else assertEquals(end, early)
    }
  }

  /** A list of three working threads and one that is done, on the test's clock; [test] gets what ends the first and the tops of rows. */
  private fun sorting(folded: Set<String> = emptySet(), test: androidx.compose.ui.test.ComposeUiTest.(rig: j3.ui.kit.MotionRig, end: () -> Unit, sections: androidx.compose.runtime.MutableState<Set<String>>) -> Unit) = runComposeUiTest {
    val rig = j3.ui.kit.MotionRig()
    fun ended(thread: j3.threads.J3Thread, ago: Long) = thread.copy(state = j3.threads.ThreadState.IDLE, finishedAt = ThreadListSamples.NOW_MS - ago, outcome = j3.threads.TurnOutcome.DONE)
    val old = ended(holdThread("d", "Delta work", j3.threads.ThreadState.IDLE), 60_000)
    var threads by androidx.compose.runtime.mutableStateOf(listOf(alpha, beta, gamma, old))
    val sections = androidx.compose.runtime.mutableStateOf(folded)
    motionSurface(rig, KitMode.Light) { Box(Modifier.size(316.dp, 700.dp)) { ThreadsPanel(androidx.compose.runtime.remember(threads) { holdState(threads) }, holdActions, sections = sections) } }
    passMs(rig, 400)
    motionFrames()
    val first = listOf("Alpha work", "Beta work", "Gamma work").minBy { topOf(it)!! }
    test(rig, { threads = threads.map { if (it.title == first) ended(it, 1_000) else it } }, sections)
  }

  /** The working rows that are on show, by their tops. */
  private fun androidx.compose.ui.test.ComposeUiTest.lastWorking(): Float = listOf("Alpha work", "Beta work", "Gamma work").mapNotNull { topOf(it) }.max()

  @Test
  fun `Codex on 1bf47b3b73e7 - a thread that ends into a folded Done settles the rows under it too`() = sorting(folded = setOf(DONE_ID)) { rig, end, _ ->
    val before = lastWorking()
    end()
    motionFrames(3)
    val early = lastWorking()
    passMs(rig, 400)
    assertTrue(lastWorking() < early && early < before, "$before $early ${lastWorking()}")
  }

  @Test
  fun `Codex on 1bf47b3b73e7 - a fold right after a re-sort stands at once`() = sorting { rig, end, sections ->
    end()
    motionFrames(2)
    sections.value = setOf(WORKING_ID)
    motionFrames(2)
    val early = topOf("Delta work")
    passMs(rig, 400)
    assertEquals(topOf("Delta work"), early)
  }

  @Test
  fun `Codex on a15e761697a0 - a settle that a fold cut does not come back with the unfold`() = sorting { rig, end, sections ->
    end()
    motionFrames(2)
    sections.value = setOf(WORKING_ID)
    motionFrames(2)
    sections.value = emptySet()
    motionFrames(2)
    val early = listOf("Alpha work", "Beta work", "Gamma work", "Delta work").map { topOf(it) }
    motionFrames(2)
    org.junit.jupiter.api.Assertions.assertFalse(j3.ui.kit.framesAsked(), "nothing fades or slides")
    passMs(rig, 400)
    assertEquals(listOf("Alpha work", "Beta work", "Gamma work", "Delta work").map { topOf(it) }, early)
  }
}
