package j3.ui

import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.ListCellRenderer
import javax.swing.border.AbstractBorder
import javax.swing.plaf.basic.BasicComboBoxUI
import javax.swing.plaf.basic.BasicComboPopup
import javax.swing.plaf.basic.ComboPopup

/**
 * j3's select for Swing parts, drawn from [selectLook] as [J3Select] is for Compose parts: the field with its line,
 * corners and chevron, the 2 px accent ring with keyboard focus, and a list at the field's width or wider whose
 * chosen row has a tick. Arrow keys, typing, Enter and Esc work as in any combo box of the platform.
 */
class J3ComboBox<T> : ComboBox<T>() {
  init {
    isOpaque = false
  }

  override fun updateUI() {
    // The platform's look is replaced, also after a change of theme.
    setUI(J3ComboUI())
    renderer = J3SelectRenderer(this)
  }

  /** For the states sheet: drawn as focused by the keyboard, whatever has it. */
  internal var shownFocused = false

  // One choice, or none, is plain text ([choiceControl]): there is no list to open and nothing to focus.
  internal val single: Boolean get() = choiceControl(itemCount, grows = true, fits = false) == Control.TEXT

  override fun setPopupVisible(visible: Boolean) {
    super.setPopupVisible(visible && !single)
  }

  override fun isFocusable(): Boolean = super.isFocusable() && !single
}

/** Whether the theme in force is dark. */
internal fun darkTheme(): Boolean = !JBColor.isBright()

private fun Graphics.smooth(): Graphics2D = (create() as Graphics2D).apply {
  setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
  setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
}

/** The look of [combo] as it is now. */
private fun lookOf(combo: javax.swing.JComboBox<*>): SelectLook =
  selectLook(focused = combo.isFocusOwner || (combo as? J3ComboBox<*>)?.shownFocused == true, open = combo.isPopupVisible, enabled = combo.isEnabled, placeholder = combo.selectedItem == null, dark = darkTheme())

private class J3ComboUI : BasicComboBoxUI() {
  override fun installDefaults() {
    super.installDefaults()
    comboBox.border = null
    comboBox.isOpaque = false
  }

  override fun createArrowButton(): JButton = object : JButton() {
    init {
      isOpaque = false
      isFocusable = false
      isBorderPainted = false
      isContentAreaFilled = false
      border = null
    }

    override fun getPreferredSize() = Dimension(JBUI.scale(CHEVRON_BOX), JBUI.scale(CHEVRON_HEIGHT))

    override fun paintComponent(g: Graphics) {
      if ((comboBox as? J3ComboBox<*>)?.single == true) return
      val look = lookOf(comboBox)
      val g2 = g.smooth()
      val unit = JBUI.scale(KitSizes.ICON) / 24f
      val x0 = (width - JBUI.scale(KitSizes.ICON)) / 2f
      val y0 = (height - JBUI.scale(KitSizes.ICON)) / 2f
      g2.color = Color(look.chevron)
      g2.stroke = BasicStroke(2.6f * unit, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
      g2.draw(Path2D.Float().apply {
        moveTo(x0 + 6 * unit, y0 + 9 * unit)
        lineTo(x0 + 12 * unit, y0 + 15 * unit)
        lineTo(x0 + 18 * unit, y0 + 9 * unit)
      })
      g2.dispose()
    }
  }

  override fun getInsets() = JBUI.insets(SelectLookPadding.vertical + 1, SelectLookPadding.start, SelectLookPadding.vertical + 1, 0)

  override fun paint(g: Graphics, c: JComponent) {
    // Plain text: no field, no chevron.
    if ((comboBox as? J3ComboBox<*>)?.single == true) {
      super.paint(g, c)
      return
    }
    val look = lookOf(comboBox)
    val g2 = g.smooth()
    val arc = JBUI.scale(look.radius * 2).toFloat()
    val ring = look.ring
    val width = if (ring != null) JBUI.scale(look.ringWidth).toFloat() else JBUI.scale(look.lineWidth).toFloat()
    val shape = RoundRectangle2D.Float(width / 2, width / 2, c.width - width, c.height - width, arc, arc)
    look.ground?.let {
      g2.color = Color(it)
      g2.fill(shape)
    }
    (ring ?: look.line)?.let {
      g2.color = Color(it)
      g2.stroke = BasicStroke(width)
      g2.draw(shape)
    }
    g2.dispose()
    super.paint(g, c)
  }

  override fun paintCurrentValueBackground(g: Graphics, bounds: Rectangle, hasFocus: Boolean) {}

  override fun paintCurrentValue(g: Graphics, bounds: Rectangle, hasFocus: Boolean) {
    val look = lookOf(comboBox)
    val label = JLabel(comboBox.selectedItem?.toString().orEmpty()).apply {
      font = comboBox.font
      foreground = Color(look.text)
      isOpaque = false
    }
    currentValuePane.paintComponent(g, label, comboBox, bounds.x, bounds.y, bounds.width, bounds.height, false)
  }

  // As tall as one line of the value with the board's padding, not as tall as a row of the list.
  private fun fieldHeight(): Int = comboBox.getFontMetrics(comboBox.font).height + getInsets().let { it.top + it.bottom }

  override fun getMinimumSize(c: JComponent): Dimension = super.getMinimumSize(c).let { Dimension(it.width, fieldHeight()) }

  override fun getPreferredSize(c: JComponent): Dimension = super.getPreferredSize(c).let { Dimension(it.width, fieldHeight()) }

  override fun createPopup(): ComboPopup = object : BasicComboPopup(comboBox) {
    // A click on a select of one choice, which is plain text, opens nothing: the popup's own toggle comes here too.
    override fun show() {
      if ((comboBox as? J3ComboBox<*>)?.single == true) return
      super.show()
    }

    override fun configurePopup() {
      super.configurePopup()
      val list = selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = darkTheme()).list
      border = RoundLine(list.line, list.radius, list.padding)
      background = Color(list.ground)
    }

    override fun configureList() {
      super.configureList()
      list.background = Color(selectLook(false, true, true, false, darkTheme()).list.ground)
    }

    override fun computePopupBounds(px: Int, py: Int, pw: Int, ph: Int): Rectangle {
      // At the field's width or wider, never narrower.
      val content = list.preferredSize.width + insets.left + insets.right
      return super.computePopupBounds(px, py, popupWidth(pw, content), ph)
    }
  }
}

