package j3.ui

import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class J3PaletteTest {
  @Test
  fun `the Swing controls use the same colour as the kit in the active theme`() {
    val dark = !com.intellij.ui.JBColor.isBright()
    for (token in KitColor.entries) {
      assertEquals(token.of(dark), KitSwing.color(token).rgb and 0xFFFFFF, token.name)
    }
  }

  @Test
  fun `a shade is opaque in both themes`() {
    val token = KitColor.Success
    val shade = Shade(token.light, token.dark)
    assertEquals(0xFF8EC288, shade.argb(dark = true))
    assertEquals(0xFF1F7A35, shade.argb(dark = false))
  }
}
