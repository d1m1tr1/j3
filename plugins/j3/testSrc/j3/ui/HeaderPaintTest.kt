package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color

class HeaderPaintTest {
  /** What the theme says of the panel, which the header falls back to where it says nothing. */
  private val panel = HeaderPaint(
    dark = true,
    foreground = Color(0xDFE1E5),
    dim = Color(0x9DA0A8),
    hover = Color(0x2B2D30),
    pillGround = Color(0x1E1F22),
  )

  private fun keys(vararg pairs: Pair<String, Int>): (String) -> Color? = pairs.associate { (key, rgb) -> key to Color(rgb) }::get

  @Test
  fun `a light header has the header's dark words, its hover and its pill ground, and is not dark`() {
    // The light theme with a light header: Gray13 ground, Gray1 words.
    val keys = keys(
      "MainToolbar.background" to 0xF7F8FA,
      "MainToolbar.foreground" to 0x000000,
      "MainToolbar.Icon.hoverBackground" to 0xEBECF0,
      "MainToolbar.Dropdown.background" to 0xF7F8FA,
    )
    val paint = headerPaint(keys, panel)
    assertEquals(false, paint.dark)
    assertEquals(Color(0x000000), paint.foreground)
    assertEquals(Color(0xEBECF0), paint.hover)
    assertEquals(Color(0xF7F8FA), paint.pillGround)
    // On a header as light as the panel, the panel's dimmer words fit; on a dark panel they lie between the header's words and its ground.
    assertEquals(Color(0x6C707E), headerPaint(keys, panel.copy(dark = false, dim = Color(0x6C707E))).dim)
    assertTrue(paint.dim.red in 0x40..0xC0, "dim: ${paint.dim}")
  }

  @Test
  fun `a dark theme whose header names its words keeps the panel's dimmer words`() {
    val paint = headerPaint(keys("MainToolbar.background" to 0x131416, "MainToolbar.foreground" to 0xDFE1E5), panel)
    assertEquals(panel.dim, paint.dim)
    assertEquals(Color(0xDFE1E5), paint.foreground)
  }

  @Test
  fun `a dark header in a light theme has light words, whatever the panel's words are`() {
    val lightPanel = panel.copy(dark = false, foreground = Color(0x000000), dim = Color(0x6C707E), hover = Color(0xDFE1E5), pillGround = Color(0xFFFFFF))
    val paint = headerPaint(keys(
      "MainToolbar.background" to 0x27282E,
      "MainToolbar.foreground" to 0xDFE1E5,
      "MainToolbar.Icon.hoverBackground" to 0x393B40,
      "MainToolbar.Dropdown.background" to 0x27282E,
    ), lightPanel)
    assertEquals(true, paint.dark)
    assertEquals(Color(0xDFE1E5), paint.foreground)
    assertEquals(Color(0x27282E), paint.pillGround)
    assertTrue(paint.dim.red > 0x60, "dim: ${paint.dim}")
  }

  @Test
  fun `a theme whose header has a ground only keeps the panel's colours, so j3 Dark is drawn as before`() {
    val paint = headerPaint(keys("MainToolbar.background" to 0x131416), panel)
    assertEquals(panel, paint)
  }

  @Test
  fun `a header the theme says nothing of is as dark as the panel`() {
    assertEquals(panel, headerPaint({ null }, panel))
    assertEquals(false, headerPaint({ null }, panel.copy(dark = false)).dark)
  }

  @Test
  fun `the colours of the boards take the shade of the header, not of the theme`() {
    assertEquals(Color(0xEBC76D), headerShade(j3.ui.kit.KitColor.Warning, dark = true))
    assertEquals(Color(0x8F5C00), headerShade(j3.ui.kit.KitColor.Warning, dark = false))
  }
}
