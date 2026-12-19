package j3.ui

import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.util.ui.JBUI
import com.intellij.ui.scale.JBUIScale
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.ui.kit.MENU_MIN_W
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.KeyStroke

private fun Graphics.smooth(): Graphics2D = (create() as Graphics2D).apply {
  setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
  setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
}

/** Named colour choices for the list filter and the label menu. */
internal class SwatchRow(on: Set<String>, private val onPick: (String) -> Unit) : JComponent() {
  var on: Set<String> = on
    set(value) {
      field = value
      repaint()
    }

  /** The swatch the keys are at, when the row has the focus. */
  private var at = LABELS.indexOfFirst { it in on }.coerceAtLeast(0)

  private val rowHeight get() = maxOf(KitSwing.space(SWATCH + KitSpace.s3), getFontMetrics(font).height + KitSwing.space(KitSpace.s1))

  override fun updateUI() {
    super.updateUI()
    font = KitSwingType().body
  }

  init {
    updateUI()
    isFocusable = true
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    javax.swing.ToolTipManager.sharedInstance().registerComponent(this)
    addMouseListener(object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) {
        val label = swatchAt(e.x, e.y, width, rowHeight) ?: return
        at = LABELS.indexOf(label)
        onPick(label)
      }
    })
    addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
    fun key(code: Int, run: () -> Unit) = registerKeyboardAction({ run() }, KeyStroke.getKeyStroke(code, 0), WHEN_FOCUSED)
    fun move(by: Int) {
      val old = at
      at = Math.floorMod(at + by, LABELS.size)
      getAccessibleContext().firePropertyChange(javax.accessibility.AccessibleContext.ACCESSIBLE_DESCRIPTION_PROPERTY, LABELS[old], LABELS[at])
      repaint()
    }
    key(KeyEvent.VK_LEFT) { move(-1) }
    key(KeyEvent.VK_RIGHT) { move(1) }
    key(KeyEvent.VK_UP) { move(-SWATCH_COLUMNS) }
    key(KeyEvent.VK_DOWN) { move(SWATCH_COLUMNS) }
    key(KeyEvent.VK_SPACE) { onPick(LABELS[at]) }
    key(KeyEvent.VK_ENTER) { onPick(LABELS[at]) }
  }

  /** The row says what it is, and which labels are on. */
  override fun getAccessibleContext(): javax.accessibility.AccessibleContext {
    if (accessibleContext == null) accessibleContext = object : AccessibleJComponent() {
      override fun getAccessibleDescription(): String = LABELS[at]
      override fun getAccessibleRole(): javax.accessibility.AccessibleRole = javax.accessibility.AccessibleRole.LIST
      override fun getAccessibleName(): String = "Colour label" + if (on.isEmpty()) "" else ": " + LABELS.filter { it in on }.joinToString(", ")
    }
    return accessibleContext
  }

  override fun getToolTipText(event: MouseEvent): String? = swatchAt(event.x, event.y, width, rowHeight)

  override fun getPreferredSize(): Dimension {
    val metrics = getFontMetrics(font)
    val cell = KitSwing.space(SWATCH + KitSpace.s3 * 3) + LABELS.maxOf { metrics.stringWidth(it) }
    return Dimension(cell * SWATCH_COLUMNS, rowHeight * (LABELS.size / SWATCH_COLUMNS))
  }

  override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)

  override fun paintComponent(g: Graphics) {
    val g2 = g.smooth()
    try {
      val dark = darkTheme()
      val unit = JBUIScale.scale(1f)
      val size = SWATCH * unit
      val line = rowHeight
      val metrics = g2.fontMetrics
      for ((k, label) in LABELS.withIndex()) {
        val left = (k % SWATCH_COLUMNS) * (width / SWATCH_COLUMNS) + KitSpace.s3 * unit
        val middle = (k / SWATCH_COLUMNS) * line + line / 2f
        val top = middle - size / 2f
        g2.color = KitSwing.color(KitColor.Ink)
        g2.drawString(label, left + size + KitSpace.s2 * unit, middle + (metrics.ascent - metrics.descent) / 2f)
        g2.color = KitSwing.argb((labelArgb(label, dark) ?: continue).toInt())
        g2.fill(Ellipse2D.Float(left, top, size, size))
        // The ring of a swatch that is on: a gap of the ground, then a line of the words' colour.
        if (label in on || (isFocusOwner && k == at)) {
          val focused = isFocusOwner && k == at
          g2.color = KitSwing.color(if (focused) KitColor.FocusRing else KitColor.Ink)
          val stroke = if (focused) j3.ui.kit.FOCUS_RING * unit else unit
          val inset = KitSpace.s0_5 * unit + stroke / 2
          g2.stroke = java.awt.BasicStroke(stroke)
          g2.draw(Ellipse2D.Float(left - inset, top - inset, size + inset * 2, size + inset * 2))
        }
      }
    }
    finally {
      g2.dispose()
    }
  }
}

