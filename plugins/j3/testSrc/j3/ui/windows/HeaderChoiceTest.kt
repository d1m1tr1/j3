package j3.ui.windows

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

  @Test
  fun `the select of a scope is as wide as its words, its gap and its chevron, and paints its chevron whole`() {
    val choice = HeaderChoice { }.apply { text = "Uncommitted" }
    val icon = choice.icon
    val words = choice.getFontMetrics(choice.font).stringWidth("Uncommitted")
    val needed = choice.insets.left + words + choice.iconTextGap + icon.iconWidth + choice.insets.right
    assertTrue(choice.preferredSize.width >= needed, "preferred ${choice.preferredSize.width}, needed $needed")
    assertTrue(choice.minimumSize.width >= needed, "minimum ${choice.minimumSize.width}, needed $needed")
    assertTrue(lastInk(choice, choice.preferredSize.width) <= choice.preferredSize.width - choice.insets.right, "the chevron is cut")
  }

  @Test
  fun `the chevron of the select is whole at twice the scale too`() {
    com.intellij.ui.scale.JBUIScale.setUserScaleFactorForTest(2f)
    try {
      val choice = HeaderChoice { }.apply { text = "Uncommitted" }
      val needed = choice.insets.left + choice.getFontMetrics(choice.font).stringWidth("Uncommitted") + choice.iconTextGap + choice.icon.iconWidth + choice.insets.right
      assertTrue(choice.preferredSize.width >= needed, "preferred ${choice.preferredSize.width}, needed $needed")
      assertTrue(lastInk(choice, choice.preferredSize.width) <= choice.preferredSize.width - choice.insets.right, "the chevron is cut")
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
}
