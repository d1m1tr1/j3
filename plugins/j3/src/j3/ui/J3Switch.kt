package j3.ui

import com.intellij.util.ui.JBUI
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.JToggleButton

/**
 * The switch of the boards on a Swing page, as [j3.settings.PageSwitch] draws it in Compose: 28 by 16, the knob of 12
 * at the left when off and at the right when on, the ground in the accent when on. A toggle button underneath, so the
 * keyboard, the focus and a screen reader treat it as one; it draws no words, the row's label names it ([name]).
 * [turned] hears a click, not a change made by the owner through [on].
 */
class J3Switch(name: String, private val turned: (Boolean) -> Unit) : JToggleButton() {
  private var quiet = false

  init {
    isContentAreaFilled = false
    isBorderPainted = false
    isFocusPainted = false
    isRolloverEnabled = false
    border = JBUI.Borders.empty()
    isOpaque = false
    getAccessibleContext().accessibleName = name
    toolTipText = null
    addItemListener { if (!quiet) turned(isSelected) }
  }

  /** What the owner shows: set without a word back to it. */
  var on: Boolean
    get() = isSelected
    set(value) {
      quiet = true
      try { isSelected = value } finally { quiet = false }
    }

  override fun getPreferredSize(): Dimension = Dimension(JBUI.scale(28), JBUI.scale(16))
  override fun getMinimumSize(): Dimension = preferredSize
  override fun getMaximumSize(): Dimension = preferredSize

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      val w = JBUI.scale(28)
      val h = JBUI.scale(16)
      val x0 = (width - w) / 2
      val y0 = (height - h) / 2
      val on = isSelected
      // Off when the setting does not apply: drawn faint.
      if (!isEnabled) g2.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.45f)
      g2.color = if (on) J3Colors.accent else J3Colors.strongLine
      g2.fillRoundRect(x0, y0, w, h, h, h)
      val knob = JBUI.scale(12)
      val inset = JBUI.scale(2)
      // White in both states, as the board draws it.
      g2.color = J3Colors.onAccent
      g2.fillOval(x0 + if (on) w - knob - inset else inset, y0 + inset, knob, knob)
      if (isFocusOwner) {
        g2.color = if (on) J3Colors.onAccent else J3Colors.accent
        val stroke = JBUI.scale(1).toFloat()
        g2.stroke = java.awt.BasicStroke(stroke)
        g2.draw(focusRing(x0, y0, w, h, stroke))
      }
    } finally {
      g2.dispose()
    }
  }
}

/** The focus ring of a switch at [x], [y] of [w] by [h]: its path inset by half the [stroke], so no part of it is cut. */
internal fun focusRing(x: Int, y: Int, w: Int, h: Int, stroke: Float): java.awt.geom.RoundRectangle2D.Float {
  val half = stroke / 2
  val arc = h - stroke
  return java.awt.geom.RoundRectangle2D.Float(x + half, y + half, w - stroke, h - stroke, arc, arc)
}
