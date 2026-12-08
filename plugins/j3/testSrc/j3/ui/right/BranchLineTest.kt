package j3.ui.right

import j3.ui.diff.clipped
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BranchLineTest {
  private val counts = "0 ahead, 0 behind main"
  private val tens: (String) -> Int = { it.length * 10 }

  @Test
  fun `the whole line is shown when it fits`() {
    assertEquals("paste-fix · $counts", branchLineFit("paste-fix", counts, 1000, tens))
  }

  @Test
  fun `a long branch name is cut in the middle and the counts stay`() {
    val branch = "j3/a-very-long-name-for-a-branch-that-does-not-fit"
    val room = 400
    val line = branchLineFit(branch, counts, room, tens)
    assertTrue(line.endsWith(" · $counts"), line)
    assertTrue(line.contains("…"), line)
    assertTrue(line.startsWith("j3/"), line)
    assertTrue(line.substringBefore(" · ").endsWith("fit"), line)
    assertTrue(tens(line) <= room, line)
    assertEquals(room / 10, line.length, "as much of the name as fits")
  }

  @Test
  fun `with no room for any name the counts are cut at the end`() {
    val line = branchLineFit("paste-fix", counts, 100, tens)
    assertEquals("0 ahead,…", line)
  }

  @Test
  fun `the label shows the cut line, and the tooltip and the accessible name have the whole line`() {
    val label = BranchLine()
    val branch = "j3/a-very-long-name-for-a-branch-that-does-not-fit"
    val state = "2 ahead, 0 behind the start (feebd708)"
    val whole = "$branch · $state"
    label.say(branch, state)
    val taken = label.insets.left + label.insets.right + label.icon.iconWidth + label.iconTextGap
    label.setSize(taken + label.getFontMetrics(label.font).stringWidth("j3/…fit · $state") + 4, 20)
    val shown = label.text
    assertTrue(shown.endsWith(" · $state"), shown)
    assertTrue(shown.contains("…") && shown != whole, shown)
    assertEquals(whole, label.toolTipText)
    assertEquals(whole, label.getAccessibleContext().accessibleName)
    assertNotNull(label.icon, "the branch glyph")
    label.setSize(3000, 20)
    assertEquals(whole, label.text, "all of it comes back with room")
  }

  @Test
  fun `the words of the line pass 4_5 to 1 on the ground of the bottom of the window in both themes`() {
    for (dark in listOf(false, true)) {
      for (ink in branchLineInks(dark)) assertTrue(ink.readable, "${ink.line()} dark=$dark")
    }
  }

  /** Every `…` cut of [branch] that [branchLineFit] makes, over all rooms, keeps whole graphemes only. */
  private fun assertCutsWhole(branch: String) {
    val graphemes = java.text.BreakIterator.getCharacterInstance().let { it.setText(branch); val l = mutableListOf<String>(); var a = it.first(); var b = it.next(); while (b != java.text.BreakIterator.DONE) { l += branch.substring(a, b); a = b; b = it.next() }; l }
    for (room in 0..(branch.length + counts.length + 3) * 10 step 10) {
      val line = branchLineFit(branch, counts, room, tens)
      if (!line.contains("…") || !line.endsWith(" · $counts")) continue
      val name = line.removeSuffix(" · $counts")
      val head = name.substringBefore("…")
      val tail = name.substringAfter("…")
      assertTrue(graphemes.joinToString("").startsWith(head) && graphemes.joinToString("").endsWith(tail), "$name of $branch")
      val headCount = graphemes.runningFold("") { acc, g -> acc + g }
      assertTrue(head in headCount, "head '$head' of $branch is whole graphemes")
      assertTrue(tail in graphemes.runningFold("") { acc, g -> g + acc }.let { _ -> graphemes.indices.map { graphemes.drop(it).joinToString("") } + "" }, "tail '$tail' of $branch is whole graphemes")
    }
  }

  @Test
  fun `a cut never splits an emoji, a combining accent or a CJK name`() {
    assertCutsWhole("fix-\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00-\uD83D\uDE00\uD83D\uDE00-end")
    assertCutsWhole("e\u0301e\u0301e\u0301e\u0301-na\u0308me-e\u0301e\u0301e\u0301")
    assertCutsWhole("\u4FEE\u590D\u7C98\u8D34\u9519\u8BEF\u5206\u652F\u540D\u79F0")
    val letters: (String) -> Int = { it.codePointCount(0, it.length) * 10 }
    val line = branchLineFit("\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00", counts, 10 * (counts.length + 3 + 3), letters)
    assertTrue(line.startsWith("\uD83D\uDE00\u2026\uD83D\uDE00 \u00B7 "), line)
  }

  @Test
  fun `a name of one grapheme or two is cut without a broken character`() {
    assertEquals("a · $counts", branchLineFit("a", counts, 1000, tens))
    assertEquals("ab · $counts", branchLineFit("ab", counts, 1000, tens))
    val tight = 10 * (counts.length + 3 + 1)
    assertEquals(clipped(counts, tight, tens), branchLineFit("ab", counts, tight, tens), "two letters cannot be made shorter: the counts are cut")
    assertEquals(clipped(counts, tight, tens), branchLineFit("\uD83D\uDE00\uD83D\uDE00", counts, tight, tens))
  }

  @Test
  fun `the glyph shows only when the thread has a branch, and the line is the counts alone without one`() {
    val label = BranchLine()
    label.say("paste-fix", counts)
    assertNotNull(label.icon)
    label.say(null, counts)
    assertEquals(null, label.icon, "no glyph without a branch")
    label.setSize(3000, 20)
    assertEquals(counts, label.text)
    assertEquals(counts, label.toolTipText)
    label.say("paste-fix", counts)
    assertNotNull(label.icon, "the glyph comes back")
    assertEquals("paste-fix · $counts", label.toolTipText)
  }
}
