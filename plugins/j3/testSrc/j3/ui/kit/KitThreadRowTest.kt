package j3.ui.kit

import androidx.compose.ui.graphics.Color
import j3.ui.PrTone
import j3.ui.RowTone
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KitThreadRowTest {
  private val hc = hcColors(ThemeFiles.resolve("/themes/islands/HighContrast.theme.json"))
  private val modes = listOf(KitMode.Light to kitColors(dark = false), KitMode.Dark to kitColors(dark = true), KitMode.HighContrast to hc)

  private fun look(
    mode: KitMode, c: KitColors, selected: Boolean = false, over: Boolean = false, oneLine: Boolean = false, unread: Boolean = false,
    word: RowTone? = null, dot: DotState? = null, line2: RowTone = RowTone.Quiet, pr: PrTone? = null,
  ) = threadRowLook(c, mode, selected, over, oneLine, unread, word, dot, line2, pr)

  @Test
  fun `the look of each row kind on plain, hover and selection in j3 Light, j3 Dark and HC`() {
    for ((mode, c) in modes) {
      // A working row: strong title, the word and its dot in success, the time and project quiet.
      val working = look(mode, c, word = RowTone.Success, dot = DotState.Working)
      assertEquals(Color.Transparent, working.ground)
      assertEquals(c.ink, working.title)
      assertTrue(working.titleStrong)
      assertEquals(c.success, working.word)
      assertEquals(c.success, working.dot)
      assertEquals(c.inkMuted, working.time)
      assertEquals(c.inkMuted, working.line2)
      assertEquals(c.inkMuted, working.meta)
      // Under the pointer: surfaceControl, High Contrast no ground (its outline is drawn apart).
      val hovered = look(mode, c, over = true, word = RowTone.Warning, dot = DotState.Waiting, line2 = RowTone.Warning)
      assertEquals(if (mode == KitMode.HighContrast) Color.Transparent else c.surfaceControl, hovered.ground)
      assertEquals(c.warning, hovered.word)
      assertEquals(c.warning, hovered.line2)
      // A failed row says its problem in danger.
      assertEquals(c.danger, look(mode, c, word = RowTone.Danger, dot = DotState.Failed, line2 = RowTone.Danger).line2)
      // An unread done row: strong title, its time in ink, +a in success and -r in danger.
      val unread = look(mode, c, unread = true)
      assertTrue(unread.titleStrong)
      assertEquals(c.ink, unread.time)
      assertEquals(c.success, unread.added)
      assertEquals(c.danger, unread.removed)
      // A read row of one line: body in inkMuted, the badge full (not here: it keeps its own colours), the time quiet.
      val read = look(mode, c, oneLine = true)
      assertFalse(read.titleStrong)
      assertEquals(c.inkMuted, read.title)
      assertEquals(c.inkMuted, read.time)
      // Selected: selection, the meta and time inkOnSelectionMuted.
      val selected = look(mode, c, selected = true, word = RowTone.Success, dot = DotState.Working)
      assertEquals(c.selection, selected.ground)
      assertEquals(c.inkOnSelectionMuted, selected.time)
      assertEquals(c.inkOnSelectionMuted, selected.meta)
      assertEquals(c.inkOnSelectionMuted, selected.line2, "a quiet line 2")
      // The starter link: link on a plain row.
      assertEquals(c.link, working.link)
      // The glyph of a pull request by its state, on the chip's surfaceControl.
      assertEquals(c.prMerged, look(mode, c, pr = PrTone.Merged).prGlyph)
      assertEquals(c.success, look(mode, c, pr = PrTone.Open).prGlyph)
      assertEquals(c.danger, look(mode, c, pr = PrTone.Closed).prGlyph)
      assertEquals(c.inkMuted, look(mode, c, pr = PrTone.Draft).prGlyph)
      assertEquals(null, look(mode, c).prGlyph)
    }
  }

  @Test
  fun `on a selected row the word, a read title and the link are ink`() {
    for ((mode, c) in modes) {
      val selected = look(mode, c, selected = true, oneLine = true, word = RowTone.Danger, dot = DotState.Failed, line2 = RowTone.Danger)
      assertEquals(c.ink, selected.word)
      assertEquals(c.ink, selected.title, "a read title")
      assertEquals(c.ink, selected.link)
      assertEquals(c.ink, selected.line2, "a line 2 with a tone")
      assertEquals(c.ink, selected.added)
      assertEquals(c.ink, selected.removed)
    }
  }

  @Test
  fun `a selected dot keeps its colour in Light and Dark and is white in High Contrast`() {
    for ((mode, c) in modes) {
      for ((state, color) in listOf(DotState.Working to c.success, DotState.Waiting to c.warning, DotState.Failed to c.danger)) {
        val dot = look(mode, c, selected = true, word = RowTone.Success, dot = state).dot
        assertEquals(if (mode == KitMode.HighContrast) c.ink else color, dot, "$mode $state")
      }
      assertEquals(if (mode == KitMode.HighContrast) c.ink else c.inkOnSelectionMuted, look(mode, c, selected = true, dot = DotState.Idle).dot)
    }
  }

  @Test
  fun `nothing has alpha`() {
    for ((mode, c) in modes) for (selected in listOf(false, true)) for (over in listOf(false, true)) for (tone in RowTone.entries) for (pr in PrTone.entries) {
      val l = look(mode, c, selected, over, oneLine = false, unread = true, word = tone, dot = DotState.Working, line2 = tone, pr = pr)
      for (ink in listOf(l.title, l.word, l.dot, l.time, l.line2, l.meta, l.link, l.prGlyph!!, l.added, l.removed)) assertEquals(1f, ink.alpha, "$mode $l")
      assertTrue(l.ground == Color.Transparent || l.ground.alpha == 1f)
    }
  }

  @Test
  fun `slots are 18 and 16 at 13 and grow with the type`() {
    val at13 = kitType(13)
    assertEquals(RowSlots(18, 16), rowSlots(at13, badgeSide(BadgeSize.Inline, at13.badge.line), KitSizes.DOT))
    for (base in listOf(15, 18)) {
      val type = kitType(base)
      val slots = rowSlots(type, badgeSide(BadgeSize.Inline, type.badge.line), KitSizes.DOT)
      assertEquals(type.body.line, slots.line1)
      assertEquals(type.secondary.line, slots.line2)
      // Two lines and their gap and padding are the row's row2.
      assertEquals(kitSize(type).row2, slots.line1 + slots.line2 + 3 * KitSpace.s0_5)
    }
  }

  @Test
  fun `the row's own pairs read on every ground, in every mode`() {
    for ((mode, c) in modes) {
      val low = kitInks(mode, c).filter { it.name.startsWith("row ") && !it.readable }
      assertEquals(emptyList<String>(), low.map { "$mode ${it.line()}" })
      assertTrue(kitInks(mode, c).count { it.name.startsWith("row ") } > 20)
    }
  }
}
