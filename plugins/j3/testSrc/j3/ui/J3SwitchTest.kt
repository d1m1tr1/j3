package j3.ui

import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.accessibility.AccessibleState

class J3SwitchTest {
  @Test
  fun `the kit switch has a name and a click turns it and says so`() {
    val turned = ArrayList<Boolean>()
    val switch = J3Switch("Start in Plan") { turned += it }
    val room = 2 * KitSwing.space(4)
    assertEquals(KitSwing.space(36) + room, switch.preferredSize.width)
    assertEquals(KitSwing.space(20) + room, switch.preferredSize.height)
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

  @Test
  fun `the switch draws the kit track and thumb for off, on and disabled`() {
    val switch = J3Switch("Plan") {}
    switch.size = switch.preferredSize
    val image = java.awt.image.BufferedImage(switch.width, switch.height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
    fun check(track: KitColor, thumb: KitColor) {
      val graphics = image.createGraphics()
      try {
        switch.paint(graphics)
      }
      finally {
        graphics.dispose()
      }
      val x = KitSwing.space(4) + KitSwing.space(2) + KitSwing.space(16) / 2
      assertEquals(KitSwing.color(track).rgb, image.getRGB(if (switch.on) x else switch.width - x, switch.height / 2))
      assertEquals(KitSwing.color(thumb).rgb, image.getRGB(if (switch.on) switch.width - x else x, switch.height / 2))
    }
    check(KitColor.BorderStrong, KitColor.Ink)
    switch.on = true
    check(KitColor.Accent, KitColor.InkOnAccent)
    switch.isEnabled = false
    check(KitColor.Border, KitColor.InkSubtle)
  }
}
