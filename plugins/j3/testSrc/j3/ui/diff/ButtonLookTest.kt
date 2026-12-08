package j3.ui.diff

import j3.ui.J3Palette
import j3.ui.chat.contrast
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ButtonLookTest {
  private fun panel(dark: Boolean) = if (dark) J3Palette.panel.dark else J3Palette.panel.light

  @Test
  fun `the words of a disabled button are readable on the panel, and dimmer than those of an enabled one`() {
    for (dark in listOf(true, false)) for (main in listOf(true, false)) for (on in listOf(true, false)) {
      val off = buttonLook(main, on, enabled = false, hover = false, dark = dark)
      val plain = buttonLook(main = false, on = false, enabled = true, hover = false, dark = dark)
      assertTrue(contrast(off.text, panel(dark)) >= 4.5, "dark=$dark main=$main on=$on: ${contrast(off.text, panel(dark))}")
      assertTrue(contrast(off.text, panel(dark)) < contrast(plain.text, panel(dark)), "dark=$dark: not dimmer")
    }
  }

  @Test
  fun `a disabled button has no fill, also the main one, and no hover`() {
    for (dark in listOf(true, false)) for (main in listOf(true, false)) for (on in listOf(true, false)) for (hover in listOf(true, false)) {
      assertNull(buttonLook(main, on, enabled = false, hover = hover, dark = dark).ground)
    }
    assertEquals(ButtonLook(null, 0x393B40, 0x868A91), buttonLook(main = true, on = false, enabled = false, hover = false, dark = true))
    assertEquals(ButtonLook(null, 0xC9CCD6, 0x666A78), buttonLook(main = true, on = false, enabled = false, hover = false, dark = false))
  }

  @Test
  fun `an enabled button looks as it did`() {
    // Dark.
    assertEquals(ButtonLook(0x3574F0, 0x3574F0, 0xFFFFFF), buttonLook(main = true, on = false, enabled = true, hover = false, dark = true))
    // The main button under the pointer is darker: its words are not harder to read there.
    assertEquals(ButtonLook(0x2E66D4, 0x2E66D4, 0xFFFFFF), buttonLook(main = true, on = true, enabled = true, hover = true, dark = true))
    assertEquals(ButtonLook(null, 0x4E5157, 0xDFE1E5), buttonLook(main = false, on = false, enabled = true, hover = false, dark = true))
    assertEquals(ButtonLook(0x2B2D30, 0x4E5157, 0xDFE1E5), buttonLook(main = false, on = false, enabled = true, hover = true, dark = true))
    assertEquals(ButtonLook(0x2E436E, 0x4E5157, 0xDFE1E5), buttonLook(main = false, on = true, enabled = true, hover = true, dark = true))
    // Light.
    assertEquals(ButtonLook(0x3574F0, 0x3574F0, 0xFFFFFF), buttonLook(main = true, on = false, enabled = true, hover = false, dark = false))
    assertEquals(ButtonLook(null, 0xB4B8BF, 0x000000), buttonLook(main = false, on = false, enabled = true, hover = false, dark = false))
    assertEquals(ButtonLook(0xEBECF0, 0xB4B8BF, 0x000000), buttonLook(main = false, on = false, enabled = true, hover = true, dark = false))
    assertEquals(ButtonLook(0xD4E2FF, 0xB4B8BF, 0x000000), buttonLook(main = false, on = true, enabled = true, hover = false, dark = false))
  }

  @Test
  fun `the words of a disabled button are readable in the box of a comment too`() {
    for (dark in listOf(true, false)) {
      val ground = if (dark) J3Palette.commentGround.dark else J3Palette.commentGround.light
      val off = buttonLook(main = true, on = false, enabled = false, hover = false, dark = dark)
      assertTrue(contrast(off.text, ground) >= 4.5, "dark=$dark: ${contrast(off.text, ground)}")
    }
  }

  @Test
  fun `words that are wider than their button end in dots, and never spill over it`() {
    val measure = { text: String -> text.length * 10 }
    assertEquals("Merge into main", clipped("Merge into main", 150, measure))
    assertEquals("Merge into ma…", clipped("Merge into main", 149, measure))
    assertEquals("Mer…", clipped("Merge into main", 40, measure))
    assertEquals("…", clipped("Merge into main", 10, measure))
    assertEquals("", clipped("Merge into main", 5, measure))
    assertEquals("", clipped("", 100, measure))
  }

  @Test
  fun `words are cut between whole characters, never inside an emoji or between a letter and its accent`() {
    val measure = { text: String -> text.length * 10 }
    // The thumb with a skin tone is four UTF-16 units; 60 would end in the middle of it.
    assertEquals("ab…", clipped("ab\uD83D\uDC4D\uD83C\uDFFDcd", 60, measure))
    assertEquals("ab\uD83D\uDC4D\uD83C\uDFFD…", clipped("ab\uD83D\uDC4D\uD83C\uDFFDcd", 70, measure))
    // An e and its accent are one character.
    assertEquals("a…", clipped("ae\u0301fg", 30, measure))
  }

  @Test
  fun `the words of every button are readable in each of its states, in the dark and in the light`() {
    for (dark in listOf(true, false)) {
      val inks = buttonInks(dark)
      // White on the accent is as the boards draw the main button: known, and said in the states sheet.
      assertEquals(listOf("main button"), inks.filter { !it.readable }.map { it.name }, "dark=$dark " + inks.filter { !it.readable }.joinToString { it.line() })
      assertTrue(inks.filter { !it.readable }.all { j3.ui.acceptedLow(it, dark) })
      assertTrue(inks.any { it.name == "button that is off" } && inks.any { it.name == "icon button that is off" })
    }
  }

  @Test
  fun `the picture of an icon button that is off is drawn in a colour of its own, not in a faded one`() {
    for (dark in listOf(true, false)) {
      val panel = if (dark) j3.ui.J3Palette.panel.dark else j3.ui.J3Palette.panel.light
      assertTrue(j3.ui.contrast(iconInk(enabled = false, dark = dark), panel) >= j3.ui.QUIET_CONTRAST)
      assertTrue(j3.ui.contrast(iconInk(enabled = true, dark = dark), panel) > j3.ui.contrast(iconInk(enabled = false, dark = dark), panel))
    }
  }

  @Test
  fun `a bare button has an outline only while it has the focus`() {
    assertEquals(true, outlineDrawn(bare = true, focused = true))
    assertEquals(false, outlineDrawn(bare = true, focused = false))
    assertEquals(true, outlineDrawn(bare = false, focused = false))
  }

  @Test
  fun `the words of an enabled outline button are the text shade of the palette`() {
    val plain = buttonLook(main = false, on = false, enabled = true, hover = false, dark = false)
    val night = buttonLook(main = false, on = false, enabled = true, hover = false, dark = true)
    assertEquals(listOf(J3Palette.text.light, J3Palette.text.dark), listOf(plain.text, night.text))
  }

  @Test
  fun `the focus ring has 3 to 1 on the ground and on the fill of every kind of button`() {
    val p = J3Palette
    for (dark in listOf(false, true)) {
      fun of(shade: j3.ui.Shade) = if (dark) shade.dark else shade.light
      val grounds = listOf("window" to p.window, "panel" to p.panel, "hover" to p.hover, "selection" to p.selection, "comment" to p.commentGround)
      val fills = listOf("bare" to null, "outline" to null, "main" to of(p.accent), "inverse" to of(p.text))
      for ((kind, fill) in fills) for ((name, ground) in grounds) {
        // A light fill on the dark selection has no colour that is 3 to 1 on both: the commit box is never there.
        if (kind == "inverse" && dark && name == "selection") continue
        val ring = focusRing(fill, of(ground), dark)
        assertTrue(j3.ui.contrast(ring, of(ground)) >= 3.0, "dark=$dark $kind on $name: ring on ground ${j3.ui.contrast(ring, of(ground))}")
        if (fill != null) assertTrue(j3.ui.contrast(ring, fill) >= 3.0, "dark=$dark $kind on $name: ring on fill ${j3.ui.contrast(ring, fill)}")
      }
    }
  }

  @Test
  fun `the cancel of the box of a comment is readable on that box`() {
    for (dark in listOf(true, false)) {
      val cancel = buttonInks(dark).first { it.name == "Cancel in the box of a comment" }
      assertTrue(cancel.readable, cancel.line())
    }
  }

  @Test
  fun `a button stands on the ground its owner names, else on the first opaque ancestor`() {
    val button = OutlineButton("Commit")
    val box = javax.swing.JPanel().apply { isOpaque = false; add(button) }
    javax.swing.JPanel().apply { isOpaque = true; background = java.awt.Color(0x123456); add(box) }
    assertEquals(0x123456, button.ringGround().rgb and 0xFFFFFF, "no ground named: the first opaque ancestor")
    button.standsOn = j3.ui.J3Colors.commentGround
    assertEquals(j3.ui.J3Colors.commentGround.rgb, button.ringGround().rgb)
  }

  @Test
  fun `the focus ring has 3 to 1 in the box of a commit and in the box of a comment, for each button in them`() {
    val p = J3Palette
    for (dark in listOf(false, true)) {
      fun of(shade: j3.ui.Shade) = if (dark) shade.dark else shade.light
      // The buttons of the commit box: Generate and Commit have no fill, Commit and Push has the text colour. The buttons of the comment box: Add to message has the accent.
      val cases = listOf(
        Triple("Generate", null, p.window), Triple("Commit", null, p.window), Triple("Commit and Push", of(p.text), p.window),
        Triple("Add to message", of(p.accent), p.commentGround), Triple("Send now", null, p.commentGround), Triple("Cancel", null, p.commentGround),
      )
      for ((name, fill, box) in cases) {
        val ring = focusRing(fill, of(box), dark)
        assertTrue(j3.ui.contrast(ring, of(box)) >= 3.0, "dark=$dark $name: ring on box ${j3.ui.contrast(ring, of(box))}")
        if (fill != null) assertTrue(j3.ui.contrast(ring, fill) >= 3.0, "dark=$dark $name: ring on fill ${j3.ui.contrast(ring, fill)}")
      }
    }
  }
}
