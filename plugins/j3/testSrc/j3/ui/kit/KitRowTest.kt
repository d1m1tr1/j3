package j3.ui.kit

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import j3.ui.RowFact
import j3.ui.quietRowSaid
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KitRowTest {
  private val dark = kitColors(dark = true)
  private val light = kitColors(dark = false)

  @Test
  fun `a key acts on the row only on its way up, only while the row itself has focus, and only Enter or Space`() {
    for (key in listOf(Key.Enter, Key.NumPadEnter, Key.Spacebar)) {
      assertTrue(rowActs(key, KeyEventType.KeyUp, focused = true), "$key up")
      assertFalse(rowActs(key, KeyEventType.KeyDown, focused = true), "$key down never acts")
      assertFalse(rowActs(key, KeyEventType.KeyUp, focused = false), "$key while a part inside has the focus")
    }
    assertFalse(rowActs(Key.A, KeyEventType.KeyUp, focused = true))
  }

  @Test
  fun `a selected row has the selection, its meta in inkOnSelectionMuted and a state word in ink`() {
    for (colors in listOf(dark, light)) {
      val quiet = rowLook(colors, selected = true, over = false, strong = true, tone = RowFact.QUIET)
      assertEquals(RowLook(colors.selection, colors.ink, colors.inkOnSelectionMuted, colors.inkOnSelectionMuted), quiet)
      for (tone in listOf(RowFact.LIVE, RowFact.ASK, RowFact.FAILED)) {
        assertEquals(colors.ink, rowLook(colors, selected = true, over = true, strong = true, tone = tone).fact, "$tone")
      }
      assertEquals(colors.inkOnSelectionMuted, rowLook(colors, selected = true, over = false, strong = false, tone = RowFact.QUIET).name)
    }
  }

  @Test
  fun `a row under the pointer has the control ground, and the state words keep their colour off the selection`() {
    val look = rowLook(dark, selected = false, over = true, strong = true, tone = RowFact.FAILED)
    assertEquals(dark.surfaceControl, look.ground)
    assertEquals(dark.danger, look.fact)
    assertEquals(dark.inkMuted, look.tail)
    assertEquals(Color.Transparent, rowLook(dark, selected = false, over = false, strong = true, tone = RowFact.QUIET).ground)
    assertEquals(dark.success, rowLook(dark, selected = false, over = false, strong = true, tone = RowFact.LIVE).fact)
    assertEquals(dark.warning, rowLook(dark, selected = false, over = false, strong = true, tone = RowFact.ASK).fact)
  }

  @Test
  fun `in High Contrast a row under the pointer has no ground, its outline says it`() {
    val hc = hcColors(ThemeFiles.resolve("/themes/islands/HighContrast.theme.json"))
    assertEquals(Color.Transparent, rowLook(hc, selected = false, over = true, strong = true, tone = RowFact.QUIET).ground)
    // A list that lost the focus keeps its selection, in High Contrast's inactive selection.
    assertEquals(hc.selectionInactive, rowLook(hc, selected = true, over = false, strong = true, tone = RowFact.QUIET, active = false).ground)
    assertEquals(dark.selection, rowLook(dark, selected = true, over = false, strong = true, tone = RowFact.QUIET, active = false).ground)
  }

  @Test
  fun `the row says one sentence, with expanded or collapsed after the fact`() {
    assertEquals("Documents, 43, expanded", quietRowSaid("Documents", "", "43", expanded = true))
    assertEquals("plan.md, docs, 2 min, collapsed", quietRowSaid("plan.md", "docs", "2 min", expanded = false))
  }

  @Test
  fun `the ring is 2 px, inside a row and out of a button or a toggle`() {
    assertEquals(2, FOCUS_RING)
    assertEquals(-1.0, focusRingInset(FOCUS_OFFSET_ROW))
    assertEquals(2.0, focusRingInset(FOCUS_OFFSET_BUTTON))
    assertEquals(3.0, focusRingInset(FOCUS_OFFSET_TOGGLE))
  }
}
