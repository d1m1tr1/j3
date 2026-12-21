package j3.ui.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KitWindowPartsTest {
  private val dark = kitColors(dark = true)

  @Test
  fun `a folder cut from the left starts with an ellipsis and a slash and keeps its end`() {
    val cut = leftCut("plugins/j3/src/j3/ui", 10)
    assertTrue(cut.startsWith("…/"), cut)
    assertTrue(cut.endsWith("j3/ui"), cut)
    assertTrue(cut.length <= 10, cut)
    assertEquals("plugins/j3", leftCut("plugins/j3", 10))
  }

  @Test
  fun `counts of 0 are not drawn, so an added file has no minus`() {
    assertEquals(listOf("+12"), changeCounts(12, 0))
    assertEquals(listOf("+3", "−1"), changeCounts(3, 1))
    assertEquals(listOf("−7"), changeCounts(0, 7))
    assertEquals(emptyList<String>(), changeCounts(0, 0))
  }

  @Test
  fun `a change's letter is success, inkMuted or danger`() {
    assertEquals(dark.success, changeKindColor(ChangeKind.Added, false, dark))
    assertEquals(dark.inkMuted, changeKindColor(ChangeKind.Modified, false, dark))
    assertEquals(dark.inkOnSelectionMuted, changeKindColor(ChangeKind.Modified, true, dark))
    assertEquals(dark.danger, changeKindColor(ChangeKind.Deleted, false, dark))
    // On a selected row the state letters are words on the selection: ink.
    assertEquals(dark.ink, changeKindColor(ChangeKind.Added, true, dark))
    assertEquals(dark.ink, changeKindColor(ChangeKind.Deleted, true, dark))
    val hc = hcColors(ThemeFiles.resolve("/themes/islands/HighContrast.theme.json"))
    assertEquals(hc.selectionInactive, changeRowGround(selected = true, over = false, listFocused = false, colors = hc))
    assertEquals(androidx.compose.ui.graphics.Color.Transparent, changeRowGround(selected = false, over = true, listFocused = true, colors = hc))
    assertEquals(hc.hoverOutline, changeRowOutline(selected = false, over = true, colors = hc))
    assertEquals(dark.surfaceControl, changeRowGround(selected = false, over = true, listFocused = true, colors = dark))
  }

  @Test
  fun `a NOW step says its text, its time and whether it runs`() {
    assertEquals("Codex check, 4 minutes, done", nowStepSaid("Codex check", "4 minutes", live = false))
    assertEquals("Build, 12 seconds, running", nowStepSaid("Build", "12 seconds", live = true))
    // The ring has a dot while it waits; the words are as before (#74, Ruling 6).
    assertEquals("git push, needs you", nowStepSaid("git push", "", live = false, tone = j3.ui.RowFact.ASK))
    assertEquals("Build, 12 seconds, failed", nowStepSaid("Build", "12 seconds", live = false, tone = j3.ui.RowFact.FAILED))
  }

  @Test
  fun `a live NOW step is successSurface with its time in success, and in High Contrast an outline in success`() {
    assertEquals(NowLook(dark.successSurface!!, null, dark.success, dark.success, dark.ink), nowLook(live = true, hovered = false, colors = dark))
    assertEquals(NowLook(androidx.compose.ui.graphics.Color.Transparent, null, dark.inkMuted, dark.inkMuted, dark.ink), nowLook(false, false, dark))
    assertEquals(NowLook(dark.surfaceControl, null, dark.success, dark.success, dark.ink), nowLook(live = true, hovered = true, colors = dark))
    val hc = hcColors(ThemeFiles.resolve("/themes/islands/HighContrast.theme.json"))
    assertEquals(hc.success, nowLook(true, false, hc).outline)
  }

  @Test
  fun `the pill and its stop say what they do`() {
    assertEquals("plan.md, working · 14h 3m, open the thread", livePillSaid("plan.md", "working · 14h 3m"))
    assertEquals("Stop plan.md", pillStopSaid("plan.md"))
    assertEquals("Show 12 more", showMoreWords(12))
  }

  @Test
  fun `the composer well's sizes at 13 are the user's, padding 12 by 16, 24 between field and bar, 16 in the bar`() {
    assertEquals(ComposerSizes(12, 16, 24, 16), composerSizes())
  }

  @Test
  fun `a status item that acts is ink on surfaceControl under the pointer, the others inkMuted`() {
    assertEquals(PartLook(dark.surfaceControl, null, dark.ink), statusItemLook(acts = true, hovered = true, colors = dark))
    assertEquals(PartLook(androidx.compose.ui.graphics.Color.Transparent, null, dark.inkMuted), statusItemLook(acts = false, hovered = true, colors = dark))
  }
}
