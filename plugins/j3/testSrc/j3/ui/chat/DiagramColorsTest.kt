package j3.ui.chat

import j3.diagram.Tone
import j3.ui.QUIET_CONTRAST
import j3.ui.Shade
import j3.ui.TEXT_CONTRAST
import j3.ui.ink
import j3.ui.kit.KitColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagramColorsTest {
  @Test
  fun `the diagram uses kit surfaces and text and keeps the board's arrows and notes`() {
    fun check(tone: Tone, color: KitColor) {
      assertEquals(Shade(color.light, color.dark), toneShade(tone), tone.name)
    }

    check(Tone.GROUND, KitColor.SurfaceIsland)
    check(Tone.TEXT, KitColor.Ink)
    check(Tone.DIM, KitColor.InkMuted)
    check(Tone.NODE, KitColor.SurfaceControl)
    check(Tone.NODE_LINE, KitColor.BorderStrong)
    check(Tone.GROUP, KitColor.SurfaceSunken)
    assertEquals(Shade(0x8A8E96, 0x7C8088), toneShade(Tone.EDGE))
    assertEquals(Shade(0xFFF6D6, 0x3A341F), toneShade(Tone.NOTE))
    assertEquals(Shade(0xE2CF8A, 0x6B5E2E), toneShade(Tone.NOTE_LINE))
  }

  @Test
  fun `labels and arrows are readable in light and dark diagrams`() {
    fun check(mark: Tone, ground: Tone, limit: Double = TEXT_CONTRAST) {
      for (dark in listOf(false, true)) {
        val pair = ink("$mark on $ground", toneShade(mark), toneShade(ground), dark, limit)
        assertTrue(pair.readable, pair.line())
      }
    }

    check(Tone.TEXT, Tone.NODE)
    check(Tone.TEXT, Tone.NOTE)
    for (ground in listOf(Tone.GROUND, Tone.GROUP)) {
      check(Tone.TEXT, ground)
      check(Tone.DIM, ground)
      check(Tone.EDGE, ground, QUIET_CONTRAST)
    }
  }
}
