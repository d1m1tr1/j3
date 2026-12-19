package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.event.ActionEvent
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import javax.accessibility.AccessibleRole
import javax.accessibility.AccessibleState
import javax.swing.JComponent
import javax.swing.KeyStroke

class J3TabsTest {
  private fun gain(tabs: J3Tabs, cause: FocusEvent.Cause) {
    val event = FocusEvent(tabs, FocusEvent.FOCUS_GAINED, false, null, cause)
    tabs.focusListeners.forEach { it.focusGained(event) }
  }

  @Test
  fun `a panel that takes or restores focus shows only the selected underline until keyboard navigation`() {
    val tabs = J3Tabs {}
    tabs.show(listOf(TabWord("All"), TabWord("Changed", 3)), picked = 0)
    for (cause in listOf(FocusEvent.Cause.UNKNOWN, FocusEvent.Cause.ACTIVATION, FocusEvent.Cause.MOUSE_EVENT, FocusEvent.Cause.ROLLBACK)) {
      gain(tabs, cause)
      assertFalse(tabs.ringWhenFocused(), cause.name)
      press(tabs, KeyEvent.VK_HOME)
      assertTrue(tabs.ringWhenFocused(), "Home shows the ring even on the first tab")
      tabs.focusListeners.forEach { it.focusLost(FocusEvent(tabs, FocusEvent.FOCUS_LOST)) }
    }
  }

  private fun press(tabs: J3Tabs, code: Int) {
    val action = tabs.getActionForKeyStroke(KeyStroke.getKeyStroke(code, 0)) ?: error("no action for the key $code")
    action.actionPerformed(ActionEvent(tabs, ActionEvent.ACTION_PERFORMED, ""))
  }

  @Test
  fun `the row is one tab stop, a list of tabs, each with its name and whether it is the selected one`() {
    val tabs = J3Tabs { }
    tabs.show(listOf(TabWord("All"), TabWord("Changed", 14), TabWord("This thread", enabled = false)), picked = 1)
    assertTrue(tabs.isFocusable)
    assertEquals(0, tabs.componentCount, "the words are drawn, not components: Tab leaves the row in one step")
    val context = tabs.accessibleContext
    assertEquals(AccessibleRole.PAGE_TAB_LIST, context.accessibleRole)
    assertEquals(3, context.accessibleChildrenCount)
    val children = (0 until 3).map { context.getAccessibleChild(it).accessibleContext }
    assertEquals(listOf("All", "Changed, 14", "This thread"), children.map { it.accessibleName })
    assertEquals(listOf(AccessibleRole.PAGE_TAB, AccessibleRole.PAGE_TAB, AccessibleRole.PAGE_TAB), children.map { it.accessibleRole })
    assertEquals(listOf(false, true, false), children.map { it.accessibleStateSet.contains(AccessibleState.SELECTED) })
    assertEquals(listOf(true, true, false), children.map { it.accessibleStateSet.contains(AccessibleState.ENABLED) })
    assertEquals(listOf(0, 1, 2), children.map { it.accessibleIndexInParent })
  }

  @Test
  fun `the arrow keys pick the tab beside the picked one, and stop at the ends and before a tab that is off`() {
    val picks = ArrayList<Int>()
    val tabs = J3Tabs { picks += it }
    tabs.show(listOf(TabWord("All"), TabWord("Changed", 14), TabWord("This thread", enabled = false)), picked = 0)
    press(tabs, KeyEvent.VK_RIGHT)
    assertEquals(listOf(1), picks)
    // The owner says what is picked; the row itself only asks.
    assertEquals(0, tabs.picked)
    tabs.picked = 1
    press(tabs, KeyEvent.VK_RIGHT)
    assertEquals(listOf(1), picks, "the last tab is off: nothing is asked for")
    press(tabs, KeyEvent.VK_LEFT)
    press(tabs, KeyEvent.VK_HOME)
    assertEquals(listOf(1, 0, 0), picks)
    tabs.isEnabled = false
    press(tabs, KeyEvent.VK_LEFT)
    assertEquals(listOf(1, 0, 0), picks)
  }

