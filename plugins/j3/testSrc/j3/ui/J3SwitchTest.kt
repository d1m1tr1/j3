package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.accessibility.AccessibleState

class J3SwitchTest {
  @Test
  fun `the switch of the board is 28 by 16, a toggle named by its setting, and a click turns it and says so`() {
    val turned = ArrayList<Boolean>()
    val switch = J3Switch("Start in Plan") { turned += it }
    // At the scale of the screen: 28 by 16 at 100%.
    assertEquals(28 * switch.preferredSize.height, 16 * switch.preferredSize.width)
    assertTrue(switch.preferredSize.height >= 16)
    assertEquals("", switch.text, "the switch draws no words: its label is the row's")
    assertEquals("Start in Plan", switch.accessibleContext.accessibleName)
    assertTrue(switch.isFocusable)
    assertFalse(switch.isSelected)
    switch.doClick()
    assertTrue(switch.isSelected)
    assertTrue(switch.accessibleContext.accessibleStateSet.contains(AccessibleState.CHECKED))
    assertEquals(listOf(true), turned)
    // Set by its owner: no word back to the owner.
    switch.on = false
    assertFalse(switch.isSelected)
    assertEquals(listOf(true), turned)
    // Off when the setting does not apply: a click does nothing.
    switch.isEnabled = false
    switch.doClick()
    assertFalse(switch.isSelected)
    assertEquals(listOf(true), turned)
  }

  @Test
  fun `the focus ring stays inside the switch at every scale`() {
    // Codex on ca92015a4c: a stroke of 2 at 200% must not be cut at the top and left.
    for (stroke in listOf(1f, 2f, 3f)) {
      val ring = focusRing(0, 0, 56, 32, stroke)
      assertTrue(ring.x - stroke / 2 >= 0f && ring.y - stroke / 2 >= 0f, "stroke $stroke")
      assertTrue(ring.x + ring.width + stroke / 2 <= 56f && ring.y + ring.height + stroke / 2 <= 32f, "stroke $stroke")
    }
  }
}
