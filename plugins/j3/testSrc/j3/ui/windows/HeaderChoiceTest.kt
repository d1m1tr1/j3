package j3.ui.windows

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage

class HeaderChoiceTest {
  /** The column of the last pixel that [view] paints when it has [width] pixels, or -1. */
  private fun lastInk(view: javax.swing.JComponent, width: Int): Int {
    view.setSize(width, view.preferredSize.height)
    view.doLayout()
    val image = BufferedImage(width, view.height, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    view.paint(g)
    g.dispose()
    for (x in width - 1 downTo 0) for (y in 0 until image.height) if (image.getRGB(x, y) ushr 24 != 0) return x
    return -1
  }

  /**
   * The ink of [choice] at its preferred width must reach as far right as at a much wider one: nothing is cut. A
   * blank picture fails: the reference must have ink, and the chevron must lie right of the words.
   */
  private fun assertWhole(choice: HeaderChoice) {
    // The test has no pictures of the platform's icons: a block of the size of the chevron stands in for it.
    val size = choice.icon.iconWidth
    choice.icon = object : javax.swing.Icon {
      override fun paintIcon(c: java.awt.Component?, g: java.awt.Graphics, x: Int, y: Int) {
        g.color = java.awt.Color.WHITE
        g.fillRect(x, y, size, size)
      }

      override fun getIconWidth(): Int = size
      override fun getIconHeight(): Int = size
    }
    val wide = lastInk(choice, choice.preferredSize.width + 80)
    val wordsEnd = choice.insets.left + choice.getFontMetrics(choice.font).stringWidth(choice.text)
    assertTrue(wide > wordsEnd, "the reference shows no chevron: last ink $wide, words end $wordsEnd")
    assertEquals(wide, lastInk(choice, choice.preferredSize.width), "the chevron is cut")
    assertTrue(lastInk(choice, choice.preferredSize.width - 12) < wide, "a narrower select does cut it, so this check can fail")
  }

  @Test
  fun `the select of a scope is as wide as its words, its gap and its chevron, and paints its chevron whole`() {
    val choice = HeaderChoice { }.apply { text = "Uncommitted" }
    val icon = choice.icon
    val words = choice.getFontMetrics(choice.font).stringWidth("Uncommitted")
    val needed = choice.insets.left + words + choice.iconTextGap + icon.iconWidth + choice.insets.right
    assertTrue(choice.preferredSize.width >= needed, "preferred ${choice.preferredSize.width}, needed $needed")
    assertTrue(choice.minimumSize.width >= needed, "minimum ${choice.minimumSize.width}, needed $needed")
    assertWhole(choice)
  }

  @Test
  fun `the chevron of the select is whole at twice the scale too`() {
    com.intellij.ui.scale.JBUIScale.setUserScaleFactorForTest(2f)
    try {
      val choice = HeaderChoice { }.apply { text = "Uncommitted" }
      val needed = choice.insets.left + choice.getFontMetrics(choice.font).stringWidth("Uncommitted") + choice.iconTextGap + choice.icon.iconWidth + choice.insets.right
      assertTrue(choice.preferredSize.width >= needed, "preferred ${choice.preferredSize.width}, needed $needed")
      assertWhole(choice)
    }
    finally {
      com.intellij.ui.scale.JBUIScale.setUserScaleFactorForTest(1f)
    }
  }

  @Test
  fun `the scopes of a header keep the width of the select in them`() {
    val scopes = HeaderScopes({ }, { })
    scopes.show(emptyList(), 0, "Uncommitted", j3.ui.Control.SELECT, "tip")
    val select = scopes.choice.preferredSize.width
    assertTrue(scopes.preferredSize.width >= select + scopes.insets.left, "scopes ${scopes.preferredSize.width}, select $select")
    assertTrue(scopes.minimumSize.width >= scopes.preferredSize.width, "a toolbar may not squeeze the scopes below what they need")
  }

  private val measure = { text: String -> text.length * 10 }

  @Test
  fun `a select keeps its whole chevron, cuts its label at a whole character with dots, and is tight under four characters of room`() {
    // Border 8 and 8, gap 4, chevron 16: 36 pixels besides the label.
    val whole = selectFit("Since start", 150, 8, 8, 4, 16, measure)
    assertEquals(SelectFit("Since start", 8 + 110 + 4, tight = false), whole)
    val cut = selectFit("Since start", 36 + 70, 8, 8, 4, 16, measure)
    assertEquals("Since \u2026", cut.text)
    assertEquals(8 + 70 + 4, cut.iconX, "the chevron follows the label")
    val small = selectFit("Since start", 36 + 30, 8, 8, 4, 16, measure)
    assertEquals("Si\u2026", small.text)
    assertTrue(small.tight)
    assertFalse(selectFit("Since start", 36 + 40, 8, 8, 4, 16, measure).tight)
    // No room for the label: the chevron stays, inside what is seen.
    val none = selectFit("Since start", 20, 8, 8, 4, 16, measure)
    assertEquals("", none.text)
    assertTrue(none.iconX + 16 <= 20 && none.iconX >= 0, "$none")
    // A label of emoji is cut between whole characters.
    assertEquals("\uD83D\uDC4D\uD83C\uDFFD\u2026", selectFit("\uD83D\uDC4D\uD83C\uDFFDab", 36 + 50, 8, 8, 4, 16, measure).text)
  }

  /** A select as a toolbar shows it: its bounds are as wide as it asks, and what lies beyond [room] is cut by the panel round it. */
  private fun inToolbar(label: String, room: Int): Pair<HeaderChoice, javax.swing.JPanel> {
    val choice = HeaderChoice { }.apply { text = label }
    val size = choice.icon.iconWidth
    choice.icon = object : javax.swing.Icon {
      override fun paintIcon(c: java.awt.Component?, g: java.awt.Graphics, x: Int, y: Int) {
        g.color = java.awt.Color.WHITE
        g.fillRect(x, y, size, size)
      }

      override fun getIconWidth(): Int = size
      override fun getIconHeight(): Int = size
    }
    val toolbar = javax.swing.JPanel(null).apply { add(choice); setSize(room, 30) }
    choice.setBounds(0, 0, choice.preferredSize.width, choice.preferredSize.height)
    return choice to toolbar
  }

  @Test
  fun `at the widths of a narrow window the chevron is whole inside what the toolbar shows, and the totals give way first`() {
    // The room left to the select beside the title, the totals and the buttons, in a window of 300 and of 240 pixels.
    for (room in listOf(150, 110, 70, 40)) {
      val (choice, _) = inToolbar("Since start", room)
      val fit = choice.fitNow()
      assertTrue(fit.iconX >= 0 && fit.iconX + choice.icon.iconWidth <= room, "room $room: $fit")
      val image = BufferedImage(choice.width, choice.height, BufferedImage.TYPE_INT_ARGB)
      val g = image.createGraphics()
      g.clipRect(0, 0, room, choice.height)
      choice.paint(g)
      g.dispose()
      var inked = 0
      for (x in fit.iconX until fit.iconX + choice.icon.iconWidth) for (y in (choice.height - choice.icon.iconHeight) / 2 until (choice.height + choice.icon.iconHeight) / 2) if (image.getRGB(x, y) ushr 24 != 0) inked++
      assertEquals(choice.icon.iconWidth * choice.icon.iconHeight, inked, "room $room: the chevron is whole")
      assertTrue(fit.text == "Since start" || fit.text.endsWith("\u2026") || fit.text.isEmpty(), "room $room: ${fit.text}")
    }
    var told: Boolean? = null
    val (narrow, toolbar) = inToolbar("Since start", 150)
    narrow.onTight = { told = it }
    narrow.refit()
    assertEquals(null, told, "not tight with 150 pixels")
    // The window is made narrower: the toolbar is resized and the select is told by its ancestor.
    toolbar.setSize(60, 30)
    narrow.refit()
    assertEquals(true, told, "tight with 60 pixels")
    assertTrue(narrow.tight)
    // With the totals back their width is counted: the select is tight by the room it would have with them.
    narrow.givenBack = { 100 }
    narrow.refit()
    assertEquals(true, narrow.tight)
    val (wide, _) = inToolbar("Since start", 150)
    wide.refit()
    assertFalse(wide.tight)
  }
}
