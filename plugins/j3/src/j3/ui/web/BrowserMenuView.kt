package j3.ui.web

import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.kitType
import java.awt.BasicStroke
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Insets
import java.awt.RenderingHints
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.JComponent
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.SwingUtilities
import javax.swing.border.AbstractBorder
import javax.swing.event.MenuKeyEvent
import javax.swing.event.MenuKeyListener

private const val MENU_WIDTH = 260
private const val MENU_WIDEST = 480
private const val ICON = 16

/**
 * The [groups] of rows as a menu with the look of the board: the rows know nothing of what they do. [run] is called for a
 * press, [lists] gives the rows of a row that opens a list, [zoom] and [changeZoom] are for the row of the zoom.
 */
internal fun browserMenuView(
  groups: List<List<BrowserRow>>, zoom: () -> Int = { 100 }, changeZoom: (Int) -> Unit = {}, lists: (BrowserAct) -> List<JMenuItem>? = { null }, run: (BrowserAct) -> Unit,
): JPopupMenu = dressed(JPopupMenu()).apply {
  for ((index, group) in groups.withIndex()) {
    if (index > 0) add(MenuLine())
    for (row in group) {
      val list = lists(row.act)
      val item = when {
        row.act == BrowserAct.ZOOM -> ZoomRow(row.words, row.icon, zoom, changeZoom)
        list != null -> menuList(row.words, row.icon, list)
        else -> menuRow(row.words, row.icon, row.key) { run(row.act) }
      }
      item.isEnabled = row.enabled
      item.toolTipText = row.tip
      add(item)
    }
  }
}

internal fun menuRow(words: String, icon: String? = null, key: String = "", run: () -> Unit): JMenuItem = object : JMenuItem() {
  override fun getPreferredSize() = rowSize(this, words, key)
  override fun getMaximumSize() = Dimension(Short.MAX_VALUE.toInt(), preferredSize.height)
  override fun paintComponent(g: Graphics) = paintRow(g, this, icon, key, isArmed)
}.apply {
  dress(this, words)
  addActionListener { run() }
}

/** A row that opens the list of [rows] beside it. */
internal fun menuList(words: String, icon: String?, rows: List<JComponent>): JMenu = object : JMenu() {
  override fun getPreferredSize() = rowSize(this, words, "")
  override fun getMaximumSize() = Dimension(Short.MAX_VALUE.toInt(), preferredSize.height)
  override fun paintComponent(g: Graphics) = paintRow(g, this, icon, "", isSelected, opens = true)
}.apply {
  dress(this, words)
  dressed(popupMenu)
  for (row in rows) popupMenu.add(row)
}

private fun dress(item: JMenuItem, words: String) {
  item.putClientProperty("html.disable", true)
  item.text = words
  item.font = UIUtil.getLabelFont()
  item.isOpaque = false
  item.border = JBUI.Borders.empty()
}

internal fun dressed(menu: JPopupMenu) = menu.apply {
  background = KitSwing.color(KitColor.SurfaceIsland)
  border = MenuEdge()
}

/** The room of the longest row, and of its key or its mark at the end. */
private fun rowSize(item: JMenuItem, words: String, key: String): Dimension {
  val metrics = item.getFontMetrics(item.font)
  val end = if (key.isEmpty()) ICON else metrics.stringWidth(key)
  val wide = metrics.stringWidth(words) + end + KitSwing.space(ICON + 3 * KitSpace.s2 + KitSpace.s3)
  return Dimension(wide.coerceIn(KitSwing.space(MENU_WIDTH), KitSwing.space(MENU_WIDEST)), maxOf(KitSwing.space(KitSizes.ROW1), metrics.height + KitSwing.space(KitSpace.s0_5)))
}

private fun small(font: Font) = font.deriveFont(kitType(font.size).secondary.size.toFloat())

private fun Graphics.smooth(draw: Graphics2D.() -> Unit) {
  val copy = create() as Graphics2D
  try {
    com.intellij.util.ui.GraphicsUtil.setupAntialiasing(copy)
    copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    copy.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    copy.draw()
  }
  finally {
    copy.dispose()
  }
}

private fun paintRow(g: Graphics, item: JMenuItem, icon: String?, key: String, chosen: Boolean, opens: Boolean = false) = g.smooth {
  val on = item.isEnabled
  val gap = KitSwing.space(KitSpace.s2)
  if (chosen && on) {
    color = KitSwing.color(KitColor.Selection)
    val arc = KitSwing.space(KitRadius.control) * 2
    fillRoundRect(0, 0, item.width, item.height, arc, arc)
  }
  val metrics = getFontMetrics(item.font)
  val line = (item.height - metrics.height) / 2 + metrics.ascent
  var x = gap
  fun mark(name: String, at: Int) = BrowserIcons.of(name).let { it.paintIcon(item, this, at, (item.height - it.iconHeight) / 2) }
  if (icon != null) {
    if (!on) composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.7f)
    mark(icon, x)
    composite = java.awt.AlphaComposite.SrcOver
    x += KitSwing.space(ICON) + gap
  }
  var end = item.width - gap
  if (opens) {
    end -= KitSwing.space(ICON)
    mark("right", end)
  }
  if (key.isNotEmpty()) {
    font = small(item.font)
    end -= fontMetrics.stringWidth(key)
    color = KitSwing.color(if (!on) KitColor.InkSubtle else if (chosen) KitColor.InkOnSelectionMuted else KitColor.InkMuted)
    drawString(key, end, line)
  }
  font = item.font
  color = KitSwing.color(if (on) KitColor.Ink else KitColor.InkSubtle)
  drawString(SwingUtilities.layoutCompoundLabel(metrics, item.text.orEmpty(), null, 0, 2, 0, 2, java.awt.Rectangle(x, 0, end - gap - x, item.height), java.awt.Rectangle(), java.awt.Rectangle(), 0), x, line)
}

