package j3.ui

import com.intellij.util.ui.JBUI
import j3.ui.kit.FOCUS_OFFSET_TOGGLE
import j3.ui.kit.FOCUS_RING
import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import j3.ui.kit.TOGGLE_H
import j3.ui.kit.TOGGLE_PAD
import j3.ui.kit.TOGGLE_THUMB
import j3.ui.kit.TOGGLE_W
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.JToggleButton

/**
 * A Swing toggle with the same track and thumb as [j3.ui.kit.KitToggle]. Its label supplies its accessible name.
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

  override fun getPreferredSize(): Dimension {
    val room = KitSwing.space(FOCUS_OFFSET_TOGGLE + FOCUS_RING) * 2
    return Dimension(KitSwing.space(TOGGLE_W) + room, KitSwing.space(TOGGLE_H) + room)
  }
  override fun getMinimumSize(): Dimension = preferredSize
  override fun getMaximumSize(): Dimension = preferredSize

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      val w = KitSwing.space(TOGGLE_W)
      val h = KitSwing.space(TOGGLE_H)
      val x0 = (width - w) / 2
      val y0 = (height - h) / 2
      val on = isSelected
      g2.color = KitSwing.color(when {
        !isEnabled -> KitColor.Border
        on -> KitColor.Accent
        else -> KitColor.BorderStrong
      })
      g2.fillRoundRect(x0, y0, w, h, h, h)
      val knob = KitSwing.space(TOGGLE_THUMB)
      val inset = KitSwing.space(TOGGLE_PAD)
      g2.color = KitSwing.color(when {
        !isEnabled -> KitColor.InkSubtle
        on -> KitColor.InkOnAccent
        else -> KitColor.Ink
      })
      g2.fillOval(x0 + if (on) w - knob - inset else inset, y0 + inset, knob, knob)
      if (isFocusOwner) {
        g2.color = KitSwing.color(KitColor.FocusRing)
        val stroke = KitSwing.space(FOCUS_RING).toFloat()
        g2.stroke = java.awt.BasicStroke(stroke)
        val room = minOf(x0, y0, KitSwing.space(FOCUS_OFFSET_TOGGLE + FOCUS_RING)).coerceAtLeast(0)
        g2.draw(focusRing(x0 - room, y0 - room, w + 2 * room, h + 2 * room, stroke))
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
