package j3.ui.kit

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import j3.ui.TEXT_CONTRAST
import j3.ui.contrast
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.roundToInt

/** A Compose colour as `0xRRGGBB`, and whether it is opaque. */
internal fun Color.rgbOf(): Int = ((red * 255).roundToInt() shl 16) or ((green * 255).roundToInt() shl 8) or (blue * 255).roundToInt()

class KitThemeTest {
  /** Every colour of [colors] that has a [KitColor] of its name, by that token. */
  private fun byToken(colors: KitColors): Map<KitColor, Color?> = mapOf(
    KitColor.SurfaceFrame to colors.surfaceFrame, KitColor.SurfaceIsland to colors.surfaceIsland, KitColor.SurfaceSunken to colors.surfaceSunken,
    KitColor.SurfaceControl to colors.surfaceControl, KitColor.Border to colors.border, KitColor.BorderStrong to colors.borderStrong,
    KitColor.Ink to colors.ink, KitColor.InkMuted to colors.inkMuted, KitColor.InkSubtle to colors.inkSubtle,
    KitColor.InkOnSelectionMuted to colors.inkOnSelectionMuted, KitColor.InkOnAccent to colors.inkOnAccent, KitColor.InkOnAgent to colors.inkOnAgent,
    KitColor.Accent to colors.accent, KitColor.AccentText to colors.accentText, KitColor.Link to colors.link, KitColor.Selection to colors.selection,
    KitColor.SelectionQuiet to colors.selectionQuiet, KitColor.FocusRing to colors.focusRing, KitColor.Success to colors.success,
    KitColor.SuccessSurface to colors.successSurface, KitColor.DiffAdded to colors.diffAdded, KitColor.DiffRemoved to colors.diffRemoved,
    KitColor.Warning to colors.warning, KitColor.Danger to colors.danger, KitColor.GitLane1 to colors.gitLane1, KitColor.GitLane2 to colors.gitLane2,
    KitColor.RepoTag1 to colors.repoTag1, KitColor.RepoTag2 to colors.repoTag2, KitColor.AgentClaude to colors.agentClaude,
    KitColor.AgentCodex to colors.agentCodex, KitColor.AgentOpencode to colors.agentOpencode, KitColor.AgentGemini to colors.agentGemini,
    KitColor.AgentCopilot to colors.agentCopilot, KitColor.AgentGrok to colors.agentGrok, KitColor.AgentAntigravity to colors.agentAntigravity,
    KitColor.AgentReplay to colors.agentReplay, KitColor.PrMerged to colors.prMerged,
  ) + KitColor.projects.zip(colors.projects)

  @Test
  fun `light and dark are the user's values for every token`() {
    for (dark in listOf(true, false)) {
      val colors = kitColors(dark)
      val tokens = byToken(colors)
      assertEquals(KitColor.entries.toSet(), tokens.keys, "every token has its colour")
      for ((token, color) in tokens) assertEquals("#%06X".format(token.of(dark)), "#%06X".format(color!!.rgbOf()), "${token.cssName} dark=$dark")
      assertEquals(colors.selection, colors.selectionInactive)
      assertNull(colors.hoverOutline)
      assertEquals(accentHover(KitColor.Accent.of(dark)), colors.accentHover.rgbOf())
      assertEquals(KitShadow.of(dark), colors.shadow)
      assertEquals(listOf(10, 6), listOf(colors.radiusPanel, colors.frameGap))
    }
  }

  @Test
  fun `the mode is High Contrast for its theme, and goes by light and dark for every other`() {
    assertEquals(KitMode.Dark, kitMode("j3 Dark", dark = true))
    assertEquals(KitMode.Light, kitMode("j3 Light", dark = false))
    assertEquals(KitMode.Dark, kitMode("ExperimentalDark", dark = true))
    assertEquals(KitMode.HighContrast, kitMode("JetBrainsHighContrastTheme", dark = true))
    assertEquals(KitMode.Light, kitMode("Someone's Light", dark = false))
    assertEquals(KitMode.Dark, kitMode(null, dark = true))
    assertEquals(KitMode.Light, kitMode(null, dark = false))
  }

  @Test
  fun `the platform's theme files are on the test classpath`() {
    for (resource in listOf("/themes/islands/ManyIslandsDark.theme.json", "/themes/islands/HighContrast.theme.json", "/themes/islands/ManyIslandsLight.theme.json")) {
      assertTrue(ThemeFiles.exists(resource), resource)
    }
  }

