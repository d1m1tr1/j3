package j3.ui.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KitTabsTest {
  @Test
  fun `tabs that do not fit go to the menu, and the open tab always stays in sight`() {
    val widths = listOf(100, 100, 100, 100, 100)
    val shown = editorTabsShown(widths, gap = 4, room = 330, more = 28, open = 4)
    assertTrue(4 in shown, "$shown")
    assertTrue(shown.size < widths.size)
    assertEquals(widths.indices.toList(), editorTabsShown(widths, 4, 1000, 28, open = 2))
  }

  @Test
  fun `the open tab is ink over the accentText line, the others inkMuted`() {
    val c = kitColors(dark = true)
    assertEquals(TabLook(c.ink, c.accentText), kitTabLook(open = true, colors = c))
    assertEquals(TabLook(c.inkMuted, null), kitTabLook(open = false, colors = c))
  }

  @Test
  fun `an island tab says its name, its count and whether it is chosen`() {
    assertEquals("Changed, 190, selected", islandTabSaid(IslandTab("Changed", 190), chosen = true))
    assertEquals("All", islandTabSaid(IslandTab("All"), chosen = false))
  }

  @Test
  fun `a tool button is inkMuted, ink on surfaceControl under the pointer, ink on selection while its window is open`() {
    val c = kitColors(dark = false)
    assertEquals(PartLook(androidx.compose.ui.graphics.Color.Transparent, null, c.inkMuted), toolButtonLook(open = false, hovered = false, colors = c))
    assertEquals(PartLook(c.surfaceControl, null, c.ink), toolButtonLook(false, true, c))
    assertEquals(PartLook(c.selection, null, c.ink), toolButtonLook(true, true, c))
  }

  @Test
  fun `a thread tab says its state with its name`() {
    assertEquals("working to 0.2.0, Working", editorTabSaid(EditorTab("working to 0.2.0", EditorTabKind.Thread(DotState.Working))))
    assertEquals("DECISIONS.md", editorTabSaid(EditorTab("DECISIONS.md", EditorTabKind.Document(true))))
  }
}
