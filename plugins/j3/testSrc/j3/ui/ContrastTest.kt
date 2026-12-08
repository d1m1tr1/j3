package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ContrastTest {
  @Test
  fun `the known exception is white on the accent, in each theme, down to its own ratio`() {
    assertEquals(setOf("main button", "Allow once"), KNOWN_LOW_CONTRAST.map { it.name }.toSet())
    for (known in KNOWN_LOW_CONTRAST) {
      assertEquals(0xFFFFFF to 0x3574F0, known.text to known.ground, known.name)
      // The colours of the entry have the ratio the entry accepts: an entry cannot name a ratio its own colours do not reach.
      assertTrue(contrast(known.text, known.ground) >= known.least, known.name)
      assertTrue(known.least > 4.2 && known.least < TEXT_CONTRAST, known.name)
    }
    assertEquals(listOf(true, false), KNOWN_LOW_CONTRAST.filter { it.name == "Allow once" }.map { it.dark })
  }

  @Test
  fun `an ink is the exception only by its name, its theme, both its colours and its ratio`() {
    val white = Ink("Allow once", 0xFFFFFF, 0x3574F0)
    assertFalse(white.readable)
    assertTrue(acceptedLow(white, dark = true))
    assertTrue(acceptedLow(white, dark = false))
    // Another name, another text colour, another ground: not the exception.
    assertFalse(acceptedLow(white.copy(name = "Deny"), dark = true))
    assertFalse(acceptedLow(white.copy(text = 0xEEEEEE), dark = true))
    assertFalse(acceptedLow(white.copy(ground = 0x4A86F5), dark = true))
    // An entry of the dark theme alone does not hold in the light one.
    val darkOnly = listOf(LowContrast("Allow once", dark = true, text = 0xFFFFFF, ground = 0x3574F0, least = 4.27))
    assertTrue(acceptedLow(white, dark = true, darkOnly))
    assertFalse(acceptedLow(white, dark = false, darkOnly))
    // Under the lowest ratio that is accepted: refused, with the same name and colours.
    assertFalse(acceptedLow(white, dark = true, listOf(LowContrast("Allow once", dark = true, text = 0xFFFFFF, ground = 0x3574F0, least = 4.4))))
  }

  @Test
  fun `the state words of a row read at 4 and a half to 1 on the plain, hover and selection grounds in both themes`() {
    val words = mapOf("green" to J3Palette.stateGreen, "amber" to J3Palette.stateAmber, "red" to J3Palette.stateRed)
    val grounds = mapOf("selection" to J3Palette.selection, "panel" to J3Palette.panel, "hover" to J3Palette.hover)
    for ((word, ink) in words) for ((ground, shade) in grounds) {
      assertTrue(contrast(ink.light, shade.light) >= TEXT_CONTRAST, "$word on $ground, light")
      assertTrue(contrast(ink.dark, shade.dark) >= TEXT_CONTRAST, "$word on $ground, dark")
    }
  }
}
