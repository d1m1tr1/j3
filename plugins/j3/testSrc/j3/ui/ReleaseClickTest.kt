package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.event.MouseEvent
import javax.swing.JPanel

/** Item 9: a click that moves a little between press and release still acts, on the row it began on. */
class ReleaseClickTest {
  private val source = JPanel()

  private fun event(id: Int, x: Int, y: Int, clicks: Int = 1) =
    MouseEvent(source, id, 0L, if (id == MouseEvent.MOUSE_PRESSED) MouseEvent.BUTTON1_DOWN_MASK else 0, x, y, clicks, false, MouseEvent.BUTTON1)

  @Test
  fun `a press and a release 2 px apart act, with the click count of the release`() {
    val acted = ArrayList<Pair<String, Int>>()
    val click = ReleaseClick(slop = 4, at = { p -> if (p.y < 20) "row-0" else "row-1" }) { row, clicks -> acted += row to clicks }
    click.mousePressed(event(MouseEvent.MOUSE_PRESSED, 10, 5))
    click.mouseReleased(event(MouseEvent.MOUSE_RELEASED, 12, 5))
    assertEquals(listOf("row-0" to 1), acted)
    // The second click of a double click.
    click.mousePressed(event(MouseEvent.MOUSE_PRESSED, 12, 5, 2))
    click.mouseReleased(event(MouseEvent.MOUSE_RELEASED, 13, 6, 2))
    assertEquals(listOf("row-0" to 1, "row-0" to 2), acted)
  }

  @Test
  fun `a drag past the slop, a release on another row, and a press beside every row do nothing`() {
    val acted = ArrayList<String>()
    val click = ReleaseClick(slop = 4, at = { p -> when { p.x > 300 -> null; p.y < 20 -> "row-0"; else -> "row-1" } }) { row, _ -> acted += row }
    click.mousePressed(event(MouseEvent.MOUSE_PRESSED, 10, 5))
    click.mouseReleased(event(MouseEvent.MOUSE_RELEASED, 20, 5))
    click.mousePressed(event(MouseEvent.MOUSE_PRESSED, 10, 18))
    click.mouseReleased(event(MouseEvent.MOUSE_RELEASED, 10, 21))
    click.mousePressed(event(MouseEvent.MOUSE_PRESSED, 310, 5))
    click.mouseReleased(event(MouseEvent.MOUSE_RELEASED, 310, 5))
    assertEquals(emptyList<String>(), acted)
  }

  @Test
  fun `a re-render between press and release keeps the row, known by its key`() {
    val acted = ArrayList<String>()
    var rows = listOf("README.md", "src/Main.kt")
    val click = ReleaseClick(slop = 4, at = { p -> rows.getOrNull(p.y / 20) }) { row, _ -> acted += row }
    click.mousePressed(event(MouseEvent.MOUSE_PRESSED, 10, 25))
    // The list is built again, with the same rows.
    rows = ArrayList(rows)
    click.mouseReleased(event(MouseEvent.MOUSE_RELEASED, 11, 25))
    assertEquals(listOf("src/Main.kt"), acted)
  }

  @Test
  fun `a click right of the label counts, on its whole width, and only a folder's handle does not`() {
    // A file: anywhere on its row, also far right of its name.
    assertEquals(true, rowTakesClick(folder = false, x = 600, labelLeft = 40))
    assertEquals(true, rowTakesClick(folder = false, x = 5, labelLeft = 40))
    // A folder: its handle, left of its label, is the tree's own.
    assertEquals(false, rowTakesClick(folder = true, x = 30, labelLeft = 40, handle = 16))
    assertEquals(true, rowTakesClick(folder = true, x = 600, labelLeft = 40))
    // Codex: only the handle, not the indent left of it.
    assertEquals(false, rowTakesClick(folder = true, x = 30, labelLeft = 40, handle = 16))
    assertEquals(true, rowTakesClick(folder = true, x = 10, labelLeft = 40, handle = 16))
  }

  @Test
  fun `Codex - a drag past the slop that comes back near the press is no click`() {
    val acted = ArrayList<String>()
    val click = ReleaseClick(slop = 4, at = { "row-0" }) { row, _ -> acted += row }
    click.mousePressed(event(MouseEvent.MOUSE_PRESSED, 10, 5))
    click.mouseDragged(MouseEvent(source, MouseEvent.MOUSE_DRAGGED, 0L, MouseEvent.BUTTON1_DOWN_MASK, 60, 5, 0, false, MouseEvent.NOBUTTON))
    click.mouseReleased(event(MouseEvent.MOUSE_RELEASED, 11, 5))
    assertEquals(emptyList<String>(), acted)
  }

  @Test
  fun `a release with a key that picks several rows is not for the row`() {
    val acted = ArrayList<String>()
    var more = true
    val click = ReleaseClick(slop = 4, at = { "row" }, takes = { !more }) { row, _ -> acted += row }
    for (held in listOf(true, false)) {
      more = held
      click.mousePressed(event(MouseEvent.MOUSE_PRESSED, 10, 5))
      click.mouseReleased(event(MouseEvent.MOUSE_RELEASED, 10, 5))
    }
    assertEquals(listOf("row"), acted)
  }
}
