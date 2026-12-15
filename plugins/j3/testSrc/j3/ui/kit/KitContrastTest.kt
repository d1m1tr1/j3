package j3.ui.kit

import j3.ui.Ink
import j3.ui.KNOWN_LOW_CONTRAST
import j3.ui.QUIET_CONTRAST
import j3.ui.acceptedLow
import j3.ui.contrast
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KitContrastTest {
  private val hc = hcColors(ThemeFiles.resolve("/themes/islands/HighContrast.theme.json"))

  private val modes: List<Triple<KitMode, KitColors, Boolean>> = listOf(
    Triple(KitMode.Light, kitColors(dark = false), false),
    Triple(KitMode.Dark, kitColors(dark = true), true),
    Triple(KitMode.HighContrast, hc, true),
  )

  @Test
  fun `every ink the kit draws reads at its floor in light, dark and High Contrast, or is the user's flagged pair`() {
    val low = ArrayList<String>()
    for ((mode, colors, dark) in modes) {
      for (ink in kitInks(mode, colors)) {
        if (!ink.readable && !(mode != KitMode.HighContrast && acceptedLow(ink, dark))) low.add("$mode ${ink.line()}")
      }
    }
    assertEquals(emptyList<String>(), low, low.joinToString("\n"))
  }

  @Test
  fun `the pairs under their floor are exactly the user's flagged pair, white on the accent, and no third`() {
    val under = modes.flatMap { (mode, colors, _) -> kitInks(mode, colors).filter { !it.readable }.map { "$mode ${it.name}" } }
    assertEquals(listOf("Light primary button", "Dark primary button"), under)
    // Both accepted lows of the kit are the user's: white on the accent of each theme, at least the ratio the README names.
    val kit = KNOWN_LOW_CONTRAST.filter { it.name == PRIMARY_BUTTON }
    assertEquals(listOf(0x4573E8, 0x3574F0), kit.map { it.ground })
    for (known in kit) assertTrue(contrast(known.text, known.ground) >= known.least)
  }

  @Test
  fun `the hovered primary button reads at 4 and a half, since it darkens`() {
    for ((mode, colors, _) in modes) {
      val hover = kitInks(mode, colors).single { it.name == "$PRIMARY_BUTTON hover" }
      assertTrue(hover.readable, "$mode ${hover.line()}")
    }
  }

  @Test
  fun `the list is not quietly short, every kind of pair is there in each mode`() {
    val kinds = listOf(
      "text ink on surfaceIsland", "text ink on surfaceFrame", "text ink on surfaceControl", "text ink on surfaceSunken",
      "text inkMuted on surfaceIsland", "text inkMuted on surfaceFrame", "text inkMuted on surfaceControl", "text inkMuted on surfaceSunken",
      "text ink on selection", "text inkOnSelectionMuted on selection", "text inkSubtle on surfaceIsland",
      "placeholder inkSubtle on surfaceIsland", "placeholder inkSubtle on surfaceFrame", "disabled inkSubtle on surfaceIsland",
      "state success on", "state warning on", "state danger on", "state success word on selection",
      "link link on surfaceIsland", "link link on surfaceControl", "link accentText on surfaceIsland", "link accentText on surfaceControl",
      PRIMARY_BUTTON, "$PRIMARY_BUTTON hover",
      "agent claude", "agent codex", "agent opencode", "agent gemini", "agent copilot", "agent grok", "agent antigravity", "agent replay",
      "chip ink on surfaceControl",
      "mark dot Working on selection", "mark dot Idle on selection", "mark project1 on", "mark project8 on selection",
      "mark prMerged on surfaceControl", "mark prMerged on selection", "focus focusRing on surfaceIsland", "focus focusRing on surfaceFrame",
      "toggle thumb ink on the off track",
    )
    val tints = listOf("live success on successSurface", "diff ink on diffAdded", "diff inkMuted on diffRemoved", "tint ink on selectionQuiet", "tint ink on repoTag1", "tint ink on repoTag2")
    for ((mode, colors, _) in modes) {
      val names = kitInks(mode, colors).map(Ink::name)
      for (kind in kinds + if (mode == KitMode.HighContrast) emptyList() else tints) {
        assertTrue(names.any { it.startsWith(kind) }, "$mode lacks $kind")
      }
      assertEquals(3 * 8 + 0, names.count { it.startsWith("mark project") }, "$mode: each project on three grounds")
      assertEquals(names.size, names.toSet().size, "$mode: no pair twice")
    }
  }

  @Test
  fun `the idle dot on a selected row is inkOnSelectionMuted, the other dots keep their colour, and in High Contrast every mark is white`() {
    val dark = kitColors(dark = true)
    assertEquals(dark.inkOnSelectionMuted, markOnSelection(KitMark.Idle, dark.inkSubtle, KitMode.Dark, dark))
    assertEquals(dark.danger, markOnSelection(KitMark.Failed, dark.danger, KitMode.Dark, dark))
    // Why: dark inkSubtle on the selection is under the 3 to 1 of a mark.
    assertTrue(contrast(dark.inkSubtle.kitRgb(), dark.selection.kitRgb()) < QUIET_CONTRAST)
    assertEquals(hc.ink, markOnSelection(KitMark.Working, hc.success, KitMode.HighContrast, hc))
    assertEquals(hc.ink, markOnSelection(KitMark.Project, hc.projects[0], KitMode.HighContrast, hc))
    assertEquals(dark.ink, stateWordOnSelection(dark))
  }

  @Test
  fun `the dark off track of a toggle is not a pair, the user keeps it at 2 to 1 and its thumb carries the state`() {
    val dark = kitColors(dark = true)
    // borderStrong on the dark island, as the user's README flags it: a part that is not words, kept by the user.
    assertTrue(contrast(dark.borderStrong.kitRgb(), dark.surfaceIsland.kitRgb()) < QUIET_CONTRAST)
    val inks = kitInks(KitMode.Dark, dark)
    assertTrue(inks.none { it.text == dark.borderStrong.kitRgb() && it.ground == dark.surfaceIsland.kitRgb() })
    assertTrue(inks.single { it.name == "toggle thumb ink on the off track" }.readable)
    assertEquals(hc.surfaceIsland, toggleOffTrack(KitMode.HighContrast, hc))
  }
}
