package j3.ui.kit

import androidx.compose.ui.graphics.Color
import j3.agents.AGENT_CATALOG
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KitQuietPartsTest {
  private val dark = kitColors(dark = true)
  private val light = kitColors(dark = false)

  @Test
  fun `every agent of the catalog has a badge colour and a letter, as Kit_png draws them`() {
    val letters = AGENT_CATALOG.associate { it.id to badgeLetter(it.id, it.name) }
    assertEquals(mapOf("claude" to "C", "codex" to "X", "opencode" to "O", "cursor" to "U", "gemini" to "G", "copilot" to "P", "grok" to "K", "antigravity" to "A"), letters)
    assertEquals("R", badgeLetter(REPLAY_AGENT, "Replay"))
    for (c in listOf(dark, light)) {
      val expected = mapOf(
        "claude" to c.agentClaude, "codex" to c.agentCodex, "opencode" to c.agentOpencode, "gemini" to c.agentGemini,
        "copilot" to c.agentCopilot, "grok" to c.agentGrok, "antigravity" to c.agentAntigravity,
      )
      for ((agent, ground) in expected) assertEquals(PartLook(ground, null, c.inkOnAgent), badgeLook(agent, c), agent)
      // Cursor has no colour of its own: Replay's neutral badge.
      assertEquals(PartLook(c.agentReplay, null, c.ink), badgeLook("cursor", c))
      assertEquals(PartLook(c.agentReplay, null, c.ink), badgeLook(REPLAY_AGENT, c))
      for (entry in AGENT_CATALOG) {
        val look = badgeLook(entry.id, c)
        // Each agent with a token has it; one without (Cursor) has Replay's neutral badge.
        if (agentGround(entry.id, c) == null) assertEquals(PartLook(c.agentReplay, null, c.ink), look, entry.id)
        else assertEquals(c.inkOnAgent, look.ink, entry.id)
      }
    }
  }

  @Test
  fun `an agent that is not known has Replay's look and the first letter of its name`() {
    assertEquals("Z", badgeLetter("zed-agent", "zed agent"))
    assertEquals(PartLook(dark.agentReplay, null, dark.ink), badgeLook("zed-agent", dark))
  }

  @Test
  fun `the dot has its state's colour, and Idle on a selected row is inkOnSelectionMuted`() {
    assertEquals(dark.success, dotColor(DotState.Working, onSelection = false, mode = KitMode.Dark, colors = dark))
    assertEquals(dark.warning, dotColor(DotState.Waiting, false, KitMode.Dark, dark))
    assertEquals(dark.danger, dotColor(DotState.Failed, false, KitMode.Dark, dark))
    assertEquals(dark.inkSubtle, dotColor(DotState.Idle, false, KitMode.Dark, dark))
    assertEquals(dark.inkOnSelectionMuted, dotColor(DotState.Idle, onSelection = true, mode = KitMode.Dark, colors = dark))
    assertEquals(dark.danger, dotColor(DotState.Failed, true, KitMode.Dark, dark))
  }

  @Test
  fun `a path cut in the middle keeps both ends`() {
    val path = "~/XcodeProjects/j3/worktrees/release"
    val cut = middleCut(path, 20)
    assertEquals(20, cut.length)
    assertTrue(cut.startsWith("~/Xcode"), cut)
    assertTrue(cut.endsWith("/release"), cut)
    assertTrue("…" in cut)
    assertEquals(path, middleCut(path, path.length))
    assertEquals("…", middleCut(path, 1))
  }

  @Test
  fun `a folding section label is ink on surfaceControl under the pointer, an outline in High Contrast`() {
    assertEquals(PartLook(Color.Transparent, null, dark.inkMuted), sectionLabelLook(SectionTone.Quiet, hovered = false, colors = dark))
    assertEquals(PartLook(dark.surfaceControl, null, dark.ink), sectionLabelLook(SectionTone.Quiet, hovered = true, colors = dark))
    assertEquals(PartLook(dark.surfaceControl, null, dark.warning), sectionLabelLook(SectionTone.Warning, hovered = true, colors = dark))
    val hc = hcColors(ThemeFiles.resolve("/themes/islands/HighContrast.theme.json"))
    assertEquals(hc.hoverOutline, sectionLabelLook(SectionTone.Quiet, hovered = true, colors = hc).edge)
  }

  @Test
  fun `a section label says its words, its count and whether it is open`() {
    assertEquals("Documents, 43, expanded", sectionLabelSaid("Documents", 43, expanded = true))
    assertEquals("Needs you, collapsed", sectionLabelSaid("Needs you", null, expanded = false))
    assertEquals("Settled", sectionLabelSaid("Settled", null, null))
  }

  @Test
  fun `a chip is ink on surfaceControl in both themes, with no tone of its own`() {
    for (c in listOf(dark, light)) assertEquals(PartLook(c.surfaceControl, null, c.ink), chipLook(c))
    assertTrue(chipLook(dark).ground != Color.Transparent)
  }

  @Test
  fun `an island's header gives the actions their width first, then the title, then the aside`() {
    assertEquals(HeaderWidths(title = 60, aside = 120, actions = 24), islandHeaderWidths(room = 400, title = 60, aside = 120, actions = 24, gap = 8))
    // A long title is cut before the actions are.
    assertEquals(HeaderWidths(title = 168, aside = 0, actions = 24), islandHeaderWidths(room = 200, title = 500, aside = 120, actions = 24, gap = 8))
    assertEquals(HeaderWidths(title = 60, aside = 32, actions = 0), islandHeaderWidths(room = 100, title = 60, aside = 120, actions = 0, gap = 8))
  }

  @Test
  fun `a badge is the user's 20 and 16 at 13 and grows with the font so its letter fits`() {
    assertEquals(20, badgeSide(BadgeSize.Large, kitType(13).badge.line))
    assertEquals(16, badgeSide(BadgeSize.Inline, kitType(13).badge.line))
    val line18 = kitType(18).badge.line
    assertTrue(badgeSide(BadgeSize.Large, line18) >= line18 + 6)
    assertTrue(badgeSide(BadgeSize.Inline, line18) >= line18 + 2)
  }

  @Test
  fun `a chip's icon is the chip's ink, or the colour given`() {
    assertEquals(dark.ink, chipIconInk(chipLook(dark), null))
    assertEquals(dark.prMerged, chipIconInk(chipLook(dark), dark.prMerged))
  }

  @Test
  fun `the label colours are the board's, three moved to read at 3 to 1 on every ground, from the kit`() {
    assertEquals(listOf("Red", "Orange", "Yellow", "Green", "Teal", "Blue", "Purple", "Pink"), KitLabels.names)
    assertEquals(listOf(0xDE6B6B, 0xE08855, 0xD6AE58, 0x5FAD65, 0x4FB3A9, 0x6B9BFA, 0xAA7AE8, 0xD571B5), KitLabels.names.map { KitLabels.of(it, dark = true) })
    assertEquals(listOf(0x732D2D, 0xA2613B, 0x8E7439, 0x3C7140, 0x3B8A82, 0x344E82, 0x452D63, 0x844470), KitLabels.names.map { KitLabels.of(it, dark = false) })
    assertEquals(null, KitLabels.of("Mauve", dark = true))
    assertEquals(KitLabels.of("Red", dark = true), KitLabels.of("red", dark = true))
  }
}
