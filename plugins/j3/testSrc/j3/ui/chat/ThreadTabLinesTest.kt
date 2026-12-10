package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.awt.Rectangle

class ThreadTabLinesTest {
  private val row = Rectangle(300, 40, 600, 42)

  @Test
  fun `the line stands at the foot of a tab that is in the row`() {
    assertEquals(Rectangle(310, 80, 113, 2), tabLineIn(Rectangle(310, 40, 113, 42), row, 2))
  }

  @Test
  fun `a tab that is half out of the row has the part of the line that is in the row`() {
    assertEquals(Rectangle(300, 80, 50, 2), tabLineIn(Rectangle(237, 40, 113, 42), row, 2))
    assertEquals(Rectangle(850, 80, 50, 2), tabLineIn(Rectangle(850, 40, 113, 42), row, 2))
  }

  @Test
  fun `a tab that is left of the row has no line`() {
    // The report: a line stood 225 to the left, over the head of a tool window.
    assertNull(tabLineIn(Rectangle(85, 40, 113, 42), row, 2))
  }

  @Test
  fun `a tab above the row or below it has no line`() {
    assertNull(tabLineIn(Rectangle(310, 0, 113, 40), row, 2))
    assertNull(tabLineIn(Rectangle(310, 84, 113, 42), row, 2))
  }

  @Test
  fun `a row or a tab with no size has no line`() {
    assertNull(tabLineIn(Rectangle(310, 40, 113, 42), Rectangle(300, 40, 0, 42), 2))
    assertNull(tabLineIn(Rectangle(310, 40, 0, 42), row, 2))
    assertNull(tabLineIn(Rectangle(310, 40, 113, 42), row, 0))
  }

  @Test
  fun `the editor area asks for a paint of the whole window when its place or its size changes`() {
    assertEquals(false, editorsMoved(Rectangle(300, 40, 600, 900), Rectangle(300, 40, 600, 900)))
    assertEquals(true, editorsMoved(Rectangle(41, 40, 859, 900), Rectangle(300, 40, 600, 900)))
    assertEquals(true, editorsMoved(Rectangle(300, 40, 600, 900), Rectangle(300, 40, 480, 900)))
    assertEquals(true, editorsMoved(null, Rectangle(300, 40, 600, 900)))
  }

  @Test
  fun `only a row of tabs inside the editor area that is painted over has lines`() {
    // The tabs of an editor window that stands apart are in another window: a line of theirs must not be drawn here.
    val area = javax.swing.JPanel()
    val inside = javax.swing.JPanel().also { row -> area.add(javax.swing.JPanel().also { it.add(row) }) }
    val apart = javax.swing.JPanel().also { row -> javax.swing.JPanel().add(row) }
    assertEquals(true, tabsIn(inside, area))
    assertEquals(false, tabsIn(apart, area))
    assertEquals(false, tabsIn(area, inside))
  }
}
