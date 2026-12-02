package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.event.KeyEvent

class TabsTest {
  @Test
  fun `the tabs are plain words 14 apart, with a 2 px line under the active one and the count at 12 beside its word`() {
    // Board Filters, option A: gap 14; padding 2 above and below; a 2 px line; words at 13, the count at 12.
    assertEquals(TabsLook(gap = 14, padY = 2, line = 2, textSize = 13, countSize = 12, countGap = 4), TABS_LOOK)
  }

  @Test
  fun `the active word is in the text colour over the accent line, the others are dim with no line, and no tab has a ground`() {
    val on = tabLook(selected = true, enabled = true, dark = true)
    assertEquals(TabLook(text = 0xDFE1E5, line = 0x3574F0, count = 0x9DA0A8), on)
    val other = tabLook(selected = false, enabled = true, dark = true)
    assertEquals(TabLook(text = 0x9DA0A8, line = null, count = 0x9DA0A8), other)
    val light = tabLook(selected = true, enabled = true, dark = false)
    assertEquals(TabLook(text = J3Palette.text.light, line = 0x3574F0, count = J3Palette.dim.light), light)
    assertEquals(J3Palette.dim.light, tabLook(selected = false, enabled = true, dark = false).text)
  }

  @Test
  fun `a tab that cannot be picked is quieter than the dim ones and never has the line`() {
    for (dark in listOf(true, false)) {
      val off = tabLook(selected = false, enabled = false, dark = dark)
      assertEquals(if (dark) J3Palette.quiet.dark else J3Palette.quiet.light, off.text)
      assertNull(off.line)
    }
  }

  @Test
  fun `the words of the tabs are readable on the panel in both themes`() {
    for (dark in listOf(true, false)) {
      val inks = tabInks(dark)
      assertEquals(listOf("active tab", "tab", "count of a tab"), inks.map { it.name })
      for (ink in inks) assertTrue(ink.readable, "${if (dark) "dark" else "light"}: ${ink.line()}")
    }
  }

  @Test
  fun `the arrows move to the next tab that can be picked and stop at the ends, Home and End go to the first and the last`() {
    val all = listOf(true, true, true)
    assertEquals(1, tabMove(0, all, TabKey.NEXT))
    assertEquals(2, tabMove(2, all, TabKey.NEXT))
    assertEquals(0, tabMove(0, all, TabKey.PREVIOUS))
    assertEquals(1, tabMove(2, all, TabKey.PREVIOUS))
    assertEquals(0, tabMove(2, all, TabKey.FIRST))
    assertEquals(2, tabMove(0, all, TabKey.LAST))
    // A tab that is off is stepped over; with nothing beyond it the place stays.
    assertEquals(2, tabMove(0, listOf(true, false, true), TabKey.NEXT))
    assertEquals(0, tabMove(0, listOf(true, false), TabKey.NEXT))
    assertEquals(0, tabMove(0, listOf(true, false), TabKey.LAST))
    assertEquals(1, tabMove(2, listOf(false, true, true), TabKey.FIRST))
    // Nothing picked yet: the first that can be, from either side.
    assertEquals(0, tabMove(-1, all, TabKey.NEXT))
    assertEquals(-1, tabMove(-1, emptyList(), TabKey.NEXT))
    assertEquals(0, tabMove(0, listOf(true), TabKey.PREVIOUS))
  }

  @Test
  fun `left and up are the tab before, right and down the one after`() {
    assertEquals(TabKey.PREVIOUS, tabKey(KeyEvent.VK_LEFT))
    assertEquals(TabKey.PREVIOUS, tabKey(KeyEvent.VK_UP))
    assertEquals(TabKey.NEXT, tabKey(KeyEvent.VK_RIGHT))
    assertEquals(TabKey.NEXT, tabKey(KeyEvent.VK_DOWN))
    assertEquals(TabKey.FIRST, tabKey(KeyEvent.VK_HOME))
    assertEquals(TabKey.LAST, tabKey(KeyEvent.VK_END))
    assertNull(tabKey(KeyEvent.VK_ENTER))
  }

  @Test
  fun `a tab is named by its word, and by its count when it has one`() {
    assertEquals("All", tabName(TabWord("All")))
    assertEquals("Changed, 14", tabName(TabWord("Changed", 14)))
    assertEquals("Documents, 0", tabName(TabWord("Documents", 0)))
  }

  @Test
  fun `a click is on the word it falls in, and on nothing between two words`() {
    val widths = listOf(20, 60, 40)
    assertEquals(0, tabAt(0, widths, gap = 14))
    assertEquals(0, tabAt(19, widths, gap = 14))
    assertNull(tabAt(20, widths, gap = 14))
    assertNull(tabAt(33, widths, gap = 14))
    assertEquals(1, tabAt(34, widths, gap = 14))
    assertEquals(2, tabAt(108, widths, gap = 14))
    assertNull(tabAt(148, widths, gap = 14))
    assertNull(tabAt(-1, widths, gap = 14))
    assertEquals(148, tabsWidth(widths, gap = 14))
    assertEquals(0, tabsWidth(emptyList(), gap = 14))
  }

  @Test
  fun `a short fixed set that fits is tabs, anything else a select, and one choice plain text`() {
    assertEquals(Control.TEXT, choiceControl(count = 0, grows = false, fits = true))
    assertEquals(Control.TEXT, choiceControl(count = 1, grows = true, fits = true))
    assertEquals(Control.TABS, choiceControl(count = 2, grows = false, fits = true))
    assertEquals(Control.TABS, choiceControl(count = 4, grows = false, fits = true))
    assertEquals(Control.SELECT, choiceControl(count = 5, grows = false, fits = true))
    assertEquals(Control.SELECT, choiceControl(count = 2, grows = true, fits = true))
    assertEquals(Control.SELECT, choiceControl(count = 3, grows = false, fits = false))
  }

  @Test
  fun `P15D - the ring is drawn only for a row the keyboard reached, 1 px and 3 px away from the word`() {
    assertTrue(tabRing(focused = true, byPointer = false))
    assertFalse(tabRing(focused = true, byPointer = true), "after a click: no box")
    assertFalse(tabRing(focused = false, byPointer = false))
    assertEquals(TabRing(width = 1, offset = 3, corner = 3), TAB_RING)
  }
}
