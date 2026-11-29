package j3.ui.diff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FooterFitTest {
  // chip 210 (count alone 24), Comment on lines 150, status 300, Ask about this file 130 (Ask 40), Next file ⇧⌘] 110 (Next file 70, arrow 28).
  private val long = FooterWidths(chip = 210, chipShort = 24, comment = 150, status = 300, ask = 130, askShort = 40, next = 110, nextNoKey = 70, nextIcon = 28)
  private val gap = 8

  // Everything in one row without the status: 210 + 150 + 130 + 110 and three gaps.
  private val fixed = 210 + 150 + 130 + 110 + 3 * gap

  @Test
  fun `at a wide width everything is drawn whole`() {
    assertEquals(FooterFit(status = 300, next = NextShown.FULL, askShort = false, chipShort = false, twoRows = false), footerFit(fixed + gap + 300, long, gap))
    assertEquals(FooterFit(status = 300, next = NextShown.FULL, askShort = false, chipShort = false, twoRows = false), footerFit(1400, long, gap))
    // A footer that is not laid out yet says everything.
    assertEquals(FooterFit(300, NextShown.FULL, false, false, false), footerFit(0, long, gap))
  }

  @Test
  fun `the footer gives way one step at a time as it gets narrower`() {
    // 1. The sentence takes the room that is left, and no more.
    assertEquals(FooterFit(299, NextShown.FULL, false, false, false), footerFit(fixed + gap + 299, long, gap))
    assertEquals(FooterFit(FOOTER_STATUS_MIN, NextShown.FULL, false, false, false), footerFit(fixed + gap + FOOTER_STATUS_MIN, long, gap))
    // 2. Too little room for a sentence: it is not drawn.
    assertEquals(FooterFit(0, NextShown.FULL, false, false, false), footerFit(fixed + gap + FOOTER_STATUS_MIN - 1, long, gap))
    assertEquals(FooterFit(0, NextShown.FULL, false, false, false), footerFit(fixed, long, gap))
    // 3. Next file loses its key, then is an arrow.
    assertEquals(FooterFit(0, NextShown.NO_KEY, false, false, false), footerFit(fixed - 1, long, gap))
    assertEquals(FooterFit(0, NextShown.NO_KEY, false, false, false), footerFit(fixed - 40, long, gap))
    assertEquals(FooterFit(0, NextShown.ICON, false, false, false), footerFit(fixed - 41, long, gap))
    assertEquals(FooterFit(0, NextShown.ICON, false, false, false), footerFit(fixed - 82, long, gap))
    // 4. Ask about this file is Ask.
    assertEquals(FooterFit(0, NextShown.ICON, true, false, false), footerFit(fixed - 83, long, gap))
    assertEquals(FooterFit(0, NextShown.ICON, true, false, false), footerFit(fixed - 172, long, gap))
    // 5. The chip is its count.
    assertEquals(FooterFit(0, NextShown.ICON, true, true, false), footerFit(fixed - 173, long, gap))
    assertEquals(FooterFit(0, NextShown.ICON, true, true, false), footerFit(24 + 150 + 40 + 28 + 3 * gap, long, gap))
    // 6. Two rows only below that.
    assertTrue(footerFit(24 + 150 + 40 + 28 + 3 * gap - 1, long, gap).twoRows)
  }

  @Test
  fun `what is drawn is never wider than the footer`() {
    val short = FooterWidths(chip = 0, chipShort = 0, comment = 0, status = 60, ask = 130, askShort = 40, next = 70, nextNoKey = 70, nextIcon = 28)
    val noStatus = long.copy(status = 0)
    val wideComment = long.copy(comment = 190, chip = 260, status = 520)
    for (widths in listOf(long, short, noStatus, wideComment)) for (width in 320..1400 step 20) {
      val fit = footerFit(width, widths, gap)
      val rows = footerRows(fit, widths, gap)
      assertTrue(rows.all { it <= width }, "width=$width $widths -> $fit rows=$rows")
      assertEquals(if (fit.twoRows) 2 else 1, rows.size)
      if (fit.twoRows) assertEquals(0, fit.status)
      // The sentence is never wider than it is, and is drawn only where a few words of it fit.
      assertTrue(fit.status == 0 || fit.status in minOf(FOOTER_STATUS_MIN, widths.status)..widths.status, "status ${fit.status}")
    }
  }

  @Test
  fun `a part that is not there takes no room and no gap`() {
    val only = FooterWidths(chip = 0, chipShort = 0, comment = 0, status = 0, ask = 130, askShort = 40, next = 110, nextNoKey = 70, nextIcon = 28)
    assertEquals(FooterFit(0, NextShown.FULL, false, false, false), footerFit(130 + 110 + gap, only, gap))
    assertEquals(FooterFit(0, NextShown.NO_KEY, false, false, false), footerFit(130 + 110 + gap - 1, only, gap))
    assertEquals(listOf(130 + 110 + gap), footerRows(footerFit(400, only, gap), only, gap))
    assertFalse(footerFit(320, only, gap).twoRows)
  }

  @Test
  fun `a row that is wider than the footer all the same has its widest parts cut to fit`() {
    assertEquals(listOf(150, 24), fitRow(listOf(150, 24), gap, 200))
    assertEquals(listOf(68, 24), fitRow(listOf(150, 24), gap, 100))
    assertEquals(listOf(46, 46), fitRow(listOf(150, 120), gap, 100))
    // A part that is not there takes no room and no gap.
    assertEquals(listOf(0, 100), fitRow(listOf(0, 130), gap, 100))
    assertEquals(listOf(0, 0), fitRow(listOf(40, 28), gap, 0))
    for (width in 0..400 step 7) for (parts in listOf(listOf(210, 150), listOf(130, 110), listOf(24, 150, 40, 28), listOf(300))) {
      val cut = fitRow(parts, gap, width)
      val drawn = cut.filter { it > 0 }
      assertTrue(drawn.sum() + gap * (drawn.size - 1).coerceAtLeast(0) <= maxOf(width, 0), "width=$width $parts -> $cut")
      assertTrue(cut.zip(parts).all { (now, was) -> now in 0..was })
    }
  }
}