/** A row of words of a list of j3's own: rounded, filled under the pointer and under the keys. */
internal class MenuRow(text: String, end: String = "", private val onClick: () -> Unit) :
  JPanel(java.awt.BorderLayout(KitSwing.space(KitSpace.s4), 0)) {
  private var under = false
  private val words = plainLabel(text)
  private val tail = plainLabel(end, secondary = true)

  var endText: String
    get() = tail.text
    set(value) {
      tail.text = value
    }

  init {
    isOpaque = false
    isFocusable = true
    border = JBUI.Borders.empty(KitSpace.s0_5, KitSpace.s2)
    getAccessibleContext().accessibleName = text
    add(words, java.awt.BorderLayout.CENTER)
    add(tail, java.awt.BorderLayout.EAST)
    addMouseListener(object : MouseAdapter() {
      override fun mouseEntered(e: MouseEvent) { under = true; repaint() }
      override fun mouseExited(e: MouseEvent) { under = false; repaint() }
      override fun mousePressed(e: MouseEvent) = onClick()
    })
    addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
    for (key in listOf(KeyEvent.VK_SPACE, KeyEvent.VK_ENTER)) registerKeyboardAction({ onClick() }, KeyStroke.getKeyStroke(key, 0), WHEN_FOCUSED)
  }

  override fun getPreferredSize(): Dimension {
    val wanted = super.getPreferredSize()
    return Dimension(wanted.width, maxOf(wanted.height, KitSwing.space(KitSwingType().sizes.row1)))
  }

  override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)

  override fun paintComponent(g: Graphics) {
    val selected = under || isFocusOwner
    tail.foreground = KitSwing.color(if (selected) KitColor.InkOnSelectionMuted else KitColor.InkMuted)
    if (!selected) return
    val g2 = g.smooth()
    try {
      g2.color = KitSwing.color(KitColor.Selection)
      val arc = KitSwing.space(KitRadius.control * 2).toFloat()
      g2.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), arc, arc))
    }
    finally {
      g2.dispose()
    }
  }
}

/** A project name can include text that looks like HTML. */
private fun plainLabel(value: String, secondary: Boolean = false): JLabel = object : JLabel() {
  init {
    putClientProperty("html.disable", true)
    text = value
  }

  override fun updateUI() {
    super.updateUI()
    font = if (secondary) KitSwingType().secondary else KitSwingType().body
    foreground = KitSwing.color(if (secondary) KitColor.InkMuted else KitColor.Ink)
  }
}

/** A line between menu groups. */
internal class MenuLine : JComponent() {
  override fun getPreferredSize(): Dimension = Dimension(0, KitSwing.space(KitSpace.s1 * 2) + lineWidth())
  override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)
  private fun lineWidth() = KitSwing.space(KitSpace.stroke.value.toInt())

  override fun paintComponent(g: Graphics) {
    g.color = KitSwing.color(KitColor.Border)
    val inset = KitSwing.space(KitSpace.s2)
    g.fillRect(inset, (height - lineWidth()) / 2, width - 2 * inset, lineWidth())
  }
}

/** A caption over a group of menu items. */
internal fun menuCaption(text: String): JLabel = plainLabel(text, secondary = true).apply {
  border = JBUI.Borders.empty(KitSpace.s1, KitSpace.s2)
  alignmentX = java.awt.Component.LEFT_ALIGNMENT
}

/** The panel for a menu with custom controls such as colour swatches. */
internal fun menuPanel(rows: List<JComponent>): JPanel = object : JPanel() {
  override fun getPreferredSize(): Dimension {
    val wanted = super.getPreferredSize()
    return Dimension(maxOf(wanted.width, KitSwing.space(MENU_MIN_W)), wanted.height)
  }

  override fun paintComponent(g: Graphics) {
    val g2 = g.smooth()
    try {
      val arc = KitSwing.space(KitRadius.popup * 2).toFloat()
      g2.color = KitSwing.color(KitColor.SurfaceIsland)
      g2.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), arc, arc))
      g2.color = KitSwing.color(KitColor.Border)
      val stroke = JBUIScale.scale(KitSpace.stroke.value)
      g2.stroke = java.awt.BasicStroke(stroke)
      g2.draw(RoundRectangle2D.Float(stroke / 2, stroke / 2, width - stroke, height - stroke, arc, arc))
    }
    finally {
      g2.dispose()
    }
  }
}.apply {
  layout = BoxLayout(this, BoxLayout.Y_AXIS)
  isOpaque = false
  border = JBUI.Borders.empty(KitSpace.s1)
  for (row in rows) {
    row.alignmentX = java.awt.Component.LEFT_ALIGNMENT
    add(row)
  }
}

/** A popup of a list of j3's own: no title, no frame of the platform, closed by a click outside and by Escape. */
internal fun menuPopup(panel: JPanel, focus: JComponent?): JBPopup =
  JBPopupFactory.getInstance().createComponentPopupBuilder(panel, focus)
    .setRequestFocus(true).setFocusable(true).setMovable(false).setResizable(false).setShowBorder(false).setShowShadow(true)
    .setCancelOnClickOutside(true).setCancelKeyEnabled(true)
    .createPopup()

/**
 * The list a colour label is picked from (board `RowMenu`): the swatches, the one of [current] with a ring, a
 * line, and `Default (no label)`. [onPick] is told the label, or null for the default, and the list closes.
 */
internal fun labelPopup(current: String?, onPick: (String?) -> Unit): JBPopup {
  var popup: JBPopup? = null
  fun pick(label: String?) {
    popup?.cancel()
    onPick(label)
  }
  val swatches = SwatchRow(setOfNotNull(labelNamed(current))) { pick(it) }
  val panel = menuPanel(listOf(swatches, MenuLine(), MenuRow(LABEL_DEFAULT) { pick(null) }))
  return menuPopup(panel, swatches).also { popup = it }
}
