package j3.ui.kit

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KitListKeysTest {
  private val all = List(10) { true }

  @Test
  fun `Up and Down stop at the ends, as the platform's lists do`() {
    assertEquals(0, listMove(0, all, ListKey.Up, 5))
    assertEquals(9, listMove(9, all, ListKey.Down, 5))
    assertEquals(4, listMove(3, all, ListKey.Down, 5))
    assertEquals(2, listMove(3, all, ListKey.Up, 5))
  }

  @Test
  fun `a disabled row is passed over, and Home and End go to the first and last enabled ones`() {
    val enabled = listOf(false, true, false, true, true, false)
    assertEquals(3, listMove(1, enabled, ListKey.Down, 3))
    assertEquals(1, listMove(3, enabled, ListKey.Up, 3))
    assertEquals(1, listMove(1, enabled, ListKey.Up, 3), "the first enabled row is the top")
    assertEquals(4, listMove(4, enabled, ListKey.Down, 3), "the last enabled row is the end")
    assertEquals(1, listMove(4, enabled, ListKey.Home, 3))
    assertEquals(4, listMove(1, enabled, ListKey.End, 3))
  }

  @Test
  fun `PageUp and PageDown move by a page and stop at the ends`() {
    assertEquals(5, listMove(0, all, ListKey.PageDown, 5))
    assertEquals(9, listMove(7, all, ListKey.PageDown, 5))
    assertEquals(2, listMove(7, all, ListKey.PageUp, 5))
    assertEquals(0, listMove(3, all, ListKey.PageUp, 5))
    // A disabled row where the page lands: the nearest enabled one toward the start row.
    val enabled = listOf(true, true, true, true, true, false, true, true)
    assertEquals(4, listMove(0, enabled, ListKey.PageDown, 5))
    // A page of disabled rows only: on to the next enabled row past it, never stuck.
    val gap = listOf(true, false, false, false, true)
    assertEquals(4, listMove(0, gap, ListKey.PageDown, 3))
    assertEquals(0, listMove(4, gap, ListKey.PageUp, 3))
  }

  @Test
  fun `the first key in a list with no focused row goes to an end, and the other keys move nothing`() {
    assertEquals(0, listMove(-1, all, ListKey.Down, 5))
    assertEquals(9, listMove(-1, all, ListKey.Up, 5))
    assertEquals(3, listMove(3, all, ListKey.Open, 5))
    assertEquals(3, listMove(3, all, ListKey.Left, 5))
    assertEquals(-1, listMove(-1, List(3) { false }, ListKey.Down, 5), "nothing to go to")
  }

  @Test
  fun `typing jumps to the next row that starts with the word, any case, round to the top`() {
    val labels = listOf("Alpha", "beta", "Bravo", "charlie", "Beta two")
    assertEquals(1, typeJump(labels, "b", 0))
    assertEquals(2, typeJump(labels, "B", 2))
    assertEquals(4, typeJump(labels, "be", 2))
    assertEquals(1, typeJump(labels, "be", 5 % labels.size), "round to the top")
    assertEquals(1, typeJump(labels, "b", labels.size), "past the last row is round to the top")
    assertEquals(null, typeJump(labels, "z", 0))
    assertEquals(null, typeJump(labels, "", 0))
    // A disabled row that matches is passed over.
    assertEquals(2, typeJump(labels, "b", 0, enabled = { it != 1 }))
  }

  @Test
  fun `typed letters make one word until a pause of a second`() {
    assertEquals("ab", typedWord("a", 'b', lastAt = 1000, now = 1500))
    assertEquals("b", typedWord("a", 'b', lastAt = 1000, now = 2100))
  }

  @Test
  fun `Left folds an open node or goes to the parent, Right unfolds a closed node or goes to its first child`() {
    val open = TreeNodeView(2, 1, expandable = true, expanded = true, parent = 0, firstChild = 3)
    val closed = TreeNodeView(2, 1, expandable = true, expanded = false, parent = 0, firstChild = null)
    val leaf = TreeNodeView(3, 2, expandable = false, expanded = false, parent = 2, firstChild = null)
    val root = TreeNodeView(0, 0, expandable = true, expanded = false, parent = null, firstChild = null)
    assertEquals(TreeAction.Fold(2), treeKey(open, ListKey.Left))
    assertEquals(TreeAction.Focus(0), treeKey(closed, ListKey.Left))
    assertEquals(TreeAction.Focus(2), treeKey(leaf, ListKey.Left))
    assertEquals(TreeAction.None, treeKey(root, ListKey.Left))
    assertEquals(TreeAction.Unfold(2), treeKey(closed, ListKey.Right))
    assertEquals(TreeAction.Focus(3), treeKey(open, ListKey.Right))
    assertEquals(TreeAction.None, treeKey(leaf, ListKey.Right))
    assertEquals(TreeAction.None, treeKey(open, ListKey.Down))
  }

  @Test
  fun `the shown nodes know their parents and first children`() {
    val nodes = listOf(KitTreeNode("src", 0, true, true), KitTreeNode("j3", 1, true, true), KitTreeNode("A.kt", 2), KitTreeNode("B.kt", 1))
    val views = treeViews(nodes)
    assertEquals(listOf(null, 0, 1, 0), views.map { it.parent })
    assertEquals(listOf(1, 2, null, null), views.map { it.firstChild })
  }

  @Test
  fun `moves act on key down, open on key up, and Shift+F10 or the menu key open the menu`() {
    assertEquals(ListKey.Down, listKeyOf(Key.DirectionDown, KeyEventType.KeyDown, shift = false))
    assertEquals(null, listKeyOf(Key.DirectionDown, KeyEventType.KeyUp, shift = false))
    assertEquals(ListKey.Open, listKeyOf(Key.Enter, KeyEventType.KeyUp, shift = false))
    assertEquals(null, listKeyOf(Key.Enter, KeyEventType.KeyDown, shift = false))
    assertEquals(ListKey.Menu, listKeyOf(Key.F10, KeyEventType.KeyDown, shift = true))
    assertEquals(null, listKeyOf(Key.F10, KeyEventType.KeyDown, shift = false))
    assertEquals(ListKey.Menu, listKeyOf(Key.Menu, KeyEventType.KeyDown, shift = false))
  }

  // --- the focus by key ------------------------------------------------------------------------------------------------

  @Test
  fun `an item added before the focused one keeps the focus on it`() {
    assertEquals(2, refocus(listOf("n", "a", "b", "c"), focusedKey = "b", oldIndex = 1, enabled = { true }))
  }

  @Test
  fun `an item removed before it keeps it`() {
    assertEquals(0, refocus(listOf("b", "c"), focusedKey = "b", oldIndex = 1, enabled = { true }))
  }

  @Test
  fun `the focused item gone goes to the nearest enabled one`() {
    // b was at 1: the item now at its place is the nearest.
    assertEquals(1, refocus(listOf("a", "c", "d"), focusedKey = "b", oldIndex = 1, enabled = { true }))
    // That one is disabled: the one before it.
    assertEquals(0, refocus(listOf("a", "c", "d"), focusedKey = "b", oldIndex = 1, enabled = { it != 1 }))
    // It was the last: the new last.
    assertEquals(1, refocus(listOf("a", "c"), focusedKey = "d", oldIndex = 3, enabled = { true }))
    // Nothing is left that can take it.
    assertEquals(-1, refocus(emptyList(), focusedKey = "d", oldIndex = 3, enabled = { true }))
    assertEquals(-1, refocus(listOf("a"), focusedKey = "d", oldIndex = 0, enabled = { false }))
    // A disabled item that is still there gives it to the nearest enabled one.
    assertEquals(2, refocus(listOf("a", "b", "c"), focusedKey = "b", oldIndex = 1, enabled = { it != 1 && it != 0 }))
  }

  @Test
  fun `no key keeps today's index rule`() {
    assertEquals(1, refocus(listOf("a", "b", "c"), focusedKey = null, oldIndex = 1, enabled = { true }))
    assertEquals(-1, refocus(listOf("a", "b", "c"), focusedKey = null, oldIndex = -1, enabled = { true }))
    // Past the end: the last enabled row, as a list that got shorter does.
    assertEquals(2, refocus(listOf("a", "b", "c"), focusedKey = null, oldIndex = 7, enabled = { true }))
  }
}
