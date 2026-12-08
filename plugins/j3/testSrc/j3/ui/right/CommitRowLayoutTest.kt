package j3.ui.right

import j3.ui.diff.OutlineButton
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.swing.JPanel

class CommitRowLayoutTest {
  @Test
  fun `the row wraps when Generate and the buttons do not fit side by side`() {
    assertFalse(commitRowWraps(60, 200, 8, 268))
    assertTrue(commitRowWraps(60, 200, 8, 267))
    assertFalse(commitRowWraps(60, 200, 8, 1000))
  }

  private class Row {
    val generate = OutlineButton("Generate", small = true, bare = true)
    val commit = OutlineButton(commitLabel(false))
    val push = OutlineButton("Commit and Push…", inverse = true)
    val panel = JPanel(CommitRowLayout(8, 4, 6)).apply { add(generate); add(commit); add(push) }
    val all get() = listOf(generate, commit, push)

    fun at(width: Int): Row {
      panel.setSize(width, panel.getPreferredSize().height)
      // The height depends on the width: the parent asks again, as it does after a layout.
      panel.setSize(width, panel.preferredSize.height)
      panel.doLayout()
      return this
    }

    fun assertWhole(width: Int) {
      val height = panel.preferredSize.height
      for (button in all) {
        assertTrue(button.x >= 0 && button.x + button.width <= width, "${button.text} is inside the width $width: ${button.bounds}")
        assertTrue(button.y >= 0 && button.y + button.height <= height, "${button.text} is inside the height $height: ${button.bounds}")
        assertEquals(button.preferredSize.height, button.height)
      }
      for (a in all) for (b in all) if (a !== b) assertFalse(a.bounds.intersects(b.bounds), "${a.text} and ${b.text} do not overlap")
    }
  }

  @Test
  fun `at a wide width Generate is at the left and the buttons at the right on one row`() {
    val row = Row().at(600)
    assertEquals(0, row.generate.x)
    assertEquals(600, row.push.x + row.push.width)
    assertEquals(row.commit.x + row.commit.width + 6, row.push.x)
    assertEquals(row.all.maxOf { it.preferredSize.height }, row.panel.preferredSize.height)
    row.assertWhole(600)
  }

  @Test
  fun `at a narrow width the buttons take a row under Generate`() {
    val probe = Row()
    val buttons = probe.commit.preferredSize.width + 6 + probe.push.preferredSize.width
    val row = Row().at(buttons + 4)
    assertTrue(row.commit.y >= row.generate.y + row.generate.height)
    assertEquals(row.commit.y, row.push.y)
    row.assertWhole(buttons + 4)
    assertEquals(listOf(row.generate, row.commit, row.push), row.panel.components.toList())
  }

  @Test
  fun `at the width of the widest button each button has a row of its own and none is clipped`() {
    val probe = Row()
    val widest = probe.all.maxOf { it.preferredSize.width }
    val row = Row().at(widest)
    assertTrue(row.commit.y >= row.generate.y + row.generate.height)
    assertTrue(row.push.y >= row.commit.y + row.commit.height, "Commit and Push… is under Commit")
    assertEquals(widest, row.push.x + row.push.width)
    row.assertWhole(widest)
    assertEquals(row.push.y + row.push.height, row.panel.preferredSize.height, "the height holds the last row")
  }

  @Test
  fun `a button that is not on show takes no room and leaves no row`() {
    val probe = Row()
    val commitOnly = probe.commit.preferredSize.width
    // Push is hidden: Commit alone at the right, on the row of Generate, though the two would not fit with Push.
    val wide = Row().apply { push.isVisible = false }.at(probe.generate.preferredSize.width + 8 + commitOnly)
    assertEquals(wide.generate.y + wide.generate.height / 2, wide.commit.y + wide.commit.height / 2)
    assertTrue(wide.generate.x + wide.generate.width + 8 <= wide.commit.x, "side by side")
    assertEquals(wide.commit.x + wide.commit.width, wide.panel.width, "Commit is at the right edge")
    assertEquals(wide.all.filter { it !== wide.push }.maxOf { it.preferredSize.height }, wide.panel.preferredSize.height, "no row for the hidden button")
    // Generate hidden: the buttons alone, at the right.
    val buttons = Row().apply { generate.isVisible = false }.at(400)
    assertEquals(400, buttons.push.x + buttons.push.width)
    assertEquals(0, buttons.panel.preferredSize.height - buttons.all.filter { it !== buttons.generate }.maxOf { it.preferredSize.height })
    // Both buttons hidden: Generate is alone at the left, and a narrow row does not wrap.
    val alone = Row().apply { commit.isVisible = false; push.isVisible = false }.at(alone().generate.preferredSize.width)
    assertEquals(0, alone.generate.x)
    assertEquals(alone.generate.preferredSize.height, alone.panel.preferredSize.height)
  }

  private fun alone() = Row()
}