  @Test
  fun `Codex on fb66bff151 - a tab can be picked through the accessibility interface, by its own action and by the row's selection`() {
    val picks = ArrayList<Int>()
    val tabs = J3Tabs { picks += it }
    tabs.show(listOf(TabWord("All"), TabWord("Changed", 14), TabWord("This thread", enabled = false)), picked = 0)
    val context = tabs.accessibleContext
    val changed = context.getAccessibleChild(1).accessibleContext
    val action = changed.accessibleAction
    assertEquals(1, action?.accessibleActionCount)
    assertTrue(action?.doAccessibleAction(0) == true)
    assertEquals(listOf(1), picks)
    // The picked tab and one that is off take no action; neither does an action that is not there.
    assertFalse(context.getAccessibleChild(0).accessibleContext.accessibleAction?.doAccessibleAction(0) ?: true)
    assertFalse(context.getAccessibleChild(2).accessibleContext.accessibleAction?.doAccessibleAction(0) ?: true)
    assertFalse(action?.doAccessibleAction(1) ?: true)
    assertEquals(listOf(1), picks)
    // The row says which tab is the selected one, and takes a selection as a press.
    val selection = context.accessibleSelection
    assertEquals(1, selection?.accessibleSelectionCount)
    assertTrue(selection?.isAccessibleChildSelected(0) == true)
    selection?.addAccessibleSelection(1)
    selection?.addAccessibleSelection(2)
    assertEquals(listOf(1, 1), picks)
    // A tab has a place on the screen: its bounds are those of its word.
    val bounds = changed.accessibleComponent?.bounds
    assertEquals(tabs.wordWidths()[1], bounds?.width)
    assertEquals(tabs.wordWidths()[0] + tabs.gap(), bounds?.x)
  }

  @Test
  fun `a row is as wide as its words with the kit gap between them, and a click on a word asks for it`() {
    val picks = ArrayList<Int>()
    val tabs = J3Tabs { picks += it }
    tabs.show(listOf(TabWord("All"), TabWord("Changed", 14)), picked = 0)
    val widths = tabs.wordWidths()
    assertEquals(2, widths.size)
    assertEquals(j3.ui.kit.KitSwing.space(16), tabs.gap())
    val type = j3.ui.kit.KitSwingType()
    val body = tabs.getFontMetrics(type.body)
    val count = tabs.getFontMetrics(type.secondary)
    assertEquals(body.stringWidth("Changed") + j3.ui.kit.KitSwing.space(4) + count.stringWidth("14"), widths[1])
    // With the room for the keyboard's ring on each side.
    assertEquals(tabsWidth(widths, tabs.gap()) + 2 * tabs.ringRoom(), tabs.preferredSize.width)
    assertFalse(tabs.preferredSize.height <= 0)
    tabs.clickAt(widths[0] + tabs.gap() + 1)
    assertEquals(listOf(1), picks)
    // Between two words, and on the picked one: nothing.
    tabs.clickAt(widths[0] + 1)
    tabs.clickAt(1)
    assertEquals(listOf(1), picks)
    assertEquals("Changed, 14", (tabs as JComponent).accessibleContext.getAccessibleChild(1).accessibleContext.accessibleName)
  }

  @Test
  fun `P15D - a click leaves no ring round the tab, the keyboard shows the focus ring`() {
    val tabs = J3Tabs {}
    tabs.show(listOf(TabWord("All"), TabWord("Changed", 3)), picked = 0)
    gain(tabs, FocusEvent.Cause.TRAVERSAL_FORWARD)
    assertTrue(tabs.ringWhenFocused())
    // A press of the mouse: the underline alone says which is picked.
    tabs.pressedByPointer()
    assertFalse(tabs.ringWhenFocused())
    // A key moves it: the ring again.
    press(tabs, KeyEvent.VK_RIGHT)
    assertTrue(tabs.ringWhenFocused())
    tabs.pressedByPointer()
    gain(tabs, FocusEvent.Cause.TRAVERSAL_BACKWARD)
    assertTrue(tabs.ringWhenFocused())
    tabs.pressedByPointer()
    tabs.accessibleContext.getAccessibleChild(0).accessibleContext.accessibleComponent!!.requestFocus()
    assertTrue(tabs.ringWhenFocused())
  }
}
