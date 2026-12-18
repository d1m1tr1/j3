package j3.ui.files

import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.Icon

/**
 * The mark of a row that is a link: [base], and a small arrow that leaves it at its lower right, in the ink of what
 * is beside the point. The words under the pointer say where the link leads.
 */
internal class LinkMarkIcon(private val base: Icon) : Icon {
  private val ink = KitSwing.color(KitColor.InkMuted)
  private val arrow get() = JBUI.scale(KitSpace.s2 - 1)

  override fun getIconWidth(): Int = base.iconWidth + arrow + KitSwing.hairline

  override fun getIconHeight(): Int = base.iconHeight

  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    base.paintIcon(c, g, x, y)
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      g2.color = ink
      g2.stroke = java.awt.BasicStroke(KitSwing.glyphStroke, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND)
      // From lower left to upper right, with the head of an arrow at the upper right.
      val size = arrow.toFloat()
      val left = x + base.iconWidth + KitSwing.hairline.toFloat()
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
