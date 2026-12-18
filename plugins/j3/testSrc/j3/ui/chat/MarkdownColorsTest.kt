package j3.ui.chat

import j3.ui.kit.KitColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkdownColorsTest {
  @Test
  fun `contrast is the ratio the guidelines for readable text define`() {
    assertEquals(21.0, contrast(0x000000, 0xFFFFFF), 0.01)
    assertEquals(21.0, contrast(0xFFFFFF, 0x000000), 0.01)
    assertEquals(1.0, contrast(0x1E1F22, 0x1E1F22), 0.001)
    // Grey on white, as the guidelines give it: #767676 is the lightest grey that passes.
    assertTrue(contrast(0x767676, 0xFFFFFF) in 4.5..4.6)
  }

  @Test
  fun `a quote is in the dim text of the boards with a bar in the line colour, in the dark theme and in the light one`() {
    assertEquals(QuoteColors(text = 0x9EA0A7, bar = 0x4F5156), quoteColors(dark = true))
    assertEquals(QuoteColors(text = KitColor.InkMuted.light, bar = KitColor.BorderStrong.light), quoteColors(dark = false))
  }

  @Test
  fun `the text of a quote can be read on the ground of a panel in both themes`() {
    for (dark in listOf(true, false)) {
      val ground = if (dark) KitColor.SurfaceIsland.dark else KitColor.SurfaceIsland.light
      assertTrue(contrast(quoteColors(dark).text, ground) >= 4.5) { "dark=$dark: ${contrast(quoteColors(dark).text, ground)}" }
      // The bar and the rule are lines, not text: they must be told from the ground.
      assertTrue(contrast(quoteColors(dark).bar, ground) >= 1.5) { "dark=$dark bar: ${contrast(quoteColors(dark).bar, ground)}" }
    }
    // What the renderer gave a quote before: text that nearly vanished on the dark ground.
    assertTrue(contrast(0x656D76, KitColor.SurfaceIsland.dark) < 4.5)
  }
}
