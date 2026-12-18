package j3.ui

import j3.ui.kit.KitColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SelectTest {
  @Test
  fun `both picker themes use the popup surface and keep the saved choice separate from focus`() {
    for (dark in listOf(false, true)) {
      val look = selectLook(focused = true, open = true, enabled = true, placeholder = false, dark = dark)
      assertEquals(KitColor.FocusRing.of(dark), look.ring)
      assertEquals(KitColor.SurfaceIsland.of(dark), look.list.ground)
      assertEquals(KitColor.Border.of(dark), look.list.line)
      assertNull(listRowLook(chosen = true, under = false, look.list).ground)
      assertEquals(KitColor.Selection.of(dark), listRowLook(chosen = false, under = true, look.list).ground)
      assertEquals(KitColor.InkOnSelectionMuted.of(dark), popupHint(enabled = true, selected = true).of(dark))
      assertEquals(KitColor.InkSubtle.of(dark), popupHint(enabled = false, selected = true).of(dark))
    }
  }

  @Test
  fun `the field is its value and a chevron - no ground and no outline, closed or open`() {
    for (open in listOf(false, true)) for (dark in listOf(false, true)) {
      val look = selectLook(focused = false, open = open, enabled = true, placeholder = false, dark = dark)
      assertNull(look.ground)
      assertNull(look.line)
      assertNull(look.ring)
    }
    val look = selectLook(focused = false, open = false, enabled = true, placeholder = false, dark = true)
    assertEquals(KitColor.Ink.dark, look.text)
    assertEquals(KitColor.InkMuted.dark, look.chevron)
    assertEquals(6, look.radius)
    // Room for the ring of the keyboard round the words; the chevron stands right after them.
    assertEquals(SelectPadding(start = 6, end = 6, vertical = 3), look.padding)
  }

  @Test
  fun `keyboard focus draws a 2 px accent ring, the one outline a select ever has`() {
    val focused = selectLook(focused = true, open = false, enabled = true, placeholder = false, dark = true)
    assertEquals(KitColor.FocusRing.dark, focused.ring)
    assertEquals(2, focused.ringWidth)
    assertNull(focused.line)
  }

  @Test
  fun `a placeholder is dim and a disabled select is quiet and has no ring`() {
    val placeholder = selectLook(focused = false, open = false, enabled = true, placeholder = true, dark = true)
    assertEquals(KitColor.InkMuted.dark, placeholder.text)
    val off = selectLook(focused = true, open = true, enabled = false, placeholder = false, dark = true)
    assertNull(off.ring)
    assertEquals(KitColor.InkSubtle.dark, off.text)
    assertNull(off.line)
    assertNull(off.ground)
  }

  @Test
  fun `the list is a rounded popup with rounded rows, the chosen row filled, at the field's width or wider`() {
    val list = selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = true).list
    assertEquals(8, list.radius)
    assertEquals(4, list.padding)
    assertEquals(4, list.rowRadius)
    assertEquals(KitColor.Selection.dark, list.chosenGround)
    assertEquals(KitColor.SurfaceControl.dark, list.hoverGround)
    assertEquals(120, popupWidth(field = 120, content = 80))
    assertEquals(200, popupWidth(field = 120, content = 200))
    assertNotNull(list.ground)
  }

  @Test
  fun `value, placeholder and disabled text are readable on the field in both themes`() {
    for (dark in listOf(true, false)) {
      for (ink in selectInks(dark)) assertTrue(ink.readable, "${if (dark) "dark" else "light"}: ${ink.line()}")
      val names = selectInks(dark).map { it.name }
      assertTrue(names.containsAll(listOf("select value", "select placeholder", "select that is off", "chosen row of a select")), names.toString())
      assertEquals(QUIET_CONTRAST, selectInks(dark).first { it.name == "select placeholder" }.limit)
      assertEquals(TEXT_CONTRAST, selectInks(dark).first { it.name == "select that is off" }.limit)
    }
  }

  @Test
  fun `arrow keys move in the list and stop at its ends`() {
    assertEquals(1, listMove(0, 3, ListKey.DOWN))
    assertEquals(2, listMove(2, 3, ListKey.DOWN))
    assertEquals(0, listMove(0, 3, ListKey.UP))
    assertEquals(0, listMove(2, 3, ListKey.HOME))
    assertEquals(2, listMove(0, 3, ListKey.END))
    // Nothing picked yet: Down goes to the first row.
    assertEquals(0, listMove(-1, 3, ListKey.DOWN))
    assertEquals(-1, listMove(0, 0, ListKey.DOWN))
  }

  @Test
  fun `typing finds the next row that begins with what was typed, round the end`() {
    val labels = listOf("main", "j3/paste-fix", "j3/drop", "master")
    assertEquals(1, typeToFind(labels, "j", from = 0))
    assertEquals(2, typeToFind(labels, "j", from = 1))
    assertEquals(1, typeToFind(labels, "j", from = 2))
    assertEquals(3, typeToFind(labels, "MAS", from = 0))
    assertEquals(-1, typeToFind(labels, "x", from = 0))
  }

  @Test
  fun `a letter typed within 700 ms goes on with the word, and a later one starts a new word`() {
    assertEquals("j", typedWord("", typedAt = 0, letter = 'j', now = 10_000))
    assertEquals("j3", typedWord("j", typedAt = 10_000, letter = '3', now = 10_699))
    assertEquals("3", typedWord("j", typedAt = 10_000, letter = '3', now = 10_700))
    assertEquals("m", typedWord("j3/", typedAt = 10_000, letter = 'm', now = 12_000))
    // A clock that went back is a pause.
    assertEquals("m", typedWord("j", typedAt = 10_000, letter = 'm', now = 9_000))
  }

  @Test
  fun `the letter that opened a closed select is the start of the word typed in its list`() {
    val labels = listOf("main", "j3/paste-fix", "j3/drop", "master", "jam")
    // `j` on the closed select opened the list at the first `j`; `a` typed soon after finds `jam`, not `main`.
    val at = rowOnTyped(labels, 'j', current = 0)
    assertEquals(1, at)
    val word = typedWord("j", typedAt = 5_000, letter = 'a', now = 5_300)
    assertEquals("ja", word)
    assertEquals(4, typeToFind(labels, word, from = at - 1))
  }
}
