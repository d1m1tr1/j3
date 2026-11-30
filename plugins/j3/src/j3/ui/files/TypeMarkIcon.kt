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

/**
 * The mark of a row that is a link: [base], and a small arrow that leaves it at its lower right, in the ink of what
 * is beside the point. The words under the pointer say where the link leads.
 */
internal class LinkMarkIcon(private val base: Icon) : Icon {
  private val ink = JBColor(J3Palette.dim.light, J3Palette.dim.dark)
  private val arrow get() = JBUI.scale(7)

  override fun getIconWidth(): Int = base.iconWidth + arrow + JBUI.scale(1)

  override fun getIconHeight(): Int = base.iconHeight

  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    base.paintIcon(c, g, x, y)
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      g2.color = ink
      g2.stroke = java.awt.BasicStroke(JBUI.scale(1.2f), java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND)
      // From lower left to upper right, with the head of an arrow at the upper right.
      val size = arrow.toFloat()
      val left = x + base.iconWidth + JBUI.scale(1).toFloat()
      val top = y + (iconHeight - size) / 2f
      val line = java.awt.geom.Path2D.Float()
      line.moveTo(left + 0.5f, top + size - 0.5f)
      line.lineTo(left + size - 0.5f, top + 0.5f)
      line.moveTo(left + size * 0.35f, top + 0.5f)
      line.lineTo(left + size - 0.5f, top + 0.5f)
      line.lineTo(left + size - 0.5f, top + size * 0.65f)
      g2.draw(line)
    }
    finally {
      g2.dispose()
    }
  }
}
