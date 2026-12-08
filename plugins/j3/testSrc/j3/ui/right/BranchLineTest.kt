package j3.ui.right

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
}
