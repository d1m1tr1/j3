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

  /**
   * Every pair the parts of spec sections 4 and 5 draw, by name, with its floor: typed here apart from [kitInks], so
   * a pair that goes missing there, or whose floor goes down, fails. High Contrast has no tints.
   */
  private fun expected(mode: KitMode): Map<String, Double> {
    val text = 4.5
    val quiet = 3.0
    val pairs = LinkedHashMap<String, Double>()
    for (ground in listOf("surfaceIsland", "surfaceFrame", "surfaceControl", "surfaceSunken")) {
      pairs["text ink on $ground"] = text
      pairs["text inkMuted on $ground"] = text
    }
    pairs["text ink on selection"] = text
    pairs["text inkOnSelectionMuted on selection"] = text
    pairs["text inkSubtle on surfaceIsland"] = text
    pairs["placeholder inkSubtle on surfaceIsland"] = quiet
    pairs["placeholder inkSubtle on surfaceFrame"] = quiet
    pairs["disabled inkSubtle on surfaceIsland"] = quiet
    for (state in listOf("success", "warning", "danger")) {
      for (ground in listOf("surfaceIsland", "surfaceFrame", "surfaceControl")) pairs["state $state on $ground"] = text
      pairs["state $state word on selection"] = text
    }
    for (link in listOf("link", "accentText")) for (ground in listOf("surfaceIsland", "surfaceControl")) pairs["link $link on $ground"] = text
    pairs[PRIMARY_BUTTON] = text
    pairs["$PRIMARY_BUTTON hover"] = text
    for (agent in listOf("claude", "codex", "opencode", "gemini", "copilot", "grok", "antigravity")) pairs["agent $agent inkOnAgent"] = text
    pairs["agent replay ink"] = text
    pairs["chip ink on surfaceControl"] = text
    if (mode != KitMode.HighContrast) {
      pairs["live success on successSurface"] = text
      pairs["live ink on successSurface"] = text
      for (ground in listOf("diffAdded", "diffRemoved")) {
        pairs["diff ink on $ground"] = text
        pairs["diff inkMuted on $ground"] = text
      }
      pairs["tint ink on selectionQuiet"] = text
    }
    // The repository tags keep the dark kit's grounds in High Contrast.
    for (ground in listOf("repoTag1", "repoTag2")) pairs["tint ink on $ground"] = text
    for (dot in KitMark.entries.take(4)) for (ground in listOf("surfaceIsland", "surfaceControl", "selection")) pairs["mark dot $dot on $ground"] = quiet
    for (project in 1..8) for (ground in listOf("surfaceIsland", "surfaceControl", "selection")) pairs["mark project$project on $ground"] = quiet
    // The label bar: the eight colours of the board, unchanged (Ruling 1), at 3 to 1 where they measure so.
    for (label in KitLabels.names) {
      pairs["mark label $label on surfaceIsland"] = quiet
      if (mode == KitMode.HighContrast) {
        pairs["mark label $label on surfaceControl"] = quiet
        pairs["mark label $label on selection"] = quiet
      }
    }
    if (mode != KitMode.HighContrast) pairs["text ink on border"] = text
    pairs["mark prMerged on surfaceControl"] = quiet
    pairs["mark prMerged on selection"] = quiet
    pairs["mark run glyph on surfaceIsland"] = quiet
    pairs["mark run glyph on surfaceControl"] = quiet
    pairs["mark run glyph on accent"] = quiet
    pairs["focus focusRing on surfaceIsland"] = quiet
    pairs["focus focusRing on surfaceFrame"] = quiet
    pairs["toggle thumb ink on the off track"] = quiet
    pairs["toggle thumb inkOnAccent on accent"] = quiet
    pairs["toggle disabled thumb inkSubtle on its track"] = quiet
    // The thread row of version A, on its three grounds.
    for (ground in listOf("plain", "hover", "selected")) {
      pairs["row $ground title strong"] = text
      pairs["row $ground title read"] = text
      for (tone in listOf("Success", "Warning", "Danger")) pairs["row $ground word $tone"] = text
      for (dot in listOf("Working", "Waiting", "Failed", "Idle")) pairs["row $ground dot $dot"] = quiet
      pairs["row $ground time"] = text
      pairs["row $ground time unread"] = text
      for (tone in listOf("Quiet", "Success", "Warning", "Danger")) pairs["row $ground line2 $tone"] = text
      for (part in listOf("meta", "link", "added", "removed")) pairs["row $ground $part"] = text
    }
    for (pr in listOf("Merged", "Open", "Closed", "Draft")) pairs["row pr $pr on chip"] = quiet
    return pairs
  }

  @Test
  fun `the list is not quietly short, every pair of the parts is there with its floor, in each mode`() {
    for ((mode, colors, _) in modes) {
      val inks = kitInks(mode, colors)
      assertEquals(inks.size, inks.map(Ink::name).toSet().size, "$mode: no pair twice")
      assertEquals(expected(mode), inks.associate { it.name to it.limit }, "$mode")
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

  @Test
  fun `the label colours under 3 to 1 on the hover and selection grounds are the four the lead is asked about, and no fifth`() {
    val under = modes.flatMap { (mode, colors, _) -> labelInksAsked(mode, colors).filter { !it.readable }.map { "$mode ${it.name}" } }
    assertEquals(
      listOf("Light mark label Yellow on surfaceControl", "Light mark label Yellow on selection", "Dark mark label Red on selection", "Dark mark label Purple on selection"),
      under,
    )
  }
}
