package j3.ui.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KitFieldTest {
  private val themes = listOf(kitColors(dark = true), kitColors(dark = false))

  @Test
  fun `a field has a borderStrong edge, inkSubtle under the pointer, the 2 px ring when focused, border when disabled`() {
    for (c in themes) {
      assertEquals(FieldLook(c.borderStrong, 1, c.ink, c.inkSubtle, null), fieldLook(FieldState.Normal, focused = false, hovered = false, enabled = true, colors = c))
      assertEquals(FieldLook(c.inkSubtle, 1, c.ink, c.inkSubtle, null), fieldLook(FieldState.Normal, false, true, true, c))
      assertEquals(FieldLook(c.focusRing, 2, c.ink, c.inkSubtle, null), fieldLook(FieldState.Normal, true, true, true, c))
      assertEquals(FieldLook(c.border, 1, c.inkSubtle, c.inkSubtle, null), fieldLook(FieldState.Error("x"), true, false, false, c))
    }
  }

  @Test
  fun `an error or a warning has a 2 px edge and a message line in its colour, focused or not`() {
    for (c in themes) {
      for (focused in listOf(true, false)) {
        assertEquals(FieldLook(c.danger, 2, c.ink, c.inkSubtle, c.danger), fieldLook(FieldState.Error("Name taken"), focused, false, true, c))
        assertEquals(FieldLook(c.warning, 2, c.ink, c.inkSubtle, c.warning), fieldLook(FieldState.Warning("Long name"), focused, false, true, c))
      }
    }
    assertEquals(ERROR_ICON, fieldMessageIcon(FieldState.Error("x")))
    assertEquals(WARNING_ICON, fieldMessageIcon(FieldState.Warning("x")))
    assertEquals(null, fieldMessageIcon(FieldState.Normal))
  }

  @Test
  fun `in High Contrast the edge of an error or a warning is the platform's, focused and not, and the message keeps its colour`() {
    val hc = hcColors(ThemeFiles.resolve("/themes/islands/HighContrast.theme.json"))
    fun hex(color: androidx.compose.ui.graphics.Color) = "#%06X".format(color.kitRgb())
    assertEquals("#E6194B", hex(fieldLook(FieldState.Error("x"), focused = true, hovered = false, enabled = true, colors = hc).edge))
    assertEquals("#800002", hex(fieldLook(FieldState.Error("x"), focused = false, hovered = false, enabled = true, colors = hc).edge))
    assertEquals("#F58231", hex(fieldLook(FieldState.Warning("x"), true, false, true, hc).edge))
    assertEquals("#804605", hex(fieldLook(FieldState.Warning("x"), false, false, true, hc).edge))
    assertEquals(hc.danger, fieldLook(FieldState.Error("x"), false, false, true, hc).message)
  }
}
