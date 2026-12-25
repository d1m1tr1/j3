package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.height
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import j3.ui.ThreadNow
import j3.ui.PrTone
import j3.ui.RowKind
import j3.ui.StarterLink
import j3.ui.SubagentRow
import j3.ui.ThreadRow
import j3.ui.ThreadStatus
import j3.ui.Waiting
import j3.ui.rowSaid
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class KitThreadRowUiTest {
  companion object {
    /** Skia's cleaner thread lives as long as the process: started before the tests, it is no test's leak. */
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  /** Lets a frame that the closed scene left on a Swing timer end before the test does ([awaitSwingTimers]). */
  @org.junit.jupiter.api.AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  private val kid = SubagentRow("k1", "Read the product templates", ThreadStatus.WORKING, "Working", "3m")

  private val rows = listOf(
    ThreadRow("rel", "Release 0.2.0", "", ThreadStatus.WORKING, "13h 21m", kind = RowKind.WORKING, projectLabel = "j3", projectMark = 0, agentId = "claude", agentName = "Claude Code",
      now = ThreadNow.Running("./gradlew :plugins:j3:test --tests 'j3.ui.*' --continue", 0), label = "Blue", children = listOf(kid)),
    ThreadRow("pay", "Move checkout to the new payments API", "", ThreadStatus.APPROVAL, "2m", kind = RowKind.NEEDS_YOU, chip = "Approval", projectLabel = "shop", projectMark = 2,
      agentId = "codex", agentName = "Codex", wait = Waiting("Approval", "npm install", kind = "execute")),
    ThreadRow("upd", "Update button in Settings › Agents", "", ThreadStatus.DONE_UNREAD, "12m", kind = RowKind.DONE, unread = true, projectLabel = "j3", projectMark = 0,
      agentId = "codex", agentName = "Codex", lastSaid = "Added the button and 6 tests", lines = 48 to 6),
    ThreadRow("tax", "Cart totals with tax", "", ThreadStatus.IDLE, "2d", kind = RowKind.DONE, projectLabel = "shop", projectMark = 2, agentId = "claude", agentName = "Claude Code",
      prTone = PrTone.Merged, prNumber = "#41", pull = "#41 merged"),
    ThreadRow("new", "Try the reader layout", "", ThreadStatus.IDLE, "", kind = RowKind.DRAFT, chip = "draft", projectLabel = "No project", agentId = "replay", agentName = "Replay"),
    ThreadRow("sub", "Fix the flaky terminal test", "", ThreadStatus.DONE_UNREAD, "1h", kind = RowKind.DONE, unread = true, projectLabel = "j3", projectMark = 0,
      agentId = "antigravity", agentName = "Antigravity", startedBy = StarterLink("Release 0.2.0", "rel")),
  )

  private fun androidx.compose.ui.test.ComposeUiTest.draw(base: Int, mode: KitMode = KitMode.Light, onStarter: (String) -> Unit = {}) {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(mode, base = base)) {
        Column(Modifier.width(300.dp)) {
          for (row in rows) KitThreadRow(row, Modifier.testTag("row-${row.threadId}"), onStarter = onStarter)
        }
      }
    }
  }

  @Test
  fun workingRowsHaveMoreSpaceThanDoneRows() = runComposeUiTest {
    val working = rows[0].copy(title = "0.1.7 · Running now card", time = "3m", children = emptyList(), label = null,
                              agentId = "codex", agentName = "Codex", now = ThreadNow.Running("mcp.cua_repl.js", 0))
    val next = working.copy(threadId = "next", title = "Continue working to 0.2.0", time = "3h 29m", pinMark = true,
                            now = ThreadNow.Running("for n in 4 5 6 8 11 29 44", 0))
    val done = rows[3].copy(title = "Working to 0.2.0", projectLabel = "j3", projectMark = 0, prTone = null, prNumber = null, pull = null,
                            lastSaid = "The board has 10 issues in 0.1.6.")
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark, base = 13)) {
        Column(Modifier.width(334.dp).height(230.dp).background(Kit.colors.surfaceIsland).testTag("working-list").padding(horizontal = 8.dp),
               verticalArrangement = Arrangement.spacedBy(2.dp)) {
          val shown = RowShown(over = false, ring = false, inside = false)
          SectionLabel("Working", count = 2, chevron = false, inList = shown)
          KitThreadRow(working.copy(selected = true), Modifier.testTag("selected"))
          KitThreadRow(next, Modifier.testTag("running"))
          SectionLabel("Done", count = 1, chevron = false, inList = shown)
          KitThreadRow(done, Modifier.testTag("done"))
          SectionLabel("Settled", count = 10, expanded = false, onToggle = {}, inList = shown)
        }
      }
    }
    fun height(tag: String) = onNodeWithTag(tag).getUnclippedBoundsInRoot().let { it.bottom - it.top }
    assertEquals(48.dp, height("selected"))
    assertEquals(48.dp, height("running"))
    assertEquals(40.dp, height("done"))
    capturePanel("working-list", "working-threads", 334, 230, "chat")
  }

  @Test
  fun `at base 15 and 18 no text's bounds leave its line or its row`() {
    for (base in listOf(13, 15, 18)) runComposeUiTest {
      draw(base)
      val type = kitType(base)
      val slots = rowSlots(type, badgeSide(BadgeSize.Inline, type.badge.line), KitSizes.DOT)
      val density = this.density.density
      // Unclipped: a clip would hide what is cut.
      fun bounds(node: androidx.compose.ui.semantics.SemanticsNode) =
        androidx.compose.ui.geometry.Rect(node.positionInRoot / density, androidx.compose.ui.geometry.Size(node.size.width / density, node.size.height / density))
      fun inside(inner: androidx.compose.ui.geometry.Rect, outer: androidx.compose.ui.geometry.Rect) =
        inner.top >= outer.top - 0.5f && inner.bottom <= outer.bottom + 0.5f && inner.left >= outer.left - 0.5f && inner.right <= outer.right + 0.5f
      for (row in rows) {
        val tag = "row-${row.threadId}"
        val box = bounds(onNodeWithTag(tag).fetchSemanticsNode())
        for ((line, slot) in listOf(THREAD_ROW_LINE1 to slots.line1, THREAD_ROW_LINE2 to slots.line2)) {
          val lines = onAllNodes(hasAnyAncestor(hasTestTag(tag)) and hasTestTag(line), useUnmergedTree = true).fetchSemanticsNodes()
          for (lineNode in lines) {
            val lineBox = bounds(lineNode)
            assertTrue(inside(lineBox, box), "base $base $tag $line $lineBox leaves the row $box")
            assertTrue(lineBox.height >= slot - 0.5f, "base $base $tag $line is ${lineBox.height}, its slot $slot")
            val texts = onAllNodes(hasAnyAncestor(hasTestTag(tag)) and hasAnyAncestor(hasTestTag(line)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
              .fetchSemanticsNodes()
            for (text in texts) {
              val words = text.config[SemanticsProperties.Text].joinToString()
              val b = bounds(text)
              assertTrue(inside(b, lineBox), "base $base $tag '$words' $b leaves its line $lineBox")
              assertTrue(b.height <= slot + 0.5f, "base $base $tag '$words' is ${b.height}, its slot $slot")
              // Its whole line is drawn: the height it was given is not less than its line's.
              val layouts = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
              text.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
              assertTrue(layouts.isNotEmpty() && layouts[0].size.height >= layouts[0].multiParagraph.height - 0.5f, "base $base $tag '$words' is cut at its top or bottom")
            }
          }
        }
        assertTrue(onAllNodes(hasAnyAncestor(hasTestTag(tag)) and hasTestTag(THREAD_ROW_LINE1), useUnmergedTree = true).fetchSemanticsNodes().size == 1, "$tag has line 1")
      }
    }
  }

  @Test
  fun `in a list, Tab from the list goes to the buttons of the focused row`() = runComposeUiTest {
    val listState = KitListState()
    var pressed = 0
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column(Modifier.width(300.dp)) {
          androidx.compose.foundation.layout.Box(Modifier.testTag("before").focusable())
          KitList(2, listState, Modifier.height(200.dp).testTag("list"), label = { rows[it].title }, key = { rows[it].threadId }) { index, shown ->
            KitThreadRow(rows[index], inList = shown, buttons = { IconButton(WARNING_ICON, "Pin", onClick = { pressed++ }, size = IconButtonSize.Row, modifier = Modifier.testTag("pin$index")) })
          }
        }
      }
    }
    onNodeWithTag("before").requestFocus()
    onNodeWithTag("before").performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithTag("list").assertIsFocused()
    onNodeWithTag("list").performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithTag("pin0").assertIsFocused()
  }

  @Test
  fun `a row says rowSaid`() = runComposeUiTest {
    draw(13)
    for (row in rows) onNodeWithTag("row-${row.threadId}").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(rowSaid(row))))
  }

  @Test
  fun `the chevron says Show subagents and Hide subagents and toggles`() = runComposeUiTest {
    var open by mutableStateOf(true)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column(Modifier.width(300.dp)) {
          KitThreadRow(rows[0], kidsOpen = open, onToggleKids = { open = !open })
          if (open) KitThreadChild(kid, onOpen = {})
        }
      }
    }
    onNodeWithContentDescription("Hide subagents").performClick()
    waitForIdle()
    assertEquals(false, open)
    onNodeWithContentDescription("Show subagents").performClick()
    waitForIdle()
    assertEquals(true, open)
  }

  @Test
  fun `the starter link opens the starter`() = runComposeUiTest {
    val opened = ArrayList<String>()
    draw(13, onStarter = { opened += it })
    // The starter's title is the link on line 2 of the started row; the starter's own row says it too.
    onAllNodesWithText("Release 0.2.0", useUnmergedTree = true).fetchSemanticsNodes().size.let { assertEquals(2, it) }
    onNodeWithTag(STARTER_LINK, useUnmergedTree = true).performClick()
    waitForIdle()
    assertEquals(listOf("rel"), opened)
  }

  @Test
  fun `a narrow child keeps its name and clock and still announces its state`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark, base = 18)) {
        Column(Modifier.width((200 - 2 * KitSpace.s2).dp)) {
          KitThreadChild(kid, onOpen = {}, modifier = Modifier.testTag("kid"))
        }
      }
    }
    onNodeWithTag("kid").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription,
                                                          listOf("Read the product templates, Working, 3m")))
    assertTrue(drawn(kid.task) > 0)
    assertEquals(kid.time.length, drawn(kid.time))
  }

  @Test
  fun `a subagent row says its task, its word and its time, and opens its line`() = runComposeUiTest {
    var opened = 0
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        KitThreadChild(kid, onOpen = { opened++ }, modifier = Modifier.testTag("kid"))
      }
    }
    onNodeWithTag("kid").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Read the product templates, Working, 3m")))
    onNodeWithTag("kid").performClick()
    waitForIdle()
    assertEquals(1, opened)
  }

  @Test
  fun `a selected row that is not under the pointer keeps its time and shows no buttons, as frame 3 draws it`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        KitThreadRow(rows[0].copy(selected = true), buttons = { IconButton(WARNING_ICON, "Pin", onClick = {}, size = IconButtonSize.Row, modifier = Modifier.testTag("pin")) })
      }
    }
    onNodeWithTag("pin").assertDoesNotExist()
    onAllNodesWithText("13h 21m", useUnmergedTree = true).fetchSemanticsNodes().let { assertEquals(1, it.size) }
  }

  @Test
  fun `under 280 wide Reply done goes and Background · 2 stays`() {
    val live = ThreadRow("rel", "Release 0.1.7", "", ThreadStatus.WORKING, "22m", kind = RowKind.WORKING, projectLabel = "j3", projectMark = 0,
      agentId = "claude", agentName = "Claude Code", liveWork = 2, replyDone = true)
    for ((panel, words) in listOf(320 to "Reply done · Background · 2", 232 to "Background · 2")) runComposeUiTest {
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
          Column(Modifier.width((panel - 2 * KitSpace.s2).dp)) { KitThreadRow(live) }
        }
      }
      onNodeWithText(words, useUnmergedTree = true).assertExists()
      if (panel < ROW_REPLY_WORDS_MIN) onAllNodesWithText("Reply done", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }
  }

  @Test
  // At 200 the board's font keeps "R…" beside the word (ThreadListA.png A1, checked in the pictures); the tests' font,
  // not Inter, is wider, and there the word gives way (the user, 2026-12-16). 240 keeps it in both.
  fun `in a panel of 240 a working row keeps its word and its time whole`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        // The panel less the list's padding.
        Column(Modifier.width((240 - 2 * KitSpace.s2).dp)) { KitThreadRow(rows[0], Modifier.testTag("row")) }
      }
    }
    fun visible(words: String): Int {
      val node = onAllNodesWithText(words, useUnmergedTree = true).fetchSemanticsNodes().single()
      val layouts = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
      node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
      val layout = layouts[0]
      return layout.getLineEnd(0, visibleEnd = true)
    }
    // The start of the title is checked in the pictures of `thread-list-a`: it depends on the font, and the tests have no Inter.
    assertEquals("Working".length, visible("Working"))
    assertEquals("13h 21m".length, visible("13h 21m"))
  }

  @Test
  fun `line 2 starts under the title, in a wide panel and a narrow one`() {
    for (panel in listOf(316, 200)) runComposeUiTest {
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
          Column(Modifier.width((panel - 2 * KitSpace.s2).dp)) { KitThreadRow(rows[2]) }
        }
      }
      fun left(words: String) = onAllNodesWithText(words, useUnmergedTree = true).fetchSemanticsNodes().single().positionInRoot.x
      assertEquals(left("Update button in Settings › Agents"), left("Added the button and 6 tests"), 0.5f, "panel $panel")
    }
  }

  @Test
  fun `line 1 keeps the board's gap of s2 at a panel of 220 and wider, and s1 below it (the user, 2026-12-16)`() {
    for ((panel, gap) in listOf(316 to KitSpace.s2, 220 to KitSpace.s2, 219 to KitSpace.s1, 200 to KitSpace.s1)) runComposeUiTest {
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
          Column(Modifier.width((panel - 2 * KitSpace.s2).dp)) { KitThreadRow(rows[2]) }
        }
      }
      val title = onAllNodesWithText("Update button in Settings › Agents", useUnmergedTree = true).fetchSemanticsNodes().single().positionInRoot.x
      // The row's padding, the inline badge, then the gap.
      assertEquals((KitSpace.s2 + badgeSide(BadgeSize.Inline, kitValues(KitMode.Light).type.badge.line) + gap).toFloat(), title, 0.5f, "panel $panel")
    }
  }

  @Test
  fun `line 2 of a review row starts under its title, past the arrow`() = runComposeUiTest {
    val review = ThreadRow("rev", "Review: Update button in Settings › Agents", "", ThreadStatus.DONE_UNREAD, "9m", kind = RowKind.DONE, unread = true, reviews = true,
      projectLabel = "j3", projectMark = 0, agentId = "claude", agentName = "Claude Code", lastSaid = "Found two things to fix")
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Column(Modifier.width((316 - 2 * KitSpace.s2).dp)) { KitThreadRow(review) }
      }
    }
    fun left(words: String) = onAllNodesWithText(words, useUnmergedTree = true).fetchSemanticsNodes().single().positionInRoot.x
    assertEquals(left("Review: Update button in Settings › Agents"), left("Found two things to fix"), 0.5f)
  }

  @Test
  fun `the starter link is underlined on every ground, as ThreadListA A5 draws it`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Column(Modifier.width((316 - 2 * KitSpace.s2).dp)) { KitThreadRow(rows[5]) }
      }
    }
    val node = onNodeWithTag(STARTER_LINK, useUnmergedTree = true).fetchSemanticsNode()
    val results = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
    node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
    assertEquals(androidx.compose.ui.text.style.TextDecoration.Underline, results.single().layoutInput.style.textDecoration)
  }

  @Test
  fun `at a panel of 220 and base 18 a long pull request number gives way before the title's start`() = runComposeUiTest {
    val row = ThreadRow("c1", "Cart totals with tax", "", ThreadStatus.IDLE, "2d", kind = RowKind.DONE, prTone = PrTone.Merged, prNumber = "#12873")
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light, base = 18)) {
        Column(Modifier.width((220 - 2 * KitSpace.s2).dp)) { KitThreadRow(row) }
      }
    }
    val node = onAllNodesWithText("Cart totals with tax", useUnmergedTree = true).fetchSemanticsNodes().single()
    val layouts = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
    node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    val shown = layouts[0].getLineEnd(0, visibleEnd = true)
    assertTrue(shown >= 3, "the title keeps its start: $shown characters")
    assertEquals(1, onAllNodesWithText("2d", useUnmergedTree = true).fetchSemanticsNodes().size, "the time stays")
  }

  @Test
  fun `a read Done row shows the reply and project together`() = runComposeUiTest {
    val done = rows.single { it.threadId == "tax" }.copy(lastSaid = "Fixed tax")
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        KitThreadRow(done, Modifier.width(300.dp))
      }
    }
    for (text in listOf("Fixed tax", "shop", "#41")) {
      onNode(androidx.compose.ui.test.hasText(text) and hasAnyAncestor(hasTestTag(THREAD_ROW_LINE2)), useUnmergedTree = true).assertExists()
    }
  }

  @Test
  fun `a narrow read Done row keeps the project colour without the name`() = runComposeUiTest {
    val done = rows.single { it.threadId == "tax" }
    val kit = kitValues(KitMode.Light, base = 18)
    setContent {
      CompositionLocalProvider(LocalKit provides kit) {
        KitThreadRow(done, Modifier.width(184.dp))
      }
    }
    assertTrue(onAllNodesWithText("shop", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    val pixels = onNodeWithTag(THREAD_ROW_LINE2, useUnmergedTree = true).captureToImage().toPixelMap()
    val x = pixels.width - (PROJECT_MARK * density.density / 2).toInt()
    assertEquals(kit.colors.projects[2], pixels[x, pixels.height / 2])
  }

  @Test
  fun `a row of two lines has its pull request's chip on line 2 after the project, and a row of one line on line 1 (ThreadListA A4)`() = runComposeUiTest {
    val two = ThreadRow("c2", "Add the RSS feed", "", ThreadStatus.DONE_UNREAD, "1h", kind = RowKind.DONE, unread = true, lastSaid = "Opened the pull request",
      prTone = PrTone.Open, prNumber = "#52", projectLabel = "PaperSpace")
    val one = ThreadRow("c1", "Old checkout flow", "", ThreadStatus.SETTLED, "3d", kind = RowKind.SETTLED, prTone = PrTone.Closed, prNumber = "#38")
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Column(Modifier.width((316 - 2 * KitSpace.s2).dp)) {
          KitThreadRow(two, Modifier.testTag("two"))
          KitThreadRow(one, Modifier.testTag("one"))
        }
      }
    }
    fun chipIn(number: String, line: String, row: String) =
      onAllNodesWithText(number, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
        androidx.compose.ui.test.hasAnyAncestor(hasTestTag(line)).let { onAllNodes(androidx.compose.ui.test.hasText(number) and it and hasAnyAncestor(hasTestTag(row)), useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
    assertTrue(chipIn("#52", THREAD_ROW_LINE2, "two"), "two lines: on line 2")
    assertTrue(chipIn("#38", THREAD_ROW_LINE1, "one"), "one line: on line 1")
  }

  @Test
  fun `Codex on the whole of 47 - an unread row with a pull request has its chip and not the lines changed`() = runComposeUiTest {
    val row = ThreadRow("c2", "Add the RSS feed", "", ThreadStatus.DONE_UNREAD, "1h", kind = RowKind.DONE, unread = true, lastSaid = "Opened the pull request",
      prTone = PrTone.Open, prNumber = "#52", projectLabel = "PaperSpace", lines = 48 to 6)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Column(Modifier.width((316 - 2 * KitSpace.s2).dp)) { KitThreadRow(row) }
      }
    }
    assertEquals(1, onAllNodesWithText("#52", useUnmergedTree = true).fetchSemanticsNodes().size)
    assertEquals(0, onAllNodesWithText("+48", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
  }

  /** How many characters of [words] are drawn on their first line (an ellipsis counts none of the cut ones). */
  private fun androidx.compose.ui.test.ComposeUiTest.drawn(words: String): Int {
    val node = onAllNodesWithText(words, useUnmergedTree = true).fetchSemanticsNodes().single()
    val layouts = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
    node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    return layouts[0].getLineEnd(0, visibleEnd = true)
  }

  /**
   * The room that line 1 of a row has for its title where only the dot stands before the time: from past the fold
   * (and [gap]) to the time's left, less the dot, `s1_5` and [gap]. From the drawn time and fold only, not from the title.
   */
  private fun androidx.compose.ui.test.ComposeUiTest.titleRoomBesideDot(time: String, gap: Int): Float {
    val scale = density.density
    val fold = onNodeWithContentDescription(HIDE_SUBAGENTS).fetchSemanticsNode().boundsInRoot
    val at = onAllNodesWithText(time, useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
    return at.left - (KitSpace.s1_5 + KitSizes.DOT + gap) * scale - (fold.right + gap * scale)
  }

  /** The style that [words] are drawn in, and a measurer for it. */
  private fun androidx.compose.ui.test.ComposeUiTest.styleOf(words: String): Pair<androidx.compose.ui.text.TextMeasurer, androidx.compose.ui.text.TextStyle> {
    val node = onAllNodesWithText(words, useUnmergedTree = true).fetchSemanticsNodes().single()
    val layouts = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
    node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    val input = layouts[0].layoutInput
    return androidx.compose.ui.text.TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection) to input.style
  }

  /** How wide the title's first letter and "…" are in the title's own style, and the `s0_5` the text's cut needs. */
  private fun androidx.compose.ui.test.ComposeUiTest.titleStart(title: String): Float {
    val (measurer, style) = styleOf(title)
    return measurer.measure(title.take(1) + "…", style).size.width + KitSpace.s0_5 * density.density
  }

  /** How wide the state [word] is: in `secondary`, the time's style without its tabular figures. */
  private fun androidx.compose.ui.test.ComposeUiTest.wordWidth(time: String, word: String): Float {
    val (measurer, style) = styleOf(time)
    return measurer.measure(word, style.copy(fontFeatureSettings = null)).size.width.toFloat()
  }

  /** Whether the dot is drawn before [time]: its middle is not the colour of the `s1_5` between it and the time. */
  private fun androidx.compose.ui.test.ComposeUiTest.dotBefore(time: String): Boolean {
    val scale = density.density
    val at = onAllNodesWithText(time, useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
    val pixels = onRoot().captureToImage().toPixelMap()
    val y = at.center.y.toInt()
    val dot = pixels[(at.left - (KitSpace.s1_5 + KitSizes.DOT / 2f) * scale).toInt(), y]
    val between = pixels[(at.left - KitSpace.s1_5 / 2f * scale).toInt(), y]
    return dot != between
  }

  /** What line 1 of a row showed, and the measures it was checked against, all in px. */
  private enum class Line1 { WORD, DOT_AND_START, DOT_ONLY, AT_A_LIMIT }
  private class Measures(val line1: Line1, val room: Float, val start: Float, val word: Float, val scale: Float)

  /**
   * Draws the working row in a panel of [width] at base 18 in [family], and checks it against its own measures. The
   * time is whole and in the row. Where the title's start fits beside the word, the word stays and the title keeps its
   * start. Else the word goes, its dot stays, and where the start fits beside the dot the title keeps it. Within 1 px
   * of a limit the rounding of the layout decides, and the test does not.
   */
  private fun line1At(width: Int, family: androidx.compose.ui.text.font.FontFamily?, name: String): Measures {
    var measures: Measures? = null
    runComposeUiTest {
      var dropped: Boolean? = null
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light, base = 18, sans = family)) {
          Column(Modifier.width((width - 2 * KitSpace.s2).dp)) { KitThreadRow(rows[0], Modifier.testTag("row"), onWordDropped = { dropped = it }) }
        }
      }
      waitForIdle()
      val at = "at $width in $name"
      val scale = density.density
      // Under a panel of 220 the gaps of line 1 are `s1`, else `s2`.
      val room = titleRoomBesideDot("13h 21m", if (width >= 220) KitSpace.s2 else KitSpace.s1)
      val start = titleStart("Release 0.2.0")
      val word = wordWidth("13h 21m", "Working")
      val beside = room - word - KitSpace.s1_5 * scale
      assertEquals("13h 21m".length, drawn("13h 21m"), "the time is whole $at")
      // Unclipped: the row clips its parts to its shape.
      val time = onAllNodesWithText("13h 21m", useUnmergedTree = true)[0].getUnclippedBoundsInRoot()
      val row = onNodeWithTag("row").getUnclippedBoundsInRoot()
      val fold = onNodeWithContentDescription(HIDE_SUBAGENTS).getUnclippedBoundsInRoot()
      val half = 0.5.dp
      assertTrue(time.left >= fold.right && time.right <= row.right + half && row.right <= (width - 2 * KitSpace.s2).dp + half, "the time is in the row $at: $time $row")
      // The row still says its word.
      assertTrue(rowSaid(rows[0]).contains("Working"))
      val words = onAllNodesWithText("Working", useUnmergedTree = true).fetchSemanticsNodes().size
      val line1 = when {
        beside >= start + scale -> {
          assertEquals(1, words, "the word stays $at: beside it $beside, start $start")
          assertEquals(false, dropped, at)
          assertTrue(drawn("Release 0.2.0") >= 1, "the title keeps its start beside the word $at")
          Line1.WORD
        }
        beside > start - scale -> Line1.AT_A_LIMIT
        else -> {
          assertEquals(0, words, "the word goes $at: beside it $beside, start $start")
          assertEquals(true, dropped, at)
          assertTrue(dotBefore("13h 21m"), "the dot stays $at")
          when {
            room >= start + scale -> {
              assertTrue(drawn("Release 0.2.0") >= 1, "the title keeps its start $at: room $room, start $start")
              Line1.DOT_AND_START
            }
            room > start - scale -> Line1.AT_A_LIMIT
            else -> Line1.DOT_ONLY
          }
        }
      }
      measures = Measures(line1, room, start, word, scale)
    }
    return measures!!
  }

  @Test
  fun `at a panel of 200 and base 18 the state word gives way first, its dot stays, and the title's start and the time stay whole (the user, 2026-12-16)`() {
    // The fonts of the machine set how wide the words are, so the widths to check come from the measures at 200. A
    // wider panel gives the title's room all of the extra width, less 2 × (s2 − s1) from 220 on. Three families
    // stand in for the fonts of other machines.
    val families = listOf("the default" to null, "monospace" to androidx.compose.ui.text.font.FontFamily.Monospace,
                          "serif" to androidx.compose.ui.text.font.FontFamily.Serif)
    for ((name, family) in families) {
      val at200 = line1At(200, family, name)
      val scale = at200.scale
      fun room(width: Int) = at200.room + (width - 200) * scale - if (width >= 220) 2 * (KitSpace.s2 - KitSpace.s1) * scale else 0f
      fun beside(width: Int) = room(width) - at200.word - KitSpace.s1_5 * scale
      val margin = 2 * scale
      val widths = 100..2000
      // The least panel where only the dot stands and the title keeps its start, and the least where the word stays.
      val dotAndStart = widths.firstOrNull { room(it) >= at200.start + margin && beside(it) < at200.start - margin }
      val word = widths.firstOrNull { beside(it) >= at200.start + margin }
      assertTrue(dotAndStart != null && word != null, "in $name: $dotAndStart, $word")
      assertEquals(Line1.DOT_AND_START, line1At(dotAndStart!!, family, name).line1, "at $dotAndStart in $name")
      assertEquals(Line1.WORD, line1At(word!!, family, name).line1, "at $word in $name")
      // Just under the panel where the word stays, the word goes and the title keeps its start.
      val under = widths.last { it < word && beside(it) < at200.start - margin }
      assertEquals(Line1.DOT_AND_START, line1At(under, family, name).line1, "at $under in $name")
      // A panel under those where not even the title's start fits beside the dot: the time is still whole.
      widths.lastOrNull { it < dotAndStart && room(it) < at200.start - margin }?.let {
        assertEquals(Line1.DOT_ONLY, line1At(it, family, name).line1, "at $it in $name")
      }
    }
  }

  @Test
  fun `where everything fits the state word stays`() {
    for ((width, base) in listOf(316 to 18, 240 to 13, 280 to 15)) runComposeUiTest {
      var dropped: Boolean? = null
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light, base = base)) {
          Column(Modifier.width((width - 2 * KitSpace.s2).dp)) { KitThreadRow(rows[0], onWordDropped = { dropped = it }) }
        }
      }
      waitForIdle()
      assertEquals(1, onAllNodesWithText("Working", useUnmergedTree = true).fetchSemanticsNodes().size, "$width at $base")
      assertEquals("Working".length, drawn("Working"), "$width at $base")
      assertEquals(false, dropped, "$width at $base")
    }
  }

  @Test
  fun `Codex on adf3739 - a pinned row keeps its title's start beside its pin whenever the word stays`() {
    val pinned = rows[0].copy(pinMark = true, children = emptyList())
    for (width in 200..300 step 2) runComposeUiTest {
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light, base = 18)) {
          Column(Modifier.width((width - 2 * KitSpace.s2).dp)) { KitThreadRow(pinned) }
        }
      }
      waitForIdle()
      if (onAllNodesWithText("Working", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
        val node = onAllNodesWithText("Release 0.2.0", useUnmergedTree = true).fetchSemanticsNodes().single()
        assertTrue(drawn("Release 0.2.0") >= 1, "at $width: title ${node.size}")
      }
    }
  }

  /** The dots of a list of rows on the test's ticker: a working row, and the still ones. */
  @Test
  fun `a working row's dot pulses, and a waiting, failed or done row's dot does not`() = runComposeUiTest {
    val rig = MotionRig()
    var row by mutableStateOf(rows[0].copy(children = emptyList()))
    motionSurface(rig) { Column(Modifier.width(300.dp)) { KitThreadRow(row, Modifier.testTag("row")) } }
    passMs(rig, 400)
    motionFrames()
    assertEquals(1, rig.motion.subscribers)
    for (still in listOf(rows[1], rows[1].copy(status = ThreadStatus.FAILED, chip = "Failed", wait = null), rows[2], rows[3], rows[4])) {
      row = still
      motionFrames()
      passMs(rig, 1000)
      assertEquals(0, rig.motion.subscribers, still.title)
    }
  }

  @Test
  fun `a working subagent row's dot pulses in the same phase as its parent, and no tick recomposes a row`() = runComposeUiTest {
    val rig = MotionRig()
    motionSurface(rig, KitMode.Light) {
      Column(Modifier.width(300.dp).background(Kit.colors.surfaceIsland)) {
        KitThreadRow(rows[0], Modifier.testTag("row"))
        KitThreadChild(kid, {}, Modifier.testTag("kid"))
        KitThreadChild(kid.copy(key = "k2", status = ThreadStatus.IDLE), {}, Modifier.testTag("ended"))
      }
    }
    passMs(rig, 400)
    motionFrames()
    assertEquals(2, rig.motion.subscribers, "the row and its working subagent")
    val before = compositionChanges()
    val success = kitColors(dark = false).success
    // The middle of the subagent's dot, and every px of its thread's first line in the green of the dot at its low.
    fun kidDot() = pixelsOf("kid").let { it[CHILD_INSET + 4, it.height / 2] }
    fun lowInRow(): Int {
      val low = kidDot()
      val map = pixelsOf("row")
      return (0 until map.height).sumOf { y -> (0 until map.width).count { x -> map[x, y].apart(low) < 0.01f } }
    }
    phaseTo(rig, 400, KitMotion.PULSE_MS)
    assertTrue(kidDot().apart(success) < 0.02f, "full on the hold")
    phaseTo(rig, 1400, KitMotion.PULSE_MS)
    assertTrue(kidDot().apart(success) > 0.1f, "it dims: ${kidDot()}")
    assertTrue(lowInRow() > 20, "the thread's dot is at the same low at the same moment")
    assertEquals(before, compositionChanges())
  }

  /** The state's dot in the pixels of [tag]: of the squares of 4 in one colour on the right half, the one nearest to [color]. No letter has such a square. */
  private fun androidx.compose.ui.test.ComposeUiTest.dotNear(tag: String, color: androidx.compose.ui.graphics.Color): androidx.compose.ui.graphics.Color {
    val map = pixelsOf(tag)
    var best = map[0, 0]
    for (y in 0 until map.height - 4) for (x in map.width / 2 until map.width - 4) {
      val at = map[x, y]
      if (at.apart(color) < best.apart(color) && (0..3).all { dy -> (0..3).all { dx -> map[x + dx, y + dy].apart(at) < 0.01f } }) best = at
    }
    return best
  }

  @Test
  fun `the row under the pointer, with the list's ring or with the focus inside keeps its dot full`() {
    val still = listOf("over", "ring", "inside")
    for (what in still) runComposeUiTest {
      val rig = MotionRig()
      var frozen by mutableStateOf(false)
      motionSurface(rig) {
        val shown = RowShown(over = false, ring = frozen && what == "ring", inside = frozen && what == "inside")
        Column(Modifier.width(300.dp).background(Kit.colors.surfaceIsland)) {
          KitThreadRow(rows[0].copy(children = emptyList(), label = null), Modifier.testTag("row"), inList = shown)
          KitThreadChild(kid, {}, Modifier.testTag("kid"), inList = shown)
        }
      }
      passMs(rig, 400)
      motionFrames()
      assertEquals(2, rig.motion.subscribers)
      phaseTo(rig, 1400, KitMotion.PULSE_MS)
      val success = kitColors(dark = true).success
      assertTrue(dotNear("row", success).apart(success) > 0.1f, "$what: at its low")
      if (what == "over") onNodeWithTag("row").performMouseInput { moveTo(center) } else frozen = true
      motionFrames()
      // Under the pointer only that row holds still; the ring and the focus are given to both rows here.
      assertEquals(if (what == "over") 1 else 0, rig.motion.subscribers, what)
      mainClock.advanceTimeBy(KitMotion.SETTLE_MS + 32L)
      assertTrue(dotNear("row", success).apart(success) < 0.02f, "$what: full again")
      if (what == "over") {
        onNodeWithTag("kid").performMouseInput { moveTo(center) }
        motionFrames()
        assertEquals(1, rig.motion.subscribers, "now its subagent holds still, and the row pulses")
      }
    }
  }

  @Test
  fun `twenty working rows make one subscription each and one ticker, and rows scrolled away unsubscribe`() = runComposeUiTest {
    val rig = MotionRig()
    val lists = List(2) { androidx.compose.foundation.lazy.LazyListState() }
    motionSurface(rig) {
      // Two lists of ten beside each other: the test's window is 768 high.
      androidx.compose.foundation.layout.Row {
        for (list in lists) androidx.compose.foundation.lazy.LazyColumn(Modifier.width(300.dp).height(700.dp), state = list) {
          items(10) { KitThreadRow(rows[0].copy(threadId = "t$it", children = emptyList())) }
          items(60) { KitThreadRow(rows[3].copy(threadId = "d$it")) }
        }
      }
    }
    passMs(rig, 400)
    motionFrames()
    assertEquals(20, rig.motion.subscribers)
    val ticks = rig.motion.ticks
    repeat(250) { passMs(rig, 16) }
    assertTrue(rig.motion.ticks - ticks in 11..13, "one ticker for all, six steps in each pulse of 2 s: ${rig.motion.ticks - ticks}")
    kotlinx.coroutines.runBlocking { for (list in lists) list.scrollToItem(30) }
    motionFrames()
    assertEquals(0, rig.motion.subscribers)
    assertEquals(false, rig.motion.running)
  }

  @Test
  fun `a selected working row's dot pulses in its selection colour`() {
    for (mode in listOf(KitMode.Light, KitMode.Dark, KitMode.HighContrast)) runComposeUiTest {
      val rig = MotionRig()
      motionSurface(rig, mode) {
        Column(Modifier.width(300.dp).background(Kit.colors.surfaceIsland)) { KitThreadRow(rows[0].copy(selected = true, label = null, children = emptyList()), Modifier.testTag("row")) }
      }
      passMs(rig, 400)
      motionFrames()
      assertEquals(1, rig.motion.subscribers)
      val colors = kitValues(mode).colors
      val ink = markOnSelection(KitMark.Working, colors.success, mode, colors)
      phaseTo(rig, 400, KitMotion.PULSE_MS)
      assertTrue(dotNear("row", ink).apart(ink) < 0.05f, "$mode: the selection's colour, full")
      phaseTo(rig, 1400, KitMotion.PULSE_MS)
      fun blend(a: Float, b: Float) = a * KitMotion.PULSE_LOW + b * (1 - KitMotion.PULSE_LOW)
      val low = androidx.compose.ui.graphics.Color(blend(ink.red, colors.selection.red), blend(ink.green, colors.selection.green), blend(ink.blue, colors.selection.blue))
      assertTrue(dotNear("row", low).apart(low) < 0.05f, "$mode: at its low over the selection")
      if (mode != KitMode.HighContrast) assertTrue(dotNear("row", ink).apart(ink) > 0.05f, "$mode: and not full any more")
    }
  }

  @Test
  fun `a list that settles slides the rows a new order moves in 150 ms, and moves them at once when it may not`() {
    for (settle in listOf(true, false)) runComposeUiTest {
      var order by mutableStateOf(listOf("a", "b", "c"))
      mainClock.autoAdvance = false
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
          KitList(order.size, androidx.compose.runtime.remember { KitListState() }, Modifier.width(200.dp).height(300.dp), label = { order[it] }, key = { order[it] }, settle = settle) { index, _ ->
            androidx.compose.foundation.layout.Box(Modifier.width(200.dp).height(40.dp).testTag(order[index]))
          }
        }
      }
      motionFrames()
      fun top(tag: String) = onNodeWithTag(tag).getUnclippedBoundsInRoot().top.value
      assertEquals(80f, top("c"))
      order = listOf("b", "c", "a")
      val on = ArrayList<List<Float>>()
      repeat(12) { mainClock.advanceTimeByFrame(); on += listOf("a", "b", "c").map(::top) }
      assertEquals(listOf(80f, 0f, 40f), on.last())
      if (!settle) assertEquals(listOf(80f, 0f, 40f), on[1], "at once")
      else {
        // Each row goes from its own old place to its new one, and never past either.
        assertTrue(on[1][0] < 40f && on[1][2] > 60f, "$on")
        for ((row, way) in listOf(0 to (0f to 80f), 1 to (40f to 0f), 2 to (80f to 40f))) {
          val tops = on.map { it[row] }
          val sorted = if (way.first < way.second) tops.sorted() else tops.sortedDescending()
          assertEquals(sorted, tops, "one way: $tops")
          assertTrue(tops.all { it in minOf(way.first, way.second)..maxOf(way.first, way.second) }, "$tops")
        }
      }
      assertEquals(false, framesAsked(), "at rest nothing runs")
    }
  }

  @Test
  fun `pinned section stands on top with live working and needs-you rows, while settled pinned moves to Settled`() {
    val now = 1_800_000_000_000L
    val threads = listOf(
      j3.threads.J3Thread("p-ask", "Review 0.1.9 release plan", "/x/j3", "claude", null, j3.threads.ThreadState.WAITING, null, 0, now - 120_000, turnStartedAt = now - 120_000, pinned = true),
      j3.threads.J3Thread("p-work", "Build #109 steer queue", "/x/j3", "antigravity", null, j3.threads.ThreadState.WORKING, null, 0, now - 300_000, turnStartedAt = now - 300_000, pinned = true),
      j3.threads.J3Thread("p-done", "Working to 0.2.0", "/x/j3", "claude", null, j3.threads.ThreadState.IDLE, null, 0, now - 600_000, outcome = j3.threads.TurnOutcome.DONE, finishedAt = now - 600_000, readAt = now, lastSaid = "Accepted #110 and #108.", pinned = true),
      j3.threads.J3Thread("u-work", "Check Linux CI run", "/x/shop", "codex", null, j3.threads.ThreadState.WORKING, null, 0, now - 60_000, turnStartedAt = now - 60_000),
      j3.threads.J3Thread("p-settled", "Release 0.1.8", "/x/j3", "claude", null, j3.threads.ThreadState.SETTLED, null, 0, now - 86_400_000, finishedAt = now - 86_400_000, pinned = true),
    )
    val waiting = mapOf("p-ask" to Waiting("Plan", "plan ready for review", since = now - 120_000))
    val doing = mapOf(
      "p-work" to ThreadNow.Running("bazel test //plugins/j3:j3-tests_test", now - 300_000),
      "u-work" to ThreadNow.Running("gh run watch", now - 60_000),
    )
    val panelState = j3.ui.threadsPanelState(threads, now, waiting = waiting, doing = doing)
    assertEquals(listOf("Pinned", "Working", "Settled"), panelState.groups.map { it.title })
    assertEquals(listOf("p-ask", "p-work", "p-done"), panelState.groups[0].rows.map { it.threadId })
    assertEquals(listOf("p-settled"), panelState.groups[2].rows.map { it.threadId })
    for (mode in listOf(KitMode.Light, KitMode.Dark)) runComposeUiTest {
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(mode, base = 13)) {
          Column(Modifier.width(334.dp).height(340.dp).background(Kit.colors.surfaceIsland).testTag("pinned-top").padding(8.dp),
                 verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val shown = RowShown(over = false, ring = false, inside = false)
            for (group in panelState.groups) {
              SectionLabel(group.title, count = group.rows.size.takeIf { group.id != j3.ui.PINNED_ID }, expanded = true, chevron = group.id == j3.ui.SETTLED_ID, onToggle = {}, inList = shown)
              for (row in group.rows) KitThreadRow(row, Modifier.testTag("row-${row.threadId}"))
            }
          }
        }
      }
      // Pinned live rows stand above unpinned Working row and keep their state words.
      val pAskTop = onNodeWithTag("row-p-ask").getUnclippedBoundsInRoot().top
      val pWorkTop = onNodeWithTag("row-p-work").getUnclippedBoundsInRoot().top
      val uWorkTop = onNodeWithTag("row-u-work").getUnclippedBoundsInRoot().top
      val settledTop = onNodeWithTag("row-p-settled").getUnclippedBoundsInRoot().top
      assertTrue(pAskTop < uWorkTop && pWorkTop < uWorkTop && uWorkTop < settledTop)
      onNodeWithText("Plan", useUnmergedTree = true).assertExists()
      onNode(hasAnyAncestor(hasTestTag("row-p-work")) and SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(androidx.compose.ui.text.AnnotatedString("Working"))), useUnmergedTree = true).assertExists()
      onNode(hasAnyAncestor(hasTestTag("row-u-work")) and SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(androidx.compose.ui.text.AnnotatedString("Working"))), useUnmergedTree = true).assertExists()
      capturePanel("pinned-top", "pinned-${mode.name.lowercase()}", 334, 340, "threads")
    }
  }

  @Test
  fun `settled row stays one line and shows project square and name before time, dropping name when narrow`() {
    val settled = ThreadRow(
      "s1", "Build #90: installed agents", "", ThreadStatus.SETTLED, "3h", kind = RowKind.SETTLED,
      projectLabel = "j3", projectMark = 0, agentId = "claude", agentName = "Claude Code",
    )
    val settledOther = ThreadRow(
      "s2", "Checkout migration cleanup", "", ThreadStatus.SETTLED, "1d", kind = RowKind.SETTLED,
      projectLabel = "shop", projectMark = 2, agentId = "codex", agentName = "Codex",
      prTone = PrTone.Merged, prNumber = "#41", pull = "#41 merged",
    )
    val settledScratch = ThreadRow(
      "s3", "Quick regex scratchpad", "", ThreadStatus.SETTLED, "4d", kind = RowKind.SETTLED,
      projectLabel = "No project", projectMark = null, agentId = "antigravity", agentName = "Antigravity",
    )
    for (mode in listOf(KitMode.Light, KitMode.Dark)) runComposeUiTest {
      val colors = kitValues(mode, base = 13).colors
      val squareColor = colors.projects[0]
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(mode, base = 13)) {
          Column(Modifier.width(334.dp).height(260.dp).background(Kit.colors.surfaceIsland).testTag("settled-wide").padding(8.dp),
                 verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val shown = RowShown(over = false, ring = false, inside = false)
            SectionLabel("Settled", count = 3, expanded = true, onToggle = {}, inList = shown)
            KitThreadRow(settled, Modifier.testTag("s1"))
            KitThreadRow(settledOther, Modifier.testTag("s2"))
            KitThreadRow(settledScratch, Modifier.testTag("s3"))
            androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
            Column(Modifier.width(220.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              SectionLabel("Settled (narrow)", count = 2, expanded = true, onToggle = {}, inList = shown)
              KitThreadRow(settled, Modifier.testTag("s1-narrow-shot"))
              KitThreadRow(settledScratch, Modifier.testTag("s3-narrow-shot"))
            }
          }
        }
      }
      // One line tall, no line 2.
      assertEquals(KitSizes.ROW1.dp, onNodeWithTag("s1").getUnclippedBoundsInRoot().let { it.bottom - it.top })
      assertEquals(0, onAllNodes(hasAnyAncestor(hasTestTag("s1")) and hasTestTag(THREAD_ROW_LINE2), useUnmergedTree = true).fetchSemanticsNodes().size)
      // Project name is shown before the time.
      val projBounds = onNodeWithText("j3", useUnmergedTree = true).getUnclippedBoundsInRoot()
      val timeBounds = onAllNodes(hasAnyAncestor(hasTestTag("s1")) and SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(androidx.compose.ui.text.AnnotatedString("3h"))), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
      assertTrue(projBounds.right.value < timeBounds.left, "project name must appear before time: $projBounds vs $timeBounds")
      // Project color square is drawn in the row pixels.
      val map = onNodeWithTag("s1").captureToImage().toPixelMap()
      var matchedSquare = 0
      for (y in 0 until map.height) for (x in 0 until map.width) {
        val c = map[x, y]
        if (kotlin.math.abs(c.red - squareColor.red) < 0.05f && kotlin.math.abs(c.green - squareColor.green) < 0.05f && kotlin.math.abs(c.blue - squareColor.blue) < 0.05f) {
          matchedSquare++
        }
      }
      assertTrue(matchedSquare >= PROJECT_MARK * PROJECT_MARK / 2, "expected project square pixels in settled row, got $matchedSquare")
      capturePanel("settled-wide", "settled-${mode.name.lowercase()}", 334, 260, "threads")
    }
    // Narrow panel (< 260): project name goes, project square and time stay.
    runComposeUiTest {
      val squareColor = kitValues(KitMode.Dark, base = 13).colors.projects[0]
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark, base = 13)) {
          Column(Modifier.width(220.dp).background(Kit.colors.surfaceIsland).padding(8.dp)) {
            KitThreadRow(settled, Modifier.testTag("s1-narrow"))
          }
        }
      }
      assertEquals(KitSizes.ROW1.dp, onNodeWithTag("s1-narrow").getUnclippedBoundsInRoot().let { it.bottom - it.top })
      onAllNodesWithText("j3", useUnmergedTree = true).assertCountEquals(0)
      onNodeWithText("3h", useUnmergedTree = true).assertExists()
      val map = onNodeWithTag("s1-narrow").captureToImage().toPixelMap()
      var matchedSquare = 0
      for (y in 0 until map.height) for (x in 0 until map.width) {
        val c = map[x, y]
        if (kotlin.math.abs(c.red - squareColor.red) < 0.05f && kotlin.math.abs(c.green - squareColor.green) < 0.05f && kotlin.math.abs(c.blue - squareColor.blue) < 0.05f) {
          matchedSquare++
        }
      }
      assertTrue(matchedSquare >= PROJECT_MARK * PROJECT_MARK / 2, "expected project square pixels in narrow settled row, got $matchedSquare")
    }
  }

  @Test
  fun `Codex on a15e761697a0 - in a list that settles only a row that came with the change fades in, not one that a scroll shows`() = runComposeUiTest {
    var order by mutableStateOf((0 until 40).toList())
    var settle by mutableStateOf(false)
    lateinit var state: KitListState
    mainClock.autoAdvance = false
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        state = androidx.compose.runtime.remember { KitListState() }
        KitList(order.size, state, Modifier.width(200.dp).height(200.dp), label = { "${order[it]}" }, key = { order[it] }, settle = settle) { index, _ ->
          androidx.compose.foundation.layout.Box(Modifier.width(200.dp).height(40.dp).testTag("${order[index]}").background(androidx.compose.ui.graphics.Color.Red))
        }
      }
    }
    motionFrames()
    order = listOf(0, 2, 1, 100) + (4 until 40)
    settle = true
    motionFrames(2)
    fun alpha(tag: String) = pixelsOf(tag).let { it[it.width / 2, it.height / 2].alpha }
    assertTrue(alpha("100") < 0.9f, "the new row fades in: ${alpha("100")}")
    kotlinx.coroutines.runBlocking { state.scroll.scrollToItem(20) }
    motionFrames(2)
    assertEquals(1f, alpha("${order[21]}"), 0.01f, "a row that the scroll shows is there at once")
  }
}
