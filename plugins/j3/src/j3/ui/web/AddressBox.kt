package j3.ui.web

import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.plaf.basic.BasicTextFieldUI

/** The height of the field and of the buttons of the bar, and of the bar itself, in px at 100 %. */
internal const val BAR_CONTROL = 28
internal const val BAR_HEIGHT = 40

/**
 * The address on one line. Its text is always the whole address, or the path of a file: copying, the screen reader and the
 * keys have it. Only the drawing is shorter while the field has no focus ([fitAddress]).
 */
internal class AddressField(font: Font) : JTextField() {
  /** The path of the file that the page is from; null for a page of the web. */
  var localFile: String? = null

  /** Whether the user is in the field. A window behind keeps what they typed, and draws it as an address that is not edited. */
  var active = false
    private set
  private var pressed = false

  init {
    isOpaque = false
    border = null
    this.font = font
    foreground = KitSwing.color(KitColor.Ink)
    caretColor = foreground
    selectionColor = KitSwing.color(KitColor.Selection)
    selectedTextColor = foreground
    getAccessibleContext().accessibleName = browserWord("address")
    addFocusListener(object : FocusAdapter() {
      override fun focusGained(event: FocusEvent) {
        active = true
        if (event.cause == FocusEvent.Cause.TRAVERSAL_FORWARD || event.cause == FocusEvent.Cause.TRAVERSAL_BACKWARD) selectWhole()
        repaint()
      }

      override fun focusLost(event: FocusEvent) {
        active = false
        pressed = false
        repaint()
      }
    })
    addMouseListener(object : MouseAdapter() {
      override fun mouseReleased(event: MouseEvent) {
        // The press that brought the focus selects all; a drag selected what it covers.
        if (pressed && selectionStart == selectionEnd) selectWhole()
        pressed = false
      }
    })
  }

  override fun processMouseEvent(event: MouseEvent) {
    if (event.id == MouseEvent.MOUSE_PRESSED) pressed = !active && SwingUtilities.isLeftMouseButton(event)
    super.processMouseEvent(event)
  }

  /** Selects the whole address, with its start in sight. */
  fun selectWhole() {
    caretPosition = document.length
    moveCaretPosition(0)
    scrollOffset = 0
  }

  /** The plain field: the look of the bar is that of [AddressBox]. */
  override fun updateUI() = setUI(BasicTextFieldUI())

  override fun getMinimumSize() = Dimension(0, preferredSize.height)

  /** What is drawn without the focus in [room]. */
  fun drawn(room: Int = width): AddressText = getFontMetrics(font).let { metrics -> fitAddress(addressText(text, localFile), room, metrics::stringWidth) }

  override fun paintComponent(g: Graphics) {
    if (active && text.isNotEmpty()) {
      super.paintComponent(g)
      return
    }
    // The caret of an empty field is drawn too.
    if (active) super.paintComponent(g)
    val copy = g.create() as Graphics2D
    try {
      com.intellij.util.ui.GraphicsUtil.setupAntialiasing(copy)
      val metrics = copy.getFontMetrics(font)
      copy.font = font
      val line = (height - metrics.height) / 2 + metrics.ascent
      if (text.isEmpty()) {
        copy.color = KitSwing.color(KitColor.InkMuted)
        copy.drawString(browserWord("address.empty"), 0, line)
        return
      }
      val parts = drawn()
      var x = 0
      // Each part by itself: a text that runs from right to left stays in its place.
      for ((part, color) in listOf(parts.before to KitColor.InkMuted, parts.strong to KitColor.Ink, parts.after to KitColor.InkMuted)) {
        if (part.isEmpty()) continue
        copy.color = KitSwing.color(color)
        copy.drawString(part, x, line)
        x += metrics.stringWidth(part)
      }
    }
    finally {
      copy.dispose()
    }
  }
}

/** The edge around the [field], with [mark] before it. */
internal class AddressBox(private val field: AddressField, mark: JComponent) : JPanel(BorderLayout(KitSwing.space(KitSpace.s1), 0)) {
  init {
    isOpaque = false
    border = com.intellij.util.ui.JBUI.Borders.empty(1, KitSpace.s0_5, 1, KitSpace.s2)
    add(mark, BorderLayout.WEST)
    add(field, BorderLayout.CENTER)
    field.addFocusListener(object : FocusAdapter() {
      override fun focusGained(e: FocusEvent) = repaint()
      override fun focusLost(e: FocusEvent) = repaint()
    })
  }

  /** The same height for every address. A larger font of the interface gets the room that its line needs. */
  override fun getPreferredSize() = Dimension(KitSwing.space(150), maxOf(KitSwing.space(BAR_CONTROL), field.getFontMetrics(field.font).height + KitSwing.space(KitSpace.s1_5)))

  override fun paintComponent(g: Graphics) {
    val copy = g.create() as Graphics2D
    try {
      copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      copy.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      val stroke = KitSwing.space(if (field.active) 2 else 1).toDouble()
      val arc = KitSwing.space(KitRadius.control) * 2.0
      copy.color = KitSwing.color(if (field.active) KitColor.FocusRing else KitColor.BorderStrong)
      copy.stroke = BasicStroke(stroke.toFloat())
      copy.draw(RoundRectangle2D.Double(stroke / 2, stroke / 2, width - stroke, height - stroke, arc, arc))
    }
    finally {
      copy.dispose()
    }
  }
}
