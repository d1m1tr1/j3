package j3.ui

import j3.ui.kit.KitColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SelectPopupTest {
  @Test
  fun `only the row under the pointer or the keys is filled - the chosen row has a tick at its end and no ground`() {
    for (dark in listOf(true, false)) {
      val list = selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = dark).list
      assertEquals(PopupRowLook(null, list.text), popupRowLook(chosen = false, under = false, enabled = true, dark = dark))
      assertEquals(PopupRowLook(list.chosenGround, list.chosenText), popupRowLook(chosen = false, under = true, enabled = true, dark = dark))
      // Two rows never look selected: the chosen one is told by its tick alone.
      assertEquals(PopupRowLook(null, list.text), popupRowLook(chosen = true, under = false, enabled = true, dark = dark))
      assertEquals(PopupRowLook(list.chosenGround, list.chosenText), popupRowLook(chosen = true, under = true, enabled = true, dark = dark))
    }
    assertTrue(endTick(multi = false, chosen = true))
    assertFalse(endTick(multi = false, chosen = false))
    // Where several rows can be ticked the tick stands before the words, as it did.
    assertFalse(endTick(multi = true, chosen = true))
  }

  @Test
  fun `the chosen row of a select's list has the tick too, and the row under the keys or the pointer the ground`() {
    val list = selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = true).list
    assertEquals(PopupRowLook(null, list.text), listRowLook(chosen = true, under = false, list))
    assertEquals(PopupRowLook(list.chosenGround, list.chosenText), listRowLook(chosen = true, under = true, list))
    assertEquals(PopupRowLook(list.chosenGround, list.chosenText), listRowLook(chosen = false, under = true, list))
    assertEquals(PopupRowLook(null, list.text), listRowLook(chosen = false, under = false, list))
  }

  @Test
  fun `every row of a menu has the same edge and the same shape, whatever the platform gives it`() {
    assertEquals(MenuLook(padX = 8, padY = 4, rowRadius = 4, linePad = 4, line = 1), MENU_LOOK)
    assertEquals(9, MENU_LOOK.above)
    assertEquals(4, selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = true).list.padding)
    // The picture before a row's words. A list with rows that can be ticked gives the others an empty picture as
    // wide as a tick: that is no picture, and the words of all rows begin at one place.
    assertEquals(RowPicture.NONE, rowPicture(multi = false, chosen = false, toggle = false, own = false, ownEmpty = true))
    assertEquals(RowPicture.NONE, rowPicture(multi = false, chosen = true, toggle = true, own = true, ownEmpty = false))
    assertEquals(RowPicture.NONE, rowPicture(multi = false, chosen = false, toggle = false, own = false, ownEmpty = false))
    assertEquals(RowPicture.OWN, rowPicture(multi = false, chosen = false, toggle = false, own = true, ownEmpty = false))
    // A menu with line icons: each row has its icon, a toggle too; ticks of a list of several still win.
    assertEquals(RowPicture.LINE, rowPicture(multi = false, chosen = true, toggle = true, own = true, ownEmpty = false, line = true))
    assertEquals(RowPicture.LINE, rowPicture(multi = false, chosen = false, toggle = false, own = false, ownEmpty = false, line = true))
    assertEquals(RowPicture.TICK, rowPicture(multi = true, chosen = true, toggle = true, own = false, ownEmpty = false, line = true))
    // Where several rows can be ticked, the tick says which, and the others keep its room.
    assertEquals(RowPicture.TICK, rowPicture(multi = true, chosen = true, toggle = true, own = false, ownEmpty = false))
    assertEquals(RowPicture.TICK_ROOM, rowPicture(multi = true, chosen = false, toggle = true, own = false, ownEmpty = false))
    // Repository group headings show their project dot. Unchecked repositories still align with checked ones.
    assertEquals(RowPicture.OWN, rowPicture(multi = true, chosen = false, toggle = false, own = true, ownEmpty = false))
    assertEquals(RowPicture.TICK_ROOM, rowPicture(multi = true, chosen = false, toggle = false, own = true, ownEmpty = true))
    assertEquals(RowPicture.TICK_ROOM, rowPicture(multi = true, chosen = false, toggle = true, own = true, ownEmpty = false))
    // A cell with a line above its row: the row's ground begins under the line, and ends where the cell ends.
    assertEquals(listOf(7, 22), rowGround(cellHeight = 29, above = 7).toList())
    assertEquals(listOf(0, 22), rowGround(cellHeight = 22, above = 0).toList())
  }

  @Test
  fun `a row that is off has no ground, also under the pointer, and its words are the ones of a control that is off`() {
    for (dark in listOf(true, false)) {
      val off = KitColor.InkSubtle.of(dark)
      assertEquals(PopupRowLook(null, off), popupRowLook(chosen = false, under = true, enabled = false, dark = dark))
      assertEquals(PopupRowLook(null, off), popupRowLook(chosen = true, under = false, enabled = false, dark = dark))
    }
  }

  @Test
  fun `the words of a popup are readable on its ground in both themes`() {
    for (dark in listOf(true, false)) {
      val inks = popupInks(dark)
      for (ink in inks) assertTrue(ink.readable, "${if (dark) "dark" else "light"}: ${ink.line()}")
      assertTrue(inks.map { it.name }.containsAll(listOf("row of a popup", "chosen row of a popup", "row of a popup that is off", "heading in a popup", "key of a row of a popup")), inks.toString())
      assertEquals(TEXT_CONTRAST, inks.first { it.name == "row of a popup that is off" }.limit)
    }
  }

  @Test
  fun `the title of a popup is a heading above its first row, on the ground of the list`() {
    assertEquals(listOf("Repositories"), headingsAbove(index = 0, title = "Repositories", separator = null))
    assertEquals(listOf("Add Project", "Recent"), headingsAbove(index = 0, title = "Add Project", separator = "Recent"))
    assertEquals(emptyList<String>(), headingsAbove(index = 1, title = "Repositories", separator = null))
    assertEquals(listOf("Recent"), headingsAbove(index = 3, title = "Repositories", separator = "Recent"))
    assertEquals(emptyList<String>(), headingsAbove(index = 0, title = null, separator = ""))
    assertEquals(emptyList<String>(), headingsAbove(index = 0, title = " ", separator = null))
  }

  @Test
  fun `a key on a closed select opens its list, at the chosen row, at the first for Home and at the last for End`() {
    assertEquals(2, rowOnOpen(current = 2, count = 5, key = ClosedKey.OPEN))
    assertEquals(2, rowOnOpen(current = 2, count = 5, key = ClosedKey.DOWN))
    assertEquals(2, rowOnOpen(current = 2, count = 5, key = ClosedKey.UP))
    assertEquals(0, rowOnOpen(current = 2, count = 5, key = ClosedKey.HOME))
    assertEquals(4, rowOnOpen(current = 2, count = 5, key = ClosedKey.END))
    // Nothing chosen: the first row, and for Up the last.
    assertEquals(0, rowOnOpen(current = -1, count = 5, key = ClosedKey.DOWN))
    assertEquals(4, rowOnOpen(current = -1, count = 5, key = ClosedKey.UP))
    assertEquals(0, rowOnOpen(current = 9, count = 5, key = ClosedKey.OPEN))
    assertEquals(-1, rowOnOpen(current = 0, count = 0, key = ClosedKey.END))
  }

  @Test
  fun `a letter typed on a closed select opens its list at the row that begins with it, the chosen row first`() {
    val labels = listOf("All changes", "This turn", "This branch", "Uncommitted")
    assertEquals(1, rowOnTyped(labels, 't', current = 0))
    // The chosen row itself when it begins with the letter.
    assertEquals(2, rowOnTyped(labels, 'T', current = 2))
    assertEquals(3, rowOnTyped(labels, 'u', current = 2))
    // No row begins with it: the list opens where it would have.
    assertEquals(2, rowOnTyped(labels, 'x', current = 2))
    assertEquals(0, rowOnTyped(labels, 'x', current = -1))
    assertEquals(-1, rowOnTyped(emptyList(), 'x', current = 0))
  }

  @Test
  fun `the keys of a closed select are Enter, Space, the arrows, Home and End`() {
    assertEquals(ClosedKey.OPEN, closedKey(java.awt.event.KeyEvent.VK_ENTER))
    assertEquals(ClosedKey.OPEN, closedKey(java.awt.event.KeyEvent.VK_SPACE))
    assertEquals(ClosedKey.DOWN, closedKey(java.awt.event.KeyEvent.VK_DOWN))
    assertEquals(ClosedKey.UP, closedKey(java.awt.event.KeyEvent.VK_UP))
    assertEquals(ClosedKey.HOME, closedKey(java.awt.event.KeyEvent.VK_HOME))
    assertEquals(ClosedKey.END, closedKey(java.awt.event.KeyEvent.VK_END))
    assertNull(closedKey(java.awt.event.KeyEvent.VK_TAB))
    assertNull(closedKey(java.awt.event.KeyEvent.VK_ESCAPE))
  }

  @Test
  fun `how the next list opens is taken once`() {
    val opening = Opening()
    assertNull(opening.take())
    opening.next = OpenHow(ClosedKey.END, null)
    assertEquals(OpenHow(ClosedKey.END, null), opening.take())
    assertNull(opening.take())
  }

  @Test
  fun `what stands above a row of a popup is no row - a click on a heading or on the line chooses nothing`() {
    assertTrue(aboveRow(y = 0, above = 19))
    assertTrue(aboveRow(y = 18, above = 19))
    assertEquals(false, aboveRow(y = 19, above = 19))
    assertEquals(false, aboveRow(y = 30, above = 19))
    // A row with nothing above it is a row from its top.
    assertEquals(false, aboveRow(y = 0, above = 0))
    assertEquals(false, aboveRow(y = -1, above = 19))
  }

  @Test
  fun `a row says under the pointer why it is off, and an action that says nothing has no words`() {
    val off = object : RowTip { override val tip: String? = "This file has no text to edit." }
    assertEquals("This file has no text to edit.", rowTipOf(off))
    assertNull(rowTipOf(object : RowTip { override val tip: String? = "" }))
    assertNull(rowTipOf(object : RowTip { override val tip: String? = null }))
    assertNull(rowTipOf("an action of the platform"))
  }
}
