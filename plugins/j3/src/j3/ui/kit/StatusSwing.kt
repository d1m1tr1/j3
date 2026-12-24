package j3.ui.kit

import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.plaf.basic.BasicButtonUI
import j3.ui.kit.KitSwing.space as px

/** The limits keep a long title or many reported windows from taking the whole bar. */
internal const val STATUS_SELECTION_WIDTH = 220
internal const val STATUS_USAGE_WIDTH = 320
internal const val USAGE_CARD_WIDTH = 360

private val STATUS_HOST = Any()
private val STATUS_FOCUS = Any()
private val STATUS_KEYS = Any()

/** The platform gives its east panel the full preferred width, before it lays out the breadcrumbs. */
internal fun JComponent.statusHost(bar: JComponent?) {
  putClientProperty(STATUS_HOST, bar)
  if (this is JPanel) putClientProperty(STATUS_KEYS, StatusKeys(this))
}

private fun JComponent.statusWidth(ideal: Int): Int {
  val bar = getClientProperty(STATUS_HOST) as? JComponent ?: return ideal
  val east = parent ?: return ideal
  if (bar.width <= 0) return ideal
  val frame = bar.insets
  val edge = east.insets
  // Leave a quarter for the breadcrumb and subtract native widgets before sharing the rest.
  var room = bar.width - bar.width / 4 - frame.left - frame.right - edge.left - edge.right
  for (other in east.components) {
    if (!other.isVisible || other === this) continue
    if (other is JComponent && other.getClientProperty(STATUS_HOST) === bar) {
      // Only the facts consult usage. Usage has its own cap and never asks for the facts' preferred size.
      if (other !is JButton) continue
    }
    room -= other.preferredSize.width
  }
  return minOf(ideal, if (this is JButton) room.coerceAtLeast(0) / 3 else room.coerceAtLeast(0))
}

/** The host traverses widgets with Tab and Left/Right. Keep focus on the widget and select its actions with Up/Down. */
private class StatusKeys(private val panel: JPanel) : FocusAdapter() {
  private var current: JButton? = null

  init {
    panel.addFocusListener(this)
    bind(KeyEvent.VK_UP) { select(-1) }
    bind(KeyEvent.VK_DOWN) { select(1) }
    bind(KeyEvent.VK_ENTER) { select(0)?.doClick(0) }
    bind(KeyEvent.VK_SPACE) { select(0)?.doClick(0) }
  }

  private fun bind(code: Int, action: () -> Unit) {
    val key = KeyStroke.getKeyStroke(code, 0)
    panel.inputMap.put(key, key)
    panel.actionMap.put(key, object : AbstractAction() {
      override fun actionPerformed(event: ActionEvent) = action()
    })
  }

  override fun focusGained(e: FocusEvent) { select(0) }
  override fun focusLost(e: FocusEvent) { select(0) }

  fun select(step: Int): JButton? {
    val buttons = panel.components.filterIsInstance<JButton>()
    val shown = buttons.filter { it.isVisible && it.isEnabled && it.width > 0 && it.height > 0 }
    val index = shown.indexOf(current).coerceAtLeast(0)
    current = if (shown.isEmpty()) null else shown[(index + step).mod(shown.size)]
    panel.accessibleContext.accessibleName = current?.text
    for (button in buttons) {
      val ring = panel.hasFocus() && button === current
      if (button.getClientProperty(STATUS_FOCUS) != ring) {
        button.putClientProperty(STATUS_FOCUS, ring)
        button.repaint()
      }
    }
    return current
  }
}

internal val STATUS_DISABLED_TEXT_COLOR: KitColor = KitColor.InkMuted

/** Swing hosts the platform's file widgets and the index line alongside these kit items. */
internal class StatusSurface(private val fixed: KitSwingType? = null, private val dark: Boolean? = null) {
  val type get() = fixed ?: KitSwingType()
  fun color(token: KitColor): Color = if (dark == null) KitSwing.color(token) else swingColor(token, dark)

  fun label(): JLabel = JLabel().apply {
    putClientProperty("html.disable", true)
    font = type.secondary
    foreground = color(KitColor.InkMuted)
    addPropertyChangeListener("UI") { font = type.secondary }
  }

