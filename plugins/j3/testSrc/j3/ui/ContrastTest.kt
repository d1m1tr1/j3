package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ContrastTest {
  @Test
  fun `the known exception is white on the accent, in each theme, down to its own ratio`() {
    assertEquals(setOf("main button", "Allow once", "primary button"), KNOWN_LOW_CONTRAST.map { it.name }.toSet())
    for (known in KNOWN_LOW_CONTRAST) {
      // The kit's primary button is white on the user's accent of its theme; the two older ones on the platform's blue.
      val accent = if (known.name == "primary button" && known.dark) 0x4573E8 else 0x3574F0
      assertEquals(0xFFFFFF to accent, known.text to known.ground, known.name)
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

  @Test
  fun `the letter of the mark on a thread's tab reads at 3 to 1 on its ground in both themes`() {
    for (id in listOf("claude", "codex", "antigravity", "custom-1") + j3.agents.AGENT_CATALOG.map { it.id }) {
      val mark = j3.ui.chat.threadTabMark(id, id, ThreadStatus.IDLE)!!
      for (dark in listOf(false, true)) {
        val letter = ink("tab mark $id", mark.ink, mark.ground, dark, QUIET_CONTRAST)
        assertTrue(letter.readable, letter.line())
      }
    }
  }

  @Test
  fun `the state words of a subagent and the chip of a pull request read at 4 and a half to 1 on the grounds they stand on`() {
    val grounds = mapOf("selection" to J3Palette.selection, "panel" to J3Palette.panel, "hover" to J3Palette.hover)
    for (dark in listOf(false, true)) {
      fun of(shade: Shade) = if (dark) shade.dark else shade.light
      for (status in ThreadStatus.entries) {
        val ink = subagentWordShade(status) ?: continue
        for ((name, ground) in grounds) assertTrue(contrast(of(ink), of(ground)) >= TEXT_CONTRAST, "subagent $status on $name, dark=$dark: ${contrast(of(ink), of(ground))}")
      }
      for (tone in listOf(null) + j3.pulls.PullTone.entries) for (selected in listOf(false, true)) {
        val look = pullChipLook(tone, selected)
        // A chip with a ground of its own is read on it; one without stands on the row.
        val ground = look.ground ?: if (selected) J3Palette.selection else J3Palette.panel
        assertTrue(contrast(of(look.ink), of(ground)) >= TEXT_CONTRAST, "chip $tone selected=$selected, dark=$dark: ${contrast(of(look.ink), of(ground))}")
        // The chip with a ground of its own on a selected row: the ground itself is what the words stand on.
      }
    }
  }

  @Test
  fun `the state words of a pull request row read at 4 and a half to 1 on the window ground and on the hover ground`() {
    for (dark in listOf(false, true)) {
      fun of(shade: Shade) = if (dark) shade.dark else shade.light
      for (tone in j3.pulls.PullTone.entries) for ((name, ground) in mapOf("window" to J3Palette.panel, "hover" to J3Palette.hover)) {
        val ink = j3.pulls.pullStateShade(tone)
        assertTrue(contrast(of(ink), of(ground)) >= TEXT_CONTRAST, "$tone on $name, dark=$dark: ${contrast(of(ink), of(ground))}")
      }
    }
  }

  @Test
  fun `all the text of a pull request row reads at 4 and a half to 1 on the window ground and on the hover ground`() {
    // The line under the title, the dot before the link, the link to the thread, and the state words: the title is the theme's own text.
    val texts = mapOf("line" to J3Palette.soft, "thread link" to J3Palette.blue) + j3.pulls.PullTone.entries.associate { "state $it" to j3.pulls.pullStateShade(it) }
    for (dark in listOf(false, true)) {
      fun of(shade: Shade) = if (dark) shade.dark else shade.light
      for ((word, ink) in texts) for ((name, ground) in mapOf("window" to J3Palette.panel, "hover" to J3Palette.hover)) {
        assertTrue(contrast(of(ink), of(ground)) >= TEXT_CONTRAST, "$word on $name, dark=$dark: ${contrast(of(ink), of(ground))}")
      }
    }
  }
}