/** The padding of the field, from [selectLook]. */
private val SelectLookPadding = selectLook(false, false, true, false, true).padding

/** The line of the list: rounded, with the list's padding inside it. */
private class RoundLine(private val rgb: Int, private val radius: Int, private val inner: Int) : AbstractBorder() {
  override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, width: Int, height: Int) {
    val g2 = g.smooth()
    g2.color = Color(rgb)
    val arc = JBUI.scale(radius * 2).toFloat()
    g2.draw(RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, arc, arc))
    g2.dispose()
  }

  override fun getBorderInsets(c: Component) = JBUI.insets(inner + 1)
}

/** A row of the list ([listRowLook]): rounded, the row under the pointer or the keys filled, the chosen row with a tick at its end. */
private class J3SelectRenderer<T>(private val combo: ComboBox<T>) : ListCellRenderer<T> {
  override fun getListCellRendererComponent(list: JList<out T>, value: T?, index: Int, isSelected: Boolean, cellHasFocus: Boolean): Component {
    val look = selectLook(false, true, true, false, darkTheme()).list
    val chosen = index >= 0 && value == combo.selectedItem
    val row = listRowLook(chosen, under = isSelected && index >= 0, look)
    val ground = row.ground
    val words = JLabel(value?.toString().orEmpty()).apply {
      isOpaque = false
      font = list.font
      foreground = Color(row.text)
    }
    // One component is the whole row: its ground, the words at the start and the tick at the row's end.
    return object : javax.swing.JPanel(java.awt.BorderLayout(JBUI.scale(KitSpace.s3), 0)) {
      override fun paintComponent(g: Graphics) {
        if (ground != null) {
          val g2 = g.smooth()
          g2.color = Color(ground)
          val arc = JBUI.scale(look.rowRadius * 2).toFloat()
          g2.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), arc, arc))
          g2.dispose()
        }
      }
    }.apply {
      isOpaque = false
      border = JBUI.Borders.empty(KitSpace.s1, KitSpace.s2)
      add(words, java.awt.BorderLayout.CENTER)
      if (chosen) add(JLabel(com.intellij.icons.AllIcons.Actions.Checked), java.awt.BorderLayout.EAST)
    }
  }
}

private const val CHEVRON_BOX = KitSizes.ICON + KitSpace.s1
private const val CHEVRON_HEIGHT = KitSizes.ICON
