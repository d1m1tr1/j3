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

  /**
   * A Compose panel has no layout of its own, so once it is out of its window (a tab that is not shown) it gives
   * the size it last had as its least size. The tabs of an editor window take the largest least size of all their
   * tabs, and a split then gives the halves by those sizes: the new half gets what is left.
   */
  @Test
  fun `a Compose surface of j3 that had the whole window asks for no room when it is out of it`() {
    javax.swing.SwingUtilities.invokeAndWait {
      fun held(surface: javax.swing.JComponent): javax.swing.JComponent {
        surface.setBounds(0, 0, 1200, 800)
        surface.doLayout()
        return surface
      }
      fun compose() = JPanel(java.awt.BorderLayout()).apply { add(androidx.compose.ui.awt.ComposePanel(), java.awt.BorderLayout.CENTER) }
      val bare = held(compose())
      assertTrue(bare.minimumSize.width >= 1200, "the fault this guards against: ${bare.minimumSize}")
      val surface = held(j3Surface(compose()))
      assertTrue(surface.minimumSize.width <= 4 && surface.minimumSize.height <= 4, "least size ${surface.minimumSize}")
      assertTrue(surface.preferredSize == bare.preferredSize, "the size it wants is its own: ${surface.preferredSize} against ${bare.preferredSize}")
    }
  }
}
