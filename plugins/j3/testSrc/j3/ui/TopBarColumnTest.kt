package j3.ui

import com.intellij.util.ui.JBUI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.Insets
import javax.swing.JPanel

class TopBarColumnTest {
  /** The middle of the last button's icon from the window's right edge: half of the button and the room after it. */
  private fun gear(column: SideBarColumn, button: Int) = roomAfterLast(column, button) + button / 2.0

  @Test
  fun `the last button of the top bar is in one column with the icons of the side bar`() {
    // What the dev command `top-bar-column` measured of the side bar: j3's own, with names, with names in compact mode.
    val measured = mapOf(
      SideBarColumn(width = 34, left = 2, right = 2, icon = 20) to 17.0,
      SideBarColumn(width = 58, left = 2, right = 6, icon = 20) to 31.0,
      SideBarColumn(width = 58, left = 2, right = 4, icon = 20) to 30.0,
    )
    for ((column, middle) in measured) {
      assertEquals(middle, column.twiceFromRight / 2.0, "$column")
      assertEquals(middle, gear(column, 30), "$column")
    }
  }

  @Test
  fun `the last button follows a side bar that gets another width, other room or another icon`() {
    for (width in 34..100) for (right in 2..6) for (icon in listOf(16, 20, 40)) {
      if (width - 2 - right < icon) continue
      val column = SideBarColumn(width, left = 2, right = right, icon = icon)
      if (column.twiceFromRight < 30) continue
      assertEquals(column.twiceFromRight / 2.0, gear(column, 30), 0.5, "$column")
    }
  }

  @Test
  fun `a side bar narrower than the button leaves no room, and never less`() {
    assertEquals(0, roomAfterLast(SideBarColumn(width = 24, left = 2, right = 2, icon = 16), 30))
  }

  @Test
  fun `the parent themes keep the place that the platform gives`() {
    // The side bar of Islands: 37 wide, 2 and 5 at the sides. The platform keeps 5 after each button.
    assertEquals(5, roomAfterLast(SideBarColumn(width = 37, left = 2, right = 5, icon = 20), 30))
  }

  @Test
  fun `only the room at the right changes, and it is asked at each layout`() {
    var room = 2
    val border = LastButtonBorder(JBUI.Borders.empty(6, 5, 4, 5)) { room }
    assertEquals(Insets(6, 5, 4, 2), border.getBorderInsets(JPanel()))
    room = 16
    assertEquals(Insets(6, 5, 4, 16), border.getBorderInsets(JPanel()))
  }

  @Test
  fun `the dev command runs in a development folder only`() {
    assertEquals(true, j3.dev.devOnlyProblem("top-bar-column after", null, "/home/example") != null)
  }
}