/** The zoom: minus, the number and plus at the end of the row. The menu stays open for it, by the mouse and by ←, → and Enter. */
internal class ZoomRow(words: String, private val mark: String, private val percent: () -> Int, private val change: (Int) -> Unit) : JMenuItem() {
  init {
    dress(this, words)
    named()
    addMenuKeyListener(object : MenuKeyListener {
      override fun menuKeyPressed(event: MenuKeyEvent) {
        if (!isArmed) return
        when (event.keyCode) {
          KeyEvent.VK_LEFT -> turn(-1)
          KeyEvent.VK_RIGHT -> turn(1)
          KeyEvent.VK_ENTER, KeyEvent.VK_SPACE -> turn(0)
          else -> return
        }
        event.consume()
      }

      override fun menuKeyTyped(event: MenuKeyEvent) {}
      override fun menuKeyReleased(event: MenuKeyEvent) {}
    })
  }

  private fun named() {
    getAccessibleContext().accessibleName = browserWord("zoom.said", percent().toString())
  }

  private fun turn(delta: Int) {
    change(delta)
    named()
    repaint()
  }

  private val side: Int get() = KitSwing.space(12 + 2 * KitSpace.s1_5)
  private val number: Int get() = getFontMetrics(small(font)).stringWidth("300 %") + KitSwing.space(2 * KitSpace.s1_5)
  private val box: Int get() = width - KitSwing.space(KitSpace.s2) - number - 2 * side

  /** A press changes the number and closes nothing: the menu never hears of it. */
  override fun processMouseEvent(event: MouseEvent) {
    when (event.id) {
      MouseEvent.MOUSE_RELEASED -> if (event.y in 0 until height) when (event.x - box) {
        in 0 until side -> turn(-1)
        in side until side + number -> turn(0)
        in side + number until 2 * side + number -> turn(1)
      }
      MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_CLICKED -> Unit
      else -> super.processMouseEvent(event)
    }
  }

  override fun getPreferredSize() = rowSize(this, text.orEmpty(), "")
  override fun getMaximumSize() = Dimension(Short.MAX_VALUE.toInt(), preferredSize.height)

  override fun paintComponent(g: Graphics) {
    paintRow(g, this, mark, "", isArmed)
    g.smooth {
      val high = KitSwing.space(22)
      val top = (this@ZoomRow.height - high) / 2
      val arc = KitSwing.space(KitRadius.control) * 2.0
      val stroke = KitSwing.space(1).toDouble()
      color = KitSwing.color(KitColor.BorderStrong)
      this.stroke = BasicStroke(stroke.toFloat())
      draw(RoundRectangle2D.Double(box + stroke / 2, top + stroke / 2, 2 * side + number - stroke, high - stroke, arc, arc))
      for (x in listOf(box + side, box + side + number)) fillRect(x, top, KitSwing.space(1), high)
      for ((name, x) in listOf("minus" to box, "plus" to box + side + number)) {
        val icon = BrowserIcons.of(name)
        val copy = create() as Graphics2D
        // The two marks are 12 of the 16 of an icon.
        copy.translate(x + (side - icon.iconWidth * 0.75) / 2, top + (high - icon.iconHeight * 0.75) / 2)
        copy.scale(0.75, 0.75)
        icon.paintIcon(this@ZoomRow, copy, 0, 0)
        copy.dispose()
      }
      font = small(this@ZoomRow.font)
      color = KitSwing.color(KitColor.Ink)
      val words = "${percent()} %"
      drawString(words, box + side + (number - fontMetrics.stringWidth(words)) / 2, top + (high - fontMetrics.height) / 2 + fontMetrics.ascent)
    }
  }
}

/** The line between two groups. */
internal class MenuLine : JComponent() {
  override fun getPreferredSize() = Dimension(0, KitSwing.space(1 + 2 * KitSpace.s1))
  override fun getMaximumSize() = Dimension(Short.MAX_VALUE.toInt(), preferredSize.height)
  override fun paintComponent(g: Graphics) {
    g.color = KitSwing.color(KitColor.Border)
    g.fillRect(KitSwing.space(KitSpace.s2), KitSwing.space(KitSpace.s1), width - KitSwing.space(2 * KitSpace.s2), KitSwing.space(1))
  }
}

/** The rounded edge of a menu, with the room inside it. */
private class MenuEdge : AbstractBorder() {
  override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, width: Int, height: Int) = g.smooth {
    val stroke = KitSwing.space(1).toDouble()
    val arc = KitSwing.space(KitRadius.popup) * 2.0
    color = KitSwing.color(KitColor.Border)
    this.stroke = BasicStroke(stroke.toFloat())
    draw(RoundRectangle2D.Double(x + stroke / 2, y + stroke / 2, width - stroke, height - stroke, arc, arc))
  }

  override fun getBorderInsets(c: Component): Insets = (KitSwing.space(1 + KitSpace.s1)).let { Insets(it, it, it, it) }
}
