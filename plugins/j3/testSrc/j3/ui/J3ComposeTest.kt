package j3.ui

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.event.MouseWheelEvent
import javax.swing.JPanel

class J3ComposeTest {
  @Test
  fun `a wheel turn over a surface of j3 never goes on to what the surface stands in`() {
    for (consumed in listOf(true, false)) for (horizontal in listOf(true, false)) assertFalse(wheelLeavesJ3(consumed, horizontal))
  }

  @Test
  fun `a turn of the wheel that nothing inside took ends at the surface, and the tab row above never hears of it`() {
    val tabs = JPanel()
    var heard = 0
    tabs.addMouseWheelListener { heard++ }
    val surface = keepWheel(JPanel())
    val inside = JPanel()
    surface.add(inside)
    tabs.add(surface)
    for (shift in listOf(0, java.awt.event.InputEvent.SHIFT_DOWN_MASK)) {
      val turn = MouseWheelEvent(inside, MouseWheelEvent.MOUSE_WHEEL, 0, shift, 5, 5, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, 1)
      // As the window system hands a turn to a part with no listener of its own: up, to the first part that has one.
      var at: java.awt.Component? = inside
      while (at != null && at.mouseWheelListeners.isEmpty()) at = at.parent
      at!!.mouseWheelListeners.forEach { it.mouseWheelMoved(turn) }
      assertTrue(at === surface)
      assertTrue(turn.isConsumed)
    }
    assertTrue(heard == 0)
  }
}
