package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class J3PaletteTest {
  @Test
  fun `the dark shades are the values of the boards`() {
    assertEquals(0x7EC482, J3Palette.green.dark)
    assertEquals(0xF08C8C, J3Palette.red.dark)
    assertEquals(0xF2C55C, J3Palette.amber.dark)
    assertEquals(0xA8C4FF, J3Palette.blue.dark)
    assertEquals(0x9DA0A8, J3Palette.dim.dark)
    assertEquals(0x393B40, J3Palette.line.dark)
    assertEquals(0x1E1F22, J3Palette.panel.dark)
    assertEquals(0x2B2D30, J3Palette.hover.dark)
    assertEquals(0x25324D to 0xA8C4FF, J3Palette.markGround.dark to J3Palette.markText.dark)
    // The card of a declared command: ended well, failed, still running.
    assertEquals(listOf(0x5FAD65, 0xE06C6C, 0xE0A84A), listOf(J3Palette.live.dark, J3Palette.ranFailed.dark, J3Palette.ranRunning.dark))
  }

  @Test
  fun `a shade is opaque, in the theme's own shade`() {
    assertEquals(0xFF7EC482, J3Palette.green.argb(dark = true))
    assertEquals(0xFF2E7D32, J3Palette.green.argb(dark = false))
  }
}