  fun action(
    text: String, maxWidth: Int, ink: KitColor = KitColor.InkMuted, framed: Boolean = false, onClick: () -> Unit,
  ): JButton = object : JButton(text) {
    override fun updateUI() {
      setUI(object : BasicButtonUI() {
        override fun paintText(g: Graphics, c: JComponent, textRect: java.awt.Rectangle, text: String) {
          val button = c as javax.swing.AbstractButton
          if (button.model.isEnabled) {
            super.paintText(g, c, textRect, text)
            return
          }
          val fm = g.getFontMetrics(button.font)
          val copy = g.create() as Graphics2D
          try {
            copy.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            copy.font = button.font
            copy.color = color(STATUS_DISABLED_TEXT_COLOR)
            copy.drawString(text, textRect.x, textRect.y + fm.ascent)
          }
          finally {
            copy.dispose()
          }
        }
      })
    }

    override fun getPreferredSize(): Dimension {
      val size = super.getPreferredSize()
      val high = if (framed) type.sizes.controlH else STATUS_BAR_H
      return Dimension(statusWidth(minOf(size.width, px(maxWidth))), maxOf(size.height, px(high)))
    }

    override fun paintComponent(g: Graphics) {
      val active = model.isRollover || model.isPressed
      val arc = px(KitRadius.control) * 2
      val copy = g.create() as Graphics2D
      try {
        copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        if (active && isEnabled) {
          copy.color = color(KitColor.SurfaceControl)
          copy.fillRoundRect(0, 0, width, height, arc, arc)
        }
        val focused = isEnabled && (hasFocus() || getClientProperty(STATUS_FOCUS) == true)
        if (framed || focused) {
          copy.color = color(when {
            !isEnabled -> KitColor.Border
            focused -> KitColor.FocusRing
            else -> KitColor.BorderStrong
          })
          copy.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
        }
      }
      finally {
        copy.dispose()
      }
      super.paintComponent(g)
    }
  }.apply {
    putClientProperty("html.disable", true)
    font = if (framed) type.body else type.secondary
    addPropertyChangeListener("UI") { font = if (framed) type.body else type.secondary }
    foreground = color(ink)
    model.addChangeListener { foreground = color(if (model.isRollover) KitColor.Ink else ink) }
    isOpaque = false
    isRolloverEnabled = true
    isContentAreaFilled = false
    isFocusPainted = false
    val inset = px(if (framed) KitSpace.s3 else KitSpace.s1)
    border = BorderFactory.createEmptyBorder(0, inset, 0, inset)
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    for (released in listOf(false, true)) {
      inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0, released), if (released) "released" else "pressed")
    }
    addActionListener { onClick() }
  }

  /** Keep a single baseline. Shorten the first item (breadcrumbs or selection) before the compact facts. */
  fun line(vararg items: JComponent): JPanel = object : JPanel(null) {
    init {
      background = color(KitColor.SurfaceFrame)
      border = BorderFactory.createEmptyBorder()
      for (item in items) add(item)
    }

    private fun shown() = components.filter { it.isVisible && it.preferredSize.width > 0 }

    override fun getPreferredSize(): Dimension {
      val parts = shown()
      val width = parts.sumOf { it.preferredSize.width } + px(KitSpace.s4) * (parts.size - 1).coerceAtLeast(0)
      val high = maxOf(px(STATUS_BAR_H), parts.maxOfOrNull { it.preferredSize.height } ?: 0)
      return Dimension(if (parts.isEmpty()) 0 else statusWidth(width + px(KitSpace.s3) * 2), high)
    }

    override fun getMinimumSize() = Dimension(0, preferredSize.height)

    override fun doLayout() {
      val gap = px(KitSpace.s4)
      val edge = minOf(px(KitSpace.s3), width / 2)
      var remaining = width - 2 * edge
      val items = components
      val widths = IntArray(items.size)
      var spacing = 0
      for (index in items.indices.reversed()) {
        val item = items[index]
        if (!item.isVisible || remaining <= spacing) continue
        val actual = minOf(remaining - spacing, item.preferredSize.width)
        if (actual == 0) continue
        widths[index] = actual
        remaining -= actual + spacing
        spacing = gap
      }
      var x = edge
      for ((index, item) in items.withIndex()) {
        val actual = widths[index]
        if (item is JButton) item.isFocusable = actual > 0
        if (actual == 0) item.setBounds(0, 0, 0, 0)
        else {
          item.setBounds(x, 0, actual, height)
          x += actual + gap
        }
      }
      (getClientProperty(STATUS_KEYS) as? StatusKeys)?.select(0)
    }
  }
}
