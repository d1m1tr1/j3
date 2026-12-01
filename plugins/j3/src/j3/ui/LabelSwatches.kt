package j3.ui

import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.util.ui.JBUI
import java.awt.Color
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

/*
 * The swatches of the colour labels as the board `RowMenu` draws them: eight circles in a row, the ones that are
 * on with a ring; and the list a label is picked from, the swatches over `Default (no label)`. Used by the row's
 * menu, by the Details window and by the list's filter.
 */

private fun Graphics.smooth(): Graphics2D = (create() as Graphics2D).apply {
  setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
  setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
}

/** The row of swatches. [on] are the labels drawn with a ring; a click or Space on a swatch tells [onPick] its label. Left and Right go from swatch to swatch. */
internal class SwatchRow(on: Set<String>, private val onPick: (String) -> Unit) : JComponent() {
  var on: Set<String> = on
    set(value) {
      field = value
      repaint()
    }

  /** The swatch the keys are at, when the row has the focus. */
  private var at = LABELS.indexOfFirst { it in on }.coerceAtLeast(0)

  init {
    isFocusable = true
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    javax.swing.ToolTipManager.sharedInstance().registerComponent(this)
    addMouseListener(object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) {
        val label = swatchAt((e.x / JBUI.scale(1f)).toInt()) ?: return
        at = LABELS.indexOf(label)
        onPick(label)
      }
    })
    addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
    fun key(code: Int, run: () -> Unit) = registerKeyboardAction({ run() }, KeyStroke.getKeyStroke(code, 0), WHEN_FOCUSED)
    key(KeyEvent.VK_LEFT) { at = Math.floorMod(at - 1, LABELS.size); repaint() }
    key(KeyEvent.VK_RIGHT) { at = Math.floorMod(at + 1, LABELS.size); repaint() }
    key(KeyEvent.VK_SPACE) { onPick(LABELS[at]) }
    key(KeyEvent.VK_ENTER) { onPick(LABELS[at]) }
  }

  /** The row says what it is, and which labels are on. */
  override fun getAccessibleContext(): javax.accessibility.AccessibleContext {
    if (accessibleContext == null) accessibleContext = object : AccessibleJComponent() {
      override fun getAccessibleRole(): javax.accessibility.AccessibleRole = javax.accessibility.AccessibleRole.LIST
      override fun getAccessibleName(): String = "Colour label" + if (on.isEmpty()) "" else ": " + LABELS.filter { it in on }.joinToString(", ")
    }
    return accessibleContext
  }

  override fun getToolTipText(event: MouseEvent): String? = swatchAt((event.x / JBUI.scale(1f)).toInt())

  override fun getPreferredSize(): Dimension =
    Dimension(JBUI.scale(2 * SWATCH_PAD + LABELS.size * SWATCH + (LABELS.size - 1) * SWATCH_GAP), JBUI.scale(SWATCH + 12))

  override fun paintComponent(g: Graphics) {
    val g2 = g.smooth()
    try {
      val dark = darkTheme()
      val unit = JBUI.scale(1f)
      val size = SWATCH * unit
      val top = (height - size) / 2f
      for ((k, label) in LABELS.withIndex()) {
        val left = (SWATCH_PAD + k * (SWATCH + SWATCH_GAP)) * unit
        g2.color = Color((labelArgb(label, dark) ?: continue).toInt(), true)
        g2.fill(Ellipse2D.Float(left, top, size, size))
        // The ring of a swatch that is on: a gap of the ground, then a line of the words' colour.
        if (label in on || (isFocusOwner && k == at)) {
          g2.color = if (label in on) Color(if (dark) J3Palette.text.dark else J3Palette.text.light) else JBUI.CurrentTheme.Focus.focusColor()
          g2.stroke = java.awt.BasicStroke(unit)
          g2.draw(Ellipse2D.Float(left - 2.5f * unit, top - 2.5f * unit, size + 5 * unit, size + 5 * unit))
        }
      }
    }
    finally {
      g2.dispose()
    }
  }
}

/** A row of words of a list of j3's own: rounded, filled under the pointer and under the keys. */
internal class MenuRow(text: String, private val end: String = "", private val onClick: () -> Unit) : JPanel(java.awt.BorderLayout(JBUI.scale(16), 0)) {
  private var under = false
  private val words = JLabel(text)
  private val tail = JLabel(end)

  var endText: String
    get() = tail.text
    set(value) {
      tail.text = value
    }

  init {
    isOpaque = false
    isFocusable = true
    border = JBUI.Borders.empty(4, 10)
    tail.font = JBUI.Fonts.smallFont()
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

  override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)

  override fun paintComponent(g: Graphics) {
    val dark = darkTheme()
    val look = popupRowLook(chosen = false, under = under || isFocusOwner, enabled = true, dark = dark)
    words.foreground = Color(look.text)
    tail.foreground = Color(if (dark) POPUP_KEY.dark else POPUP_KEY.light)
    val ground = look.ground ?: return
    val g2 = g.smooth()
    g2.color = Color(ground)
    val arc = JBUI.scale(12).toFloat()
    g2.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), arc, arc))
    g2.dispose()
  }
}

/** A line between two parts of a list of j3's own. */
internal class MenuLine : JComponent() {
  override fun getPreferredSize(): Dimension = Dimension(0, JBUI.scale(7))
  override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, JBUI.scale(7))
  override fun paintComponent(g: Graphics) {
    g.color = Color(if (darkTheme()) J3Palette.line.dark else J3Palette.line.light)
    g.fillRect(0, height / 2, width, 1)
  }
}

/** A small caption over a part of a list of j3's own: 11 px, dim. */
internal fun menuCaption(text: String): JLabel = JLabel(text).apply {
  font = JBUI.Fonts.label(11f)
  foreground = Color(if (darkTheme()) J3Palette.dim.dark else J3Palette.dim.light)
  border = JBUI.Borders.empty(3, 10)
  alignmentX = java.awt.Component.LEFT_ALIGNMENT
}

/** The panel of a list of j3's own, with the ground, the line and the corners of the list of a select; [rows] top to bottom. */
internal fun menuPanel(rows: List<JComponent>): JPanel {
  val look = selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = darkTheme()).list
  return object : JPanel() {
    override fun paintComponent(g: Graphics) {
      val g2 = g.smooth()
      val arc = JBUI.scale(look.radius * 2).toFloat()
      g2.color = Color(look.ground)
      g2.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), arc, arc))
      g2.color = Color(look.line)
      g2.draw(RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc))
      g2.dispose()
    }
  }.apply {
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
    isOpaque = false
    border = JBUI.Borders.empty(look.padding)
    for (row in rows) {
      row.alignmentX = java.awt.Component.LEFT_ALIGNMENT
      add(row)
    }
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
