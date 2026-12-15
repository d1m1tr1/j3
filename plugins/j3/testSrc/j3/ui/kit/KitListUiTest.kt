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

  private val names = listOf("alpha", "beta", "gamma", "delta")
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
    onNodeWithTag("list").performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf(1), opened)
    onNodeWithTag("list").performKeyInput { pressKey(Key.D) }
    waitForIdle()
    assertEquals(3, state.focused)
  }

  @Test
  fun `Shift+F10 opens the row's menu and the focus stays on the list, on that row`() = runComposeUiTest {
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
    onNodeWithTag("list").performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.Spacebar) }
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
    onNode(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("src, collapsed"))).assertExists()
  }
}
