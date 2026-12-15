package j3.ui.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KitMenuKeysTest {
  private val sub = listOf(MenuRowView(true), MenuRowView(false), MenuRowView(true))
  private val rows = listOf(MenuRowView(true), MenuRowView(false), MenuRowView(true, sub), MenuRowView(true))

  @Test
  fun `Up and Down wrap over the enabled rows`() {
    assertEquals(MenuResult.Move(MenuNav(2)), menuKey(rows, MenuNav(0), MenuKey.Down))
    assertEquals(MenuResult.Move(MenuNav(0)), menuKey(rows, MenuNav(3), MenuKey.Down))
    assertEquals(MenuResult.Move(MenuNav(3)), menuKey(rows, MenuNav(0), MenuKey.Up))
    assertEquals(MenuResult.Move(MenuNav(0)), menuKey(rows, MenuNav(2), MenuKey.Up))
    assertEquals(MenuResult.Move(MenuNav(0)), menuKey(rows, MenuNav(-1), MenuKey.Down))
    assertEquals(MenuResult.Move(MenuNav(3)), menuKey(rows, MenuNav(-1), MenuKey.Up))
    assertEquals(MenuResult.Move(MenuNav(0)), menuKey(rows, MenuNav(3), MenuKey.Home))
    assertEquals(MenuResult.Move(MenuNav(3)), menuKey(rows, MenuNav(0), MenuKey.End))
  }

  @Test
  fun `Right opens a submenu on its first enabled row, does nothing on a row without one, and Left closes it`() {
    assertEquals(MenuResult.Move(MenuNav(2, sub = 2, subFocused = 0)), menuKey(rows, MenuNav(2), MenuKey.Right))
    assertEquals(MenuResult.None, menuKey(rows, MenuNav(0), MenuKey.Right))
    assertEquals(MenuResult.Move(MenuNav(2, sub = 2, subFocused = 2)), menuKey(rows, MenuNav(2, 2, 0), MenuKey.Down))
    assertEquals(MenuResult.Move(MenuNav(2, sub = null, subFocused = -1)), menuKey(rows, MenuNav(2, 2, 0), MenuKey.Left))
  }

  @Test
  fun `Enter runs the focused row, and Escape closes the menu and says the focus goes back`() {
    assertEquals(MenuResult.Run(3, inSub = false), menuKey(rows, MenuNav(3), MenuKey.Enter))
    assertEquals(MenuResult.Run(2, inSub = true), menuKey(rows, MenuNav(2, 2, 2), MenuKey.Enter))
    assertEquals(MenuResult.None, menuKey(rows, MenuNav(1), MenuKey.Enter))
    assertEquals(MenuResult.CloseAndReturnFocus, menuKey(rows, MenuNav(0), MenuKey.Escape))
    // In a submenu Escape closes the submenu first.
    assertEquals(MenuResult.Move(MenuNav(2, null, -1)), menuKey(rows, MenuNav(2, 2, 0), MenuKey.Escape))
  }

  @Test
  fun `a submenu opens level with its row, the separators before it counted`() {
    val groups = listOf(listOf(MenuItem("Open"), MenuItem("Copy")), listOf(MenuItem("New")))
    assertEquals(0, submenuTop(groups, 0, 24))
    assertEquals(48 + MENU_SEPARATOR_H, submenuTop(groups, 2, 24))
  }

  @Test
  fun `typing jumps to a menu row, passing over a disabled one`() {
    val labels = listOf("Open", "Opus (off)", "Rename", "Reveal")
    assertEquals(2, typeJump(labels, "re", 0) { it != 1 })
    assertEquals(3, typeJump(labels, "rev", 0))
    assertEquals(0, typeJump(labels, "op", 1) { it != 1 })
  }

  @Test
  fun `a selected menu row has the selection and its shortcut in inkOnSelectionMuted, a disabled one is inkSubtle`() {
    val c = kitColors(dark = true)
    assertEquals(MenuRowLook(c.selection, c.ink, c.ink, c.inkOnSelectionMuted), menuRowLook(selected = true, enabled = true, colors = c))
    assertEquals(MenuRowLook(androidx.compose.ui.graphics.Color.Transparent, c.ink, c.inkMuted, c.inkMuted), menuRowLook(false, true, c))
    assertEquals(MenuRowLook(androidx.compose.ui.graphics.Color.Transparent, c.inkSubtle, c.inkSubtle, c.inkSubtle), menuRowLook(true, false, c))
  }
}
