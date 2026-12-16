package j3.ui.kit

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class KitListUiTest {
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

  private val names = listOf("alpha", "beta", "gamma", "delta", "bravo")
  private val state = KitListState()
  private val opened = ArrayList<Int>()
  private val menus = ArrayList<Int>()

  private fun androidx.compose.ui.test.ComposeUiTest.list(selectable: Boolean = false) {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column(Modifier.width(300.dp)) {
          Box(Modifier.size(10.dp).testTag("before").focusable())
          KitList(
            names.size, state, Modifier.height(200.dp).testTag("list"), selectable = selectable, label = { names[it] },
            onOpen = { opened.add(it) }, onMenu = { menus.add(it) },
          ) { index, shown ->
            KitRow(AnnotatedString(names[index]), Modifier.testTag("row$index"), selected = selectable && state.selected == index, inList = shown, onClick = { opened.add(index) })
          }
          Box(Modifier.size(10.dp).testTag("after").focusable())
        }
      }
    }
  }

  @Test
  fun `the list is one Tab stop, and Tab back returns to the last focused row`() = runComposeUiTest {
    list()
    onNodeWithTag("before").requestFocus()
    onNodeWithTag("before").performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithTag("list").assertIsFocused()
    assertEquals(0, state.focused)
    onNodeWithTag("list").performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.DirectionDown) }
    waitForIdle()
    assertEquals(2, state.focused)
    onNodeWithTag("list").performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithTag("after").assertIsFocused()
    onNodeWithTag("after").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
    waitForIdle()
    onNodeWithTag("list").assertIsFocused()
    assertEquals(2, state.focused, "back on the last focused row")
  }

  @Test
  fun `Enter opens the focused row on key up, and typing jumps to a row`() = runComposeUiTest {
    list()
    onNodeWithTag("list").requestFocus()
    onNodeWithTag("list").performKeyInput { pressKey(Key.DirectionDown); keyDown(Key.Enter) }
    waitForIdle()
    assertEquals(emptyList<Int>(), opened, "key down opens nothing")
    onNodeWithTag("list").performKeyInput { keyUp(Key.Enter) }
    waitForIdle()
    assertEquals(listOf(1), opened)
    onNodeWithTag("list").performKeyInput { pressKey(Key.D) }
    waitForIdle()
    assertEquals(3, state.focused)
    // After a pause a new word starts; the same letter again goes on to the next row with it.
    Thread.sleep(TYPE_JUMP_RESET_MS + 100)
    onNodeWithTag("list").performKeyInput { pressKey(Key.B) }
    waitForIdle()
    assertEquals(4, state.focused)
    onNodeWithTag("list").performKeyInput { pressKey(Key.B) }
    waitForIdle()
    assertEquals(1, state.focused, "round to the top")
    // After the repeats the word is the one letter: a next letter makes a word with it.
    onNodeWithTag("list").performKeyInput { pressKey(Key.R) }
    waitForIdle()
    assertEquals(4, state.focused, "b, b, r is br")
  }

  @Test
  fun `Shift+F10 asks for the row's menu and the focus stays on the list, on that row`() = runComposeUiTest {
    list()
    onNodeWithTag("list").requestFocus()
    onNodeWithTag("list").performKeyInput { pressKey(Key.DirectionDown); withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
    waitForIdle()
    assertEquals(listOf(1), menus)
    onNodeWithTag("list").performKeyInput { pressKey(Key.Escape) }
    waitForIdle()
    onNodeWithTag("list").assertIsFocused()
    assertEquals(1, state.focused)
  }

  @Test
  fun `in a list that selects, Space selects and the row says it is selected, and the selection stays when the list loses focus`() = runComposeUiTest {
    list(selectable = true)
    onNodeWithTag("list").requestFocus()
    waitForIdle()
    assertEquals(0, state.selected, "the first focus selects: the selection is the focus")
    state.selected = null
    onNodeWithTag("list").performKeyInput { keyDown(Key.Spacebar) }
    waitForIdle()
    assertEquals(null, state.selected, "Space acts on key up")
    onNodeWithTag("list").performKeyInput { keyUp(Key.Spacebar) }
    waitForIdle()
    assertEquals(0, state.selected)
    assertEquals(emptyList<Int>(), opened, "Space selects in a list that selects, it does not open")
    onNodeWithTag("list").performKeyInput { pressKey(Key.DirectionDown) }
    waitForIdle()
    assertEquals(1, state.selected)
    onNodeWithTag("row1", useUnmergedTree = true).assert(isSelected())
    onNodeWithTag("after").requestFocus()
    waitForIdle()
    onNodeWithTag("list").assertIsNotFocused()
    assertEquals(1, state.selected)
    onNodeWithTag("row1", useUnmergedTree = true).assert(isSelected())
  }

  @Test
  fun `a tree row says expanded or collapsed, and Left and Right fold and walk`() = runComposeUiTest {
    var nodes by mutableStateOf(listOf(KitTreeNode("src", 0, expandable = true, expanded = true), KitTreeNode("A.kt", 1)))
    val treeState = KitListState()
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        KitTree(nodes, treeState, Modifier.width(300.dp).height(200.dp).testTag("tree"), onToggle = { index ->
          val node = nodes[index]
          nodes = if (node.expanded) listOf(node.copy(expanded = false)) else listOf(node.copy(expanded = true), KitTreeNode("A.kt", 1))
        })
      }
    }
    onNodeWithTag("tree").requestFocus()
    waitForIdle()
    assertEquals(0, treeState.focused)
    onNodeWithTag("tree").performKeyInput { pressKey(Key.DirectionRight) }
    waitForIdle()
    assertEquals(1, treeState.focused, "Right on an open node goes to its first child")
    onNodeWithTag("tree").performKeyInput { pressKey(Key.DirectionLeft) }
    waitForIdle()
    assertEquals(0, treeState.focused, "Left on a leaf goes to its parent")
    onNodeWithTag("tree").performKeyInput { pressKey(Key.DirectionLeft) }
    waitForIdle()
    assertEquals(1, nodes.size, "Left on an open node folds it")
    assertEquals(0, treeState.focused, "the focus is on a row that is left")
    onNode(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("src, collapsed"))).assertExists()
  }

  @Test
  fun `when rows go, the focus goes to a row that is left and a selection that is gone is dropped`() = runComposeUiTest {
    var count by mutableStateOf(5)
    val shrinking = KitListState(focused = 4, selected = 4)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        KitList(count, shrinking, Modifier.height(200.dp).testTag("list"), selectable = true, label = { names[it] }) { index, shown ->
          KitRow(AnnotatedString(names[index]), inList = shown)
        }
      }
    }
    count = 2
    waitForIdle()
    assertEquals(1, shrinking.focused)
    assertEquals(1, shrinking.selected, "the list selects the row it focuses")
  }

  @Test
  fun `a selection that goes is dropped while the focus stays, and a disabled selected row is not where the focus starts`() = runComposeUiTest {
    var count by mutableStateOf(5)
    val shrinking = KitListState(focused = 1, selected = 4)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        KitList(count, shrinking, Modifier.height(200.dp).testTag("list"), label = { names[it] }) { index, shown ->
          KitRow(AnnotatedString(names[index]), inList = shown)
        }
      }
    }
    count = 3
    waitForIdle()
    assertEquals(1, shrinking.focused)
    assertEquals(null, shrinking.selected)
  }

  @Test
  fun `the first focus passes over a selected row that is disabled`() = runComposeUiTest {
    val disabled = KitListState(selected = 1)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        KitList(names.size, disabled, Modifier.height(200.dp).testTag("list"), selectable = true, enabled = { it != 1 }, label = { names[it] }) { index, shown ->
          KitRow(AnnotatedString(names[index]), inList = shown)
        }
      }
    }
    onNodeWithTag("list").requestFocus()
    waitForIdle()
    assertEquals(0, disabled.focused)
  }

  @Test
  fun `a hovered row shows its actions, and Tab from the list goes to the actions of the row the focus is on`() = runComposeUiTest {
    val withActions = KitListState()
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column(Modifier.width(300.dp)) {
          KitList(names.size, withActions, Modifier.height(200.dp).testTag("list"), label = { names[it] }) { index, shown ->
            KitRow(
              AnnotatedString(names[index]), Modifier.testTag("row$index"), inList = shown,
              actions = { Box(Modifier.size(16.dp).testTag("act$index").focusable()) },
            )
          }
          Box(Modifier.size(10.dp).testTag("after").focusable())
        }
      }
    }
    onNodeWithTag("list").requestFocus()
    onNodeWithTag("list").performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.DirectionDown) }
    waitForIdle()
    onNodeWithTag("row0").performMouseInput { moveTo(center) }
    waitForIdle()
    onNodeWithTag("act0", useUnmergedTree = true).assertExists()
    onNodeWithTag("act2", useUnmergedTree = true).assertExists()
    onNodeWithTag("list").performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithTag("act2", useUnmergedTree = true).assertIsFocused()
  }

  @Test
  fun `Tab passes over the actions of a hovered row, leaves the list, and Shift+Tab comes back to the list itself`() = runComposeUiTest {
    val hovered = KitListState()
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column(Modifier.width(300.dp)) {
          KitList(names.size, hovered, Modifier.height(200.dp).testTag("list"), label = { names[it] }) { index, shown ->
            // Only the first two rows have actions: the row the focus goes to has none.
            KitRow(
              AnnotatedString(names[index]), Modifier.testTag("row$index"), inList = shown,
              actions = if (index < 2) ({ Box(Modifier.size(16.dp).testTag("act$index").focusable()) }) else null,
            )
          }
          Box(Modifier.size(10.dp).testTag("after").focusable())
        }
      }
    }
    onNodeWithTag("list").requestFocus()
    onNodeWithTag("list").performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.DirectionDown) }
    waitForIdle()
    onNodeWithTag("row0").performMouseInput { moveTo(center) }
    waitForIdle()
    onNodeWithTag("act0", useUnmergedTree = true).assertExists()
    onNodeWithTag("list").performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithTag("after").assertIsFocused()
    onNodeWithTag("after").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
    waitForIdle()
    onNodeWithTag("list").assertIsFocused()
    assertEquals(2, hovered.focused)
  }

  @Test
  fun `Tab from the focused row's actions leaves the list, past a hovered row's actions`() = runComposeUiTest {
    val both = KitListState()
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column(Modifier.width(300.dp)) {
          KitList(names.size, both, Modifier.height(200.dp).testTag("list"), label = { names[it] }) { index, shown ->
            KitRow(
              AnnotatedString(names[index]), Modifier.testTag("row$index"), inList = shown,
              actions = { Box(Modifier.size(16.dp).testTag("act$index").focusable()) },
            )
          }
          Box(Modifier.size(10.dp).testTag("after").focusable())
        }
      }
    }
    onNodeWithTag("list").requestFocus()
    waitForIdle()
    onNodeWithTag("row3").performMouseInput { moveTo(center) }
    waitForIdle()
    onNodeWithTag("list").performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithTag("act0", useUnmergedTree = true).assertIsFocused()
    onNodeWithTag("act0", useUnmergedTree = true).performKeyInput { pressKey(Key.Tab) }
    waitForIdle()
    onNodeWithTag("after").assertIsFocused()
  }

  // --- the focus by key ------------------------------------------------------------------------------------------------

  @Test
  fun `after an insert before the focused row, Enter opens the same row and Shift+F10 opens its menu`() = runComposeUiTest {
    var items by mutableStateOf(listOf("alpha", "beta", "gamma"))
    val keyed = KitListState()
    val openedNames = ArrayList<String>()
    val menuNames = ArrayList<String>()
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        val shown = items
        KitList(
          shown.size, keyed, Modifier.width(300.dp).height(200.dp).testTag("list"), key = { shown[it] }, label = { shown[it] },
          onOpen = { openedNames.add(shown[it]) }, onMenu = { menuNames.add(shown[it]) },
        ) { index, rowShown ->
          KitRow(AnnotatedString(shown[index]), inList = rowShown)
        }
      }
    }
    onNodeWithTag("list").requestFocus()
    onNodeWithTag("list").performKeyInput { pressKey(Key.DirectionDown) }
    waitForIdle()
    assertEquals(1, keyed.focused)
    items = listOf("new", "other", "alpha", "beta", "gamma")
    waitForIdle()
    assertEquals(3, keyed.focused, "the focus follows beta")
    onNodeWithTag("list").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("beta"), openedNames)
    onNodeWithTag("list").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
    waitForIdle()
    assertEquals(listOf("beta"), menuNames)
    // A row before it goes: the focus stays on beta.
    items = listOf("other", "alpha", "beta", "gamma")
    waitForIdle()
    assertEquals(2, keyed.focused)
    // Beta goes: the row now at its place.
    items = listOf("other", "alpha", "gamma")
    waitForIdle()
    assertEquals(2, keyed.focused)
    onNodeWithTag("list").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("beta", "gamma"), openedNames)
  }

  @Test
  fun `the first visible row stays when a row above it goes`() = runComposeUiTest {
    var items by mutableStateOf(List(40) { "row$it" })
    val keyed = KitListState()
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        val shown = items
        KitList(shown.size, keyed, Modifier.width(300.dp).height(120.dp).testTag("list"), key = { shown[it] }, label = { shown[it] }) { index, rowShown ->
          KitRow(AnnotatedString(shown[index]), Modifier.testTag(shown[index]), inList = rowShown)
        }
      }
    }
    runOnIdle { kotlinx.coroutines.runBlocking { keyed.scroll.scrollToItem(10) } }
    waitForIdle()
    assertEquals(10, keyed.scroll.firstVisibleItemIndex)
    items = items - "row2"
    waitForIdle()
    assertEquals(9, keyed.scroll.firstVisibleItemIndex)
    onNodeWithTag("row10").assertExists()
  }

  /** A keyed list of [items] in a 120 high box; [selectable] as given. */
  private fun androidx.compose.ui.test.ComposeUiTest.keyedList(items: () -> List<String>, keyed: KitListState, selectable: Boolean = false) {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        val shown = items()
        KitList(shown.size, keyed, Modifier.width(300.dp).height(120.dp).testTag("list"), selectable = selectable, key = { shown[it] }, label = { shown[it] }) { index, rowShown ->
          KitRow(AnnotatedString(shown[index]), Modifier.testTag(shown[index]), selected = selectable && keyed.selected == index, inList = rowShown)
        }
      }
    }
  }

  @Test
  fun `a focus set by its index, as a tree's Left and Right set it, is followed by its key`() = runComposeUiTest {
    var items by mutableStateOf(listOf("a", "b", "c", "d"))
    val keyed = KitListState()
    keyedList({ items }, keyed)
    onNodeWithTag("list").requestFocus()
    waitForIdle()
    // Set and the items changed in one step, before the list is drawn again.
    runOnIdle {
      keyed.focused = 2
      items = listOf("new", "a", "b", "c", "d")
    }
    waitForIdle()
    assertEquals(3, keyed.focused, "the focus follows c")
  }

  @Test
  fun `a row put in above does not scroll the list back to the focused row`() = runComposeUiTest {
    var items by mutableStateOf(List(40) { "row$it" })
    val keyed = KitListState()
    keyedList({ items }, keyed)
    onNodeWithTag("list").requestFocus()
    waitForIdle()
    assertEquals(0, keyed.focused)
    runOnIdle { kotlinx.coroutines.runBlocking { keyed.scroll.scrollToItem(30) } }
    waitForIdle()
    items = listOf("new") + items
    waitForIdle()
    assertEquals(1, keyed.focused)
    assertEquals(31, keyed.scroll.firstVisibleItemIndex, "row30 stays at the top")
  }

  @Test
  fun `in a list that selects, the selected row gone selects the row the focus goes to`() = runComposeUiTest {
    var items by mutableStateOf(listOf("a", "b", "c"))
    val keyed = KitListState()
    keyedList({ items }, keyed, selectable = true)
    onNodeWithTag("list").requestFocus()
    onNodeWithTag("list").performKeyInput { pressKey(Key.DirectionDown) }
    waitForIdle()
    assertEquals(1, keyed.selected)
    items = listOf("a", "c")
    waitForIdle()
    assertEquals(1, keyed.focused)
    assertEquals(1, keyed.selected, "the selection is the focus")
    onNodeWithTag("c", useUnmergedTree = true).assert(isSelected())
    // A row put in before keeps the selection on its row.
    items = listOf("z", "a", "c")
    waitForIdle()
    assertEquals(2, keyed.selected)
    assertEquals(2, keyed.focused)
  }
}