  @Test
  fun `High Contrast takes every row of spec 3_6 from its theme file`() {
    val hc = hcColors(ThemeFiles.resolve("/themes/islands/HighContrast.theme.json"))
    fun hex(color: Color?) = color?.let { "#%06X".format(it.rgbOf()) }
    for (surface in listOf(hc.surfaceFrame, hc.surfaceIsland, hc.surfaceSunken)) assertEquals("#000000", hex(surface))
    assertEquals("#FFFFFF", hex(hc.ink))
    assertEquals("#FFFFFF", hex(hc.inkMuted))
    assertEquals("#FFFFFF", hex(hc.inkOnSelectionMuted))
    assertEquals("#E0861F", hex(hc.inkSubtle))
    assertEquals("#3333FF", hex(hc.selection))
    assertEquals("#42424F", hex(hc.selectionInactive))
    assertEquals("#50A661", hex(hc.success))
    assertEquals("#FA3232", hex(hc.danger))
    assertEquals("#1AEBFF", hex(hc.accent))
    assertEquals("#1AEBFF", hex(hc.focusRing))
    assertEquals("#000000", hex(hc.inkOnAccent))
    assertEquals("#D2F53C", hex(hc.link))
    assertEquals("#C4C4C4", hex(hc.border))
    assertEquals("#C4C4C4", hex(hc.borderStrong))
    assertEquals("#1AEBFF", hex(hc.hoverOutline))
    assertEquals(listOf(0, 0), listOf(hc.radiusPanel, hc.frameGap))
    for (tint in listOf(hc.successSurface, hc.selectionQuiet, hc.diffAdded, hc.diffRemoved)) assertNull(tint)
    assertNull(hc.shadow)
    assertTrue(contrast(hc.warning.rgbOf(), 0x000000) >= TEXT_CONTRAST, "warning ${hex(hc.warning)} on black")
    // The letters of the agents keep the dark kit's.
    assertEquals(kitColors(dark = true).agentClaude, hc.agentClaude)
  }

  @Test
  fun `the keys the running app is asked give what the spec's keys give, in High Contrast`() {
    val chain = ThemeFiles.chain("/themes/islands/HighContrast.theme.json")
    for ((spec, app) in HC_APP_KEYS) assertEquals(chain.value(spec), chain.value(app), "$app for $spec: ${chain.origin(app)}")
    assertEquals(0x50A661, chain.value("Label.successForeground"))
  }

  @Test
  fun `a theme without the keys of High Contrast gets the dark kit, never a transparent colour`() {
    val hc = hcColors { null }
    val dark = kitColors(dark = true)
    assertEquals(dark.surfaceIsland, hc.surfaceIsland)
    assertEquals(dark.ink, hc.ink)
    assertEquals(dark.selection, hc.selection)
    assertEquals(dark.accent, hc.hoverOutline)
    assertEquals(listOf(dark.radiusPanel, dark.frameGap), listOf(hc.radiusPanel, hc.frameGap))
    val all = byToken(hc).values.filterNotNull() + listOf(hc.selectionInactive, hc.accentHover)
    for (color in all) assertEquals(1f, color.alpha)
    assertNotEquals(Color.Transparent, hc.warning)
  }

  @Test
  fun `the kit's text styles are the type in px, with tabular figures only where asked`() {
    val kit = kitValues(KitMode.Light, base = 15)
    assertEquals(15.sp, kit.text.body.fontSize)
    assertEquals(21.sp, kit.text.body.lineHeight)
    assertEquals(600, kit.text.bodyStrong.fontWeight!!.weight)
    assertEquals(null, kit.text.body.fontFeatureSettings)
    assertEquals("tnum", kit.text.bodyTnum.fontFeatureSettings)
    assertEquals("tnum", kit.text.secondaryTnum.fontFeatureSettings)
    assertEquals(27, kit.size.row1)
    assertEquals(kitColors(dark = false), kit.colors)
  }

  @Test
  fun `the Appearance size is read in whole px, and a size that is not one gives 13`() {
    assertEquals(13, appearanceBase(13.sp))
    assertEquals(15, appearanceBase(14.6.sp))
    assertEquals(13, appearanceBase(androidx.compose.ui.unit.TextUnit.Unspecified))
    assertEquals(13, appearanceBase(200.sp))
  }
}
