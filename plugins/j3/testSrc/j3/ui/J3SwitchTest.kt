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
}
