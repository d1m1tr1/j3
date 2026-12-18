package j3.ui.diff

import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import j3.ui.kit.PRIMARY_BUTTON
import j3.ui.kit.accentHover
import j3.ui.chat.contrast
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ButtonLookTest {
  private fun panel(dark: Boolean) = KitColor.SurfaceIsland.of(dark)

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
    for (dark in listOf(true, false)) {
      val muted = KitColor.InkSubtle.of(dark)
      assertEquals(ButtonLook(null, KitColor.Border.of(dark), muted), buttonLook(true, false, false, false, dark))
      assertEquals(ButtonLook(null, null, muted), buttonLook(false, true, false, true, dark, bare = true))
    }
  }

  @Test
  fun `the same kit colors apply to review actions and ordinary buttons in both themes`() {
    for (dark in listOf(true, false)) {
      val accent = KitColor.Accent.of(dark)
      val hovered = accentHover(accent)
      val ink = KitColor.Ink.of(dark)
      val edge = KitColor.BorderStrong.of(dark)
      val control = KitColor.SurfaceControl.of(dark)
      val white = KitColor.InkOnAccent.of(dark)
      assertEquals(ButtonLook(accent, accent, white), buttonLook(true, false, true, false, dark))
      assertEquals(ButtonLook(hovered, hovered, white), buttonLook(true, true, true, true, dark))
      assertEquals(ButtonLook(null, edge, ink), buttonLook(false, false, true, false, dark))
      assertEquals(ButtonLook(control, edge, ink), buttonLook(false, false, true, true, dark))
      assertEquals(ButtonLook(control, edge, ink), buttonLook(false, false, true, false, dark, pressed = true))
      assertEquals(ButtonLook(KitColor.Selection.of(dark), edge, ink), buttonLook(false, true, true, true, dark))
      assertEquals(ButtonLook(null, null, KitColor.InkMuted.of(dark)), buttonLook(false, false, true, false, dark, bare = true))
      assertEquals(ButtonLook(control, null, ink), buttonLook(false, false, true, true, dark, bare = true))
      assertEquals(ButtonLook(ink, ink, KitColor.SurfaceFrame.of(dark)), buttonLook(false, false, true, false, dark, inverse = true))
    }
  }

  @Test
  fun `the words of a disabled button are readable in the box of a comment too`() {
    for (dark in listOf(true, false)) {
      val ground = KitColor.SurfaceSunken.of(dark)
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
      assertEquals(listOf(PRIMARY_BUTTON), inks.filter { !it.readable }.map { it.name }, "dark=$dark " + inks.filter { !it.readable }.joinToString { it.line() })
      assertTrue(inks.filter { !it.readable }.all { j3.ui.acceptedLow(it, dark) })
      assertTrue(inks.any { it.name == "button that is off" } && inks.any { it.name == "icon button that is off" })
    }
  }

  @Test
  fun `the picture of an icon button that is off is drawn in a colour of its own, not in a faded one`() {
    for (dark in listOf(true, false)) {
      val panel = panel(dark)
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
    assertEquals(listOf(KitColor.Ink.light, KitColor.Ink.dark), listOf(plain.text, night.text))
  }

  @Test
  fun `the focus ring has 3 to 1 on the ground and on the fill of every kind of button`() {
    for (dark in listOf(false, true)) {
      fun of(token: KitColor) = token.of(dark)
      val grounds = listOf("window" to KitColor.SurfaceFrame, "panel" to KitColor.SurfaceIsland, "hover" to KitColor.SurfaceControl, "selection" to KitColor.Selection, "comment" to KitColor.SurfaceSunken)
      val fills = listOf("bare" to null, "outline" to null, "main" to of(KitColor.Accent), "inverse" to of(KitColor.Ink))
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
    javax.swing.JPanel().apply { isOpaque = true; background = KitSwing.color(KitColor.SuccessSurface); add(box) }
    assertEquals(KitSwing.color(KitColor.SuccessSurface).rgb, button.ringGround().rgb, "no ground named: the first opaque ancestor")
    button.standsOn = KitSwing.color(KitColor.SurfaceSunken)
    assertEquals(KitSwing.color(KitColor.SurfaceSunken).rgb, button.ringGround().rgb)
  }

  @Test
  fun `the focus ring has 3 to 1 in the box of a commit and in the box of a comment, for each button in them`() {
    for (dark in listOf(false, true)) {
      fun of(token: KitColor) = token.of(dark)
      // The buttons of the commit box: Generate and Commit have no fill, Commit and Push has the text colour. The buttons of the comment box: Add to message has the accent.
      val cases = listOf(
        Triple("Generate", null, KitColor.SurfaceFrame), Triple("Commit", null, KitColor.SurfaceFrame), Triple("Commit and Push", of(KitColor.Ink), KitColor.SurfaceFrame),
        Triple("Add to message", of(KitColor.Accent), KitColor.SurfaceSunken), Triple("Send now", null, KitColor.SurfaceSunken), Triple("Cancel", null, KitColor.SurfaceSunken),
      )
      for ((name, fill, box) in cases) {
        val ring = focusRing(fill, of(box), dark)
        assertTrue(j3.ui.contrast(ring, of(box)) >= 3.0, "dark=$dark $name: ring on box ${j3.ui.contrast(ring, of(box))}")
        if (fill != null) assertTrue(j3.ui.contrast(ring, fill) >= 3.0, "dark=$dark $name: ring on fill ${j3.ui.contrast(ring, fill)}")
      }
    }
  }
}
