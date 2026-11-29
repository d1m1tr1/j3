package j3.ui.files

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import j3.ui.J3Palette
import j3.ui.Shade
import j3.ui.right.MarkTone
import j3.ui.right.TypeMark
import java.awt.Component
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.Icon

/** The ground and the letters of a type mark of [tone]. */
internal fun markShades(tone: MarkTone): Pair<Shade, Shade> = when (tone) {
  MarkTone.BLUE -> J3Palette.markBlueGround to J3Palette.markBlueText
  MarkTone.VIOLET -> J3Palette.markVioletGround to J3Palette.markVioletText
  MarkTone.GREEN -> J3Palette.markGreenGround to J3Palette.markGreenText
  MarkTone.AMBER -> J3Palette.markAmberGround to J3Palette.markAmberText
  MarkTone.GREY -> J3Palette.markGreyGround to J3Palette.markGreyText
}

/**
 * A type mark as the boards draw it: letters of 9 px, bold, on a rounded ground of the mark's tone, 3 px beside
 * them. The tree of Files and the tab of a file draw the same one.
 */
internal class TypeMarkIcon(private val mark: TypeMark) : Icon {
  private val font: Font get() = JBFont.label().deriveFont(Font.BOLD, JBUI.scale(9).toFloat())
  private val ground: JBColor
  private val letters: JBColor

  init {
    val (back, text) = markShades(mark.tone)
    ground = JBColor(back.light, back.dark)
    letters = JBColor(text.light, text.dark)
  }

  private fun textWidth(c: Component?): Int {
    val metrics = (c ?: javax.swing.JLabel()).getFontMetrics(font)
    return metrics.stringWidth(mark.text)
  }

  override fun getIconWidth(): Int = textWidth(null) + JBUI.scale(6)

  override fun getIconHeight(): Int = JBUI.scale(13)

  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
      g2.color = ground
      val arc = JBUI.scale(3) * 2
      g2.fillRoundRect(x, y, iconWidth, iconHeight, arc, arc)
      g2.font = font
      g2.color = letters
      val metrics = g2.fontMetrics
      g2.drawString(mark.text, x + JBUI.scale(3), y + (iconHeight - metrics.height) / 2 + metrics.ascent)
    }
    finally {
      g2.dispose()
    }
  }

  override fun equals(other: Any?): Boolean = other is TypeMarkIcon && other.mark == mark

  override fun hashCode(): Int = mark.hashCode()
}
