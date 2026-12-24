package j3.ui

import j3.ui.kit.KitColor
import j3.ui.kit.KitMode
import j3.ui.kit.kitRgb
import j3.ui.kit.kitValues
import j3.ui.kit.threadRowLook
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
    for (mode in listOf(KitMode.Dark, KitMode.Light)) {
      val colors = kitValues(mode).colors
      for (tone in RowTone.entries) for ((selected, over) in listOf(false to false, false to true, true to false)) {
        val look = threadRowLook(colors, mode, selected, over, false, false, tone, null, RowTone.Quiet, null)
        val ground = if (look.ground.alpha == 0f) colors.surfaceIsland else look.ground
        assertTrue(contrast(look.word.kitRgb(), ground.kitRgb()) >= TEXT_CONTRAST, "$mode $tone selected=$selected over=$over")
      }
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
  fun `the state words of a subagent read at 4 and a half to 1 on the grounds they stand on`() {
    for (mode in listOf(KitMode.Dark, KitMode.Light)) {
      val colors = kitValues(mode).colors
      for (status in ThreadStatus.entries) for (over in listOf(false, true)) {
        val tone = j3.ui.kit.childTone(status)
        val look = threadRowLook(colors, mode, false, over, true, false, tone, null, RowTone.Quiet, null)
        val ground = if (look.ground.alpha == 0f) colors.surfaceIsland else look.ground
        assertTrue(contrast(look.word.kitRgb(), ground.kitRgb()) >= TEXT_CONTRAST, "$mode $status over=$over")
      }
    }
  }

  @Test
  fun `the state words of a pull request row read at 4 and a half to 1 on the window ground and on the hover ground`() {
    for (dark in listOf(false, true)) {
      fun of(shade: KitColor) = if (dark) shade.dark else shade.light
      for (tone in j3.pulls.PullTone.entries) for ((name, ground) in mapOf("window" to KitColor.SurfaceIsland, "hover" to KitColor.SurfaceControl)) {
        val ink = j3.pulls.pullStateShade(tone)
        assertTrue(contrast(of(ink), of(ground)) >= TEXT_CONTRAST, "$tone on $name, dark=$dark: ${contrast(of(ink), of(ground))}")
      }
    }
  }

  @Test
  fun `all the text of a pull request row reads at 4 and a half to 1 on the window ground and on the hover ground`() {
    // The line under the title, the dot before the link, the link to the thread, and the state words: the title is the theme's own text.
    val texts = mapOf("line" to KitColor.InkMuted, "thread link" to KitColor.Link) + j3.pulls.PullTone.entries.associate { "state $it" to j3.pulls.pullStateShade(it) }
    for (dark in listOf(false, true)) {
      fun of(shade: KitColor) = if (dark) shade.dark else shade.light
      for ((word, ink) in texts) for ((name, ground) in mapOf("window" to KitColor.SurfaceIsland, "hover" to KitColor.SurfaceControl)) {
        assertTrue(contrast(of(ink), of(ground)) >= TEXT_CONTRAST, "$word on $name, dark=$dark: ${contrast(of(ink), of(ground))}")
      }
    }
  }

  @Test
  fun `disabled StatusSurface action button text reads at 4 and a half to 1 on island and frame grounds in both themes`() {
    val token = j3.ui.kit.STATUS_DISABLED_TEXT_COLOR
    assertEquals(KitColor.InkMuted, token)
    for (dark in listOf(false, true)) {
      fun of(shade: KitColor) = if (dark) shade.dark else shade.light
      for ((name, ground) in mapOf("island" to KitColor.SurfaceIsland, "frame" to KitColor.SurfaceFrame)) {
        val ratio = contrast(of(token), of(ground))
        assertTrue(ratio >= TEXT_CONTRAST, "disabled StatusSurface text on $name, dark=$dark: $ratio")
      }
    }
  }
}
