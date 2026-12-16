package j3.ui.kit

import androidx.compose.ui.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KitButtonTest {
  private val themes = listOf(kitColors(dark = true), kitColors(dark = false))
  private val hc = hcColors(ThemeFiles.resolve("/themes/islands/HighContrast.theme.json"))

  @Test
  fun `every kind of button in every state has the colours of the table, in both themes`() {
    for (c in themes) {
      val clear = Color.Transparent
      // Default: a borderStrong edge; surfaceControl under the pointer and pressed.
      assertEquals(PartLook(clear, c.borderStrong, c.ink), buttonLook(ButtonKind.Default, hovered = false, pressed = false, enabled = true, colors = c))
      assertEquals(PartLook(c.surfaceControl, c.borderStrong, c.ink), buttonLook(ButtonKind.Default, hovered = true, pressed = false, enabled = true, colors = c))
      assertEquals(PartLook(c.surfaceControl, c.borderStrong, c.ink), buttonLook(ButtonKind.Default, hovered = false, pressed = true, enabled = true, colors = c))
      // Primary: the accent fill with its own edge and strong words; darker under the pointer.
      assertEquals(PartLook(c.accent, c.accent, c.inkOnAccent, strong = true), buttonLook(ButtonKind.Primary, false, false, true, c))
      assertEquals(PartLook(c.accentHover, c.accentHover, c.inkOnAccent, strong = true), buttonLook(ButtonKind.Primary, true, false, true, c))
      assertEquals(PartLook(c.accentHover, c.accentHover, c.inkOnAccent, strong = true), buttonLook(ButtonKind.Primary, false, true, true, c))
      // Ghost: no edge, inkMuted, ink on surfaceControl under the pointer.
      assertEquals(PartLook(clear, null, c.inkMuted), buttonLook(ButtonKind.Ghost, false, false, true, c))
      assertEquals(PartLook(c.surfaceControl, null, c.ink), buttonLook(ButtonKind.Ghost, true, false, true, c))
      // Disabled: inkSubtle on a border edge, and no hover.
      assertEquals(PartLook(clear, c.border, c.inkSubtle), buttonLook(ButtonKind.Default, true, false, false, c))
      assertEquals(PartLook(clear, null, c.inkSubtle), buttonLook(ButtonKind.Ghost, true, false, false, c))
    }
  }

  @Test
  fun `a disabled primary button looks as a disabled default one`() {
    for (c in themes) {
      assertEquals(buttonLook(ButtonKind.Default, false, false, false, c), buttonLook(ButtonKind.Primary, false, false, false, c))
      assertEquals(buttonLook(ButtonKind.Default, true, true, false, c), buttonLook(ButtonKind.Primary, true, true, false, c))
    }
  }

  @Test
  fun `in High Contrast the pointer draws an outline, no ground`() {
    assertEquals(PartLook(Color.Transparent, hc.hoverOutline, hc.ink), buttonLook(ButtonKind.Default, true, false, true, hc))
    assertEquals(PartLook(Color.Transparent, hc.hoverOutline, hc.ink), iconButtonLook(true, false, true, false, hc))
  }

  @Test
  fun `the round button is an ink disc with a surfaceFrame glyph, and the user's look when disabled`() {
    for (c in themes) {
      assertEquals(PartLook(c.ink, null, c.surfaceFrame), roundLook(enabled = true, colors = c))
      assertEquals(PartLook(c.borderStrong, null, c.surfaceIsland), roundLook(enabled = false, colors = c))
    }
  }

  @Test
  fun `an icon button is inkMuted, ink on surfaceControl under the pointer, ink on a selected row, inkSubtle when disabled`() {
    for (c in themes) {
      assertEquals(PartLook(Color.Transparent, null, c.inkMuted), iconButtonLook(false, false, true, false, c))
      assertEquals(PartLook(c.surfaceControl, null, c.ink), iconButtonLook(true, false, true, false, c))
      assertEquals(PartLook(Color.Transparent, null, c.ink), iconButtonLook(false, false, true, true, c))
      assertEquals(PartLook(Color.Transparent, null, c.inkSubtle), iconButtonLook(true, false, false, false, c))
    }
  }

  @Test
  fun `a menu trigger is ink, surfaceControl under the pointer, selection while open, inkSubtle when disabled`() {
    for (c in themes) {
      assertEquals(PartLook(Color.Transparent, null, c.ink), menuTriggerLook(false, false, true, c))
      assertEquals(PartLook(c.surfaceControl, null, c.ink), menuTriggerLook(true, false, true, c))
      assertEquals(PartLook(c.selection, null, c.ink), menuTriggerLook(true, true, true, c))
      assertEquals(PartLook(Color.Transparent, null, c.inkSubtle), menuTriggerLook(false, true, false, c))
    }
  }

  @Test
  fun `the white words of the primary button read on its hover too`() {
    for (c in themes) assertTrue(j3.ui.contrast(c.inkOnAccent.kitRgb(), buttonLook(ButtonKind.Primary, true, false, true, c).ground.kitRgb()) >= 4.5)
  }

  @Test
  fun `the run glyph is success, white on a primary button, inkSubtle disabled`() {
    for (c in themes) {
      assertEquals(c.success, runGlyphColor(ButtonKind.Default, enabled = true, colors = c))
      assertEquals(c.inkOnAccent, runGlyphColor(ButtonKind.Primary, enabled = true, colors = c))
      assertEquals(c.inkSubtle, runGlyphColor(ButtonKind.Primary, enabled = false, colors = c))
    }
  }

  @Test
  fun `an icon button hovered on a hovered row has the border ground and its ink reads`() {
    for (c in themes) {
      assertEquals(PartLook(c.border, null, c.ink), iconButtonLook(true, false, true, false, c, onHoverGround = true))
      assertEquals(PartLook(c.border, null, c.ink), iconButtonLook(false, true, true, false, c, onHoverGround = true))
      // Not under the pointer, it is as on any row.
      assertEquals(PartLook(Color.Transparent, null, c.inkMuted), iconButtonLook(false, false, true, false, c, onHoverGround = true))
      assertTrue(j3.ui.contrast(c.ink.kitRgb(), c.border.kitRgb()) >= 4.5)
    }
    // High Contrast draws its outline, no ground.
    assertEquals(PartLook(Color.Transparent, hc.hoverOutline, hc.ink), iconButtonLook(true, false, true, false, hc, onHoverGround = true))
  }
}
