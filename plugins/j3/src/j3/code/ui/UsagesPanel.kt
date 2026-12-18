package j3.code.ui

import j3.code.USAGES_BY_NAME_HEADING
import j3.code.grouped
import j3.code.UsageHit
import j3.code.UsageResult
import j3.code.usagesCutLine
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.Scrollable
import javax.swing.SwingConstants

/** The head of the usages tab: the title, the counts, and `Add to message` at the end. */
private class UsagesHead(private val look: NavLook, private val onAdd: () -> Unit) : NavPart() {
  var result: UsageResult? = null
    set(value) {
      field = value
      getAccessibleContext().accessibleName = value?.let { (usagesTitleParts(it).joinToString("") { part -> part.text } + " " + usagesCounts(it)).trim() + " · " + ADD_TO_MESSAGE }
      repaint()
    }
  private var over = false

  /** Why the list cannot be added now, as the button says it under the pointer; null when it can. */
  var addOff: String? = null
    set(value) {
      if (field == value) return
      field = value
      over = false
      repaint()
    }

  init {
    isOpaque = true
    val mouse = object : MouseAdapter() {
      override fun mouseMoved(e: MouseEvent) {
        val now = button().contains(e.point) && enabled()
        if (now != over) {
          over = now
          cursor = Cursor.getPredefinedCursor(if (now) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR)
          repaint()
        }
        toolTipText = if (button().contains(e.point)) addOff ?: ADD_TO_MESSAGE_TIP else null
      }

      override fun mouseExited(e: MouseEvent) {
        if (over) {
          over = false
          repaint()
        }
      }

      override fun mouseClicked(e: MouseEvent) {
        if (javax.swing.SwingUtilities.isLeftMouseButton(e) && button().contains(e.point) && enabled()) onAdd()
      }
    }
    addMouseListener(mouse)
    addMouseMotionListener(mouse)
    // The button is the one thing of the head the keys can reach: Tab comes here, ⏎ and Space press it.
    isFocusable = true
    addKeyListener(object : KeyAdapter() {
      override fun keyPressed(e: KeyEvent) {
        if ((e.keyCode == KeyEvent.VK_ENTER || e.keyCode == KeyEvent.VK_SPACE) && enabled()) {
          onAdd()
          e.consume()
        }
      }
    })
    addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
  }

  /** A list with nothing in it has nothing to add, and a list with no thread to go to goes nowhere. */
  private fun enabled(): Boolean = (result?.total ?: 0) > 0 && addOff == null

  private fun button(): Rectangle {
    val width = look.width(look.words(), ADD_TO_MESSAGE) + 2 * look.px(8) + 2
    val height = look.px(18) + 2 * look.px(1) + 2
    return Rectangle(this.width - look.px(12) - width, (this.height - 1 - height) / 2, width, height)
  }

  override fun getPreferredSize(): Dimension {
    val parts = result?.let { usagesTitleParts(it) } ?: emptyList()
    val counts = result?.let { usagesCounts(it) } ?: ""
    val width = look.px(12) + partsWidth(look, parts) + look.px(10) + look.width(look.words(), counts) + look.px(10) + button().width + look.px(12)
    return Dimension(width, 2 * look.px(6) + button().height + 1)
  }

  override fun paintComponent(graphics: Graphics) {
    val g = graphics.smooth()
    try {
      g.color = look.color(NavShades.popupGround)
      g.fillRect(0, 0, width, height)
      g.color = look.color(NavShades.line)
      g.fillRect(0, height - 1, width, 1)
      val shown = result ?: return
      val line = baseline(look, (height - 1 - look.px(18)) / 2)
      val box = button()
      val room = box.x - look.px(10)
      val clip = g.clip
      g.clipRect(0, 0, room, height)
      var at = drawParts(g, look, usagesTitleParts(shown), look.px(12), line)
      g.font = look.words()
      g.color = look.color(NavShades.dim)
      at += look.px(10)
      g.drawString(fitted(look, g.font, usagesCounts(shown), room - at), at, line)
      g.clip = clip
      if (over) g.fillRound(look.color(NavShades.rowUnder), box.x, box.y, box.width, box.height, look.px(6))
      g.lineRound(look.color(if (isFocusOwner && enabled()) NavShades.link else NavShades.buttonLine), box.x, box.y, box.width, box.height, look.px(6))
      g.font = look.words()
      g.color = look.color(if (enabled()) NavShades.text else NavShades.quiet)
      g.drawString(ADD_TO_MESSAGE, box.x + 1 + look.px(8), baseline(look, box.y + 1 + look.px(1)))
    }
    finally {
      g.dispose()
    }
  }
}

/** The rows of the usages list, the cut line under them, or the empty state in their place. */
private class UsageRowsView(private val look: NavLook, private val onOpen: (UsageHit) -> Unit) : NavPart(), Scrollable {
  private var result: UsageResult? = null
  private var ownRoot: String? = null
  private var open: Set<UsageFileKey> = emptySet()
  private var rows: List<UsageRow> = emptyList()
  private var selected = -1
  private var under = -1

  init {
    isOpaque = true
    isFocusable = true
    val mouse = object : MouseAdapter() {
      override fun mouseMoved(e: MouseEvent) {
        val row = rowAt(e.y).takeIf { it >= 0 && usageRowTaken(rows[it]) } ?: -1
        if (row != under) {
          under = row
          cursor = Cursor.getPredefinedCursor(if (row >= 0) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR)
          repaint()
        }
      }

      override fun mouseExited(e: MouseEvent) {
        if (under >= 0) {
          under = -1
          repaint()
        }
      }

      override fun mouseClicked(e: MouseEvent) {
        if (!javax.swing.SwingUtilities.isLeftMouseButton(e)) return
        requestFocusInWindow()
        val row = rowAt(e.y)
        if (row >= 0 && usageRowTaken(rows[row])) {
          selected = row
          say()
          act(row)
        }
      }
    }
    addMouseListener(mouse)
    addMouseMotionListener(mouse)
    addKeyListener(object : KeyAdapter() {
      override fun keyPressed(e: KeyEvent) {
        val key = listKey(e.keyCode)
        when {
          key != null -> {
            selected = usageMoved(rows, selected, key)
            if (selected >= 0) scrollRectToVisible(Rectangle(0, top(selected), width, heightOf(rows[selected])))
            say()
            repaint()
          }
          e.keyCode == KeyEvent.VK_ENTER && selected >= 0 -> act(selected)
          else -> return
        }
        e.consume()
      }
    })
  }

  /** The row the keys are on in words, for a reader of the screen. */
  private fun say() {
    getAccessibleContext().accessibleDescription = when (val row = rows.getOrNull(selected)) {
      is UsageRow.Hit -> "${row.hit.relative}:${row.hit.line} ${row.hit.text}"
      is UsageRow.More -> row.text
      else -> null
    }
  }

  fun show(result: UsageResult, ownRoot: String?) {
    this.result = result
    this.ownRoot = ownRoot
    open = emptySet()
    selected = -1
    under = -1
    relist()
  }

  private fun relist() {
    rows = result?.let { usageRows(it, ownRoot, open) } ?: emptyList()
    if (selected >= rows.size || (selected >= 0 && !usageRowTaken(rows[selected]))) selected = usageMoved(rows, selected, j3.ui.ListKey.UP)
    getAccessibleContext().accessibleName = result?.let { if (it.total == 0) usagesEmptyParts(it).joinToString("") { part -> part.text } else usagesCounts(it) }
    say()
    revalidate()
    repaint()
  }

  private fun act(row: Int) {
    when (val taken = rows.getOrNull(row)) {
      is UsageRow.Hit -> onOpen(taken.hit)
      is UsageRow.More -> {
        open = usageOpened(open, taken)
        // The keys stay where the line was: on the first of the usages it opened.
        relist()
        if (selected in rows.indices && !usageRowTaken(rows[selected])) selected = usageMoved(rows, selected, j3.ui.ListKey.DOWN)
        say()
      }
      else -> Unit
    }
  }

  private fun heightOf(row: UsageRow): Int = when (row) {
    is UsageRow.File -> look.px(3 + 18 + 3)
    is UsageRow.Hit, is UsageRow.More -> look.px(2 + 18 + 2)
    UsageRow.ByName -> look.px(6 + 18 + 2)
  }

  private fun top(index: Int): Int {
    var y = look.px(6)
    for (at in 0 until index) y += heightOf(rows[at])
    return y
  }

  private fun rowAt(y: Int): Int {
    var from = look.px(6)
    for ((index, row) in rows.withIndex()) {
      val height = heightOf(row)
      if (y >= from && y < from + height) return index
      from += height
    }
    return -1
  }

  private val cutLine: String? get() = result?.let { usagesCutLine(it) }
  private val empty: Boolean get() = result?.total == 0

  override fun getPreferredSize(): Dimension {
    if (empty) return Dimension(look.px(320), look.px(14 + 14 + 18 + 14 + 14) + 2)
    var width = look.px(320)
    for (row in rows) if (row is UsageRow.Hit) width = maxOf(width, look.px(26 + 34 + 12 + 10 + 4) + look.width(look.code(), row.hit.text))
    val cut = if (cutLine == null) 0 else look.px(4 + 18 + 4)
    return Dimension(minOf(width, look.px(1_600)), top(rows.size) + cut + look.px(6))
  }

  override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
  override fun getScrollableUnitIncrement(visible: Rectangle, orientation: Int, direction: Int): Int = if (orientation == SwingConstants.VERTICAL) look.px(22) else look.px(40)
  override fun getScrollableBlockIncrement(visible: Rectangle, orientation: Int, direction: Int): Int = if (orientation == SwingConstants.VERTICAL) maxOf(look.px(22), visible.height - look.px(22)) else visible.width
  override fun getScrollableTracksViewportWidth(): Boolean = true
  override fun getScrollableTracksViewportHeight(): Boolean = parent != null && parent.height > preferredSize.height

  /** A usage's line: the text in the code font, quieter when it is found by name, the name on the picked colour. */
  private fun drawHit(g: Graphics2D, hit: UsageHit, x: Int, line: Int, room: Int) {
    val code = getFontMetrics(look.code())
    val text = hit.text
    val from = hit.match.first.coerceIn(0, text.length)
    val to = (hit.match.last.toLong() + 1).coerceIn(from.toLong(), text.length.toLong()).toInt()
    val before = text.substring(0, from)
    val name = text.substring(from, to)
    val pad = look.px(2)
    g.font = look.code()
    val words = look.color(if (hit.certain) NavShades.text else NavShades.dim)
    g.color = words
    g.drawString(before, x, line)
    var at = x + look.width(look.code(), before)
    if (name.isNotEmpty()) {
      val width = look.width(look.code(), name) + 2 * pad
      g.fillRound(look.color(NavShades.selection), at, line - code.ascent - look.px(1), width, code.ascent + code.descent + look.px(2), look.px(3))
      g.color = if (hit.certain) words else look.color(NavShades.selectedDim)
      g.drawString(name, at + pad, line)
      g.color = words
      at += width
    }
    g.drawString(fitted(look, look.code(), text.substring(to), x + room - at), at, line)
  }

  override fun paintComponent(graphics: Graphics) {
    val g = graphics.smooth()
    try {
      g.color = look.color(NavShades.panel)
      g.fillRect(0, 0, width, height)
      val shown = result ?: return
      if (empty) {
        val box = Rectangle(look.px(14), look.px(14), width - 2 * look.px(14), look.px(14 + 18 + 14) + 2)
        g.lineRound(look.color(NavShades.popupLine), box.x, box.y, box.width, box.height, look.px(8), dashed = true)
        val parts = usagesEmptyParts(shown)
        drawParts(g, look, parts, box.x + maxOf(look.px(8), (box.width - partsWidth(look, parts)) / 2), baseline(look, box.y + 1 + look.px(14)))
        return
      }
      var y = look.px(6)
      for ((index, row) in rows.withIndex()) {
        val height = heightOf(row)
        if (g.hitClip(0, y, width, height)) {
          if (usageRowTaken(row) && (index == under || (index == selected && isFocusOwner))) {
            g.color = look.color(NavShades.rowUnder)
            g.fillRect(0, y, width, height)
          }
          when (row) {
            is UsageRow.File -> {
              val line = baseline(look, y + look.px(3))
              val count = grouped(row.count)
              g.font = look.words()
              val countAt = width - look.px(10) - look.width(g.font, count)
              g.color = look.color(NavShades.dim)
              g.drawString(count, countAt, line)
              g.font = look.code()
              g.color = look.color(NavShades.text)
              g.drawString(fitted(look, look.code(), row.label, countAt - look.px(8) - look.px(10)), look.px(10), line)
            }
            is UsageRow.Hit -> {
              val line = baseline(look, y + look.px(2))
              val number = row.hit.line.toString()
              g.font = look.code()
              g.color = look.color(NavShades.faint)
              g.drawString(number, look.px(26 + 34) - look.width(look.code(), number), line)
              val x = look.px(26 + 34 + 12)
              // Nothing of a line runs through the padding at the end, however long what stands before the name is.
              val whole = g.clip
              g.clipRect(x, y, width - look.px(10) - x, height)
              drawHit(g, row.hit, x, line, width - look.px(10) - x)
              g.clip = whole
            }
            is UsageRow.More -> {
              g.font = look.words()
              g.color = look.color(NavShades.dim)
              g.drawString(row.text, look.px(26), baseline(look, y + look.px(2)))
            }
            UsageRow.ByName -> {
              g.font = look.caption()
              g.color = look.color(NavShades.dim)
              g.drawString(USAGES_BY_NAME_HEADING.uppercase(), look.px(10), baseline(look, y + look.px(6)))
            }
          }
        }
        y += height
      }
      cutLine?.let {
        g.font = look.words()
        g.color = look.color(NavShades.dim)
        g.drawString(fitted(look, g.font, it, width - 2 * look.px(10)), look.px(10), baseline(look, y + look.px(4)))
      }
    }
    finally {
      g.dispose()
    }
  }
}

/**
 * The usages tab (board `Usages`): the head with the title, the counts and `Add to message`; under it the files,
 * each with its first usages and `N more in this file`, the usages by name under their heading, the cut line; or the
 * empty state. A click or ⏎ on a usage calls [onOpen]; `Add to message` calls [onAddToMessage] with the list as
 * text ([usagesMessage]) for the composer, where the user sends it or not. ↑ ↓ Home End move among the usages.
 */
class UsagesPanel(
  private val look: NavLook, private val onOpen: (UsageHit) -> Unit, private val onAddToMessage: (String) -> Unit,
  /** What the list scrolls in: the theme's own scroll pane where there is one. */
  scroll: (JComponent) -> JScrollPane = { JScrollPane(it) },
) : JPanel(BorderLayout()) {
  private var result: UsageResult? = null
  private var ownRoot: String? = null
  private val head = UsagesHead(look) { result?.let { onAddToMessage(usagesMessage(it, ownRoot)) } }
  private val rows = UsageRowsView(look, onOpen)

  init {
    isOpaque = true
    background = look.color(NavShades.panel)
    add(head, BorderLayout.NORTH)
    add(scroll(rows).apply {
      border = BorderFactory.createEmptyBorder()
      viewport.background = look.color(NavShades.panel)
      background = look.color(NavShades.panel)
    }, BorderLayout.CENTER)
  }

  /** Shows [result], searched from the root [ownRoot]: a file of another root has its repository's name before its path. */
  fun show(result: UsageResult, ownRoot: String?) {
    this.result = result
    this.ownRoot = ownRoot
    head.result = result
    rows.show(result, ownRoot)
    head.revalidate()
  }

  /** Why `Add to message` is off, said under the pointer; null turns it on (for a list that has something to add). */
  var addOff: String?
    get() = head.addOff
    set(value) { head.addOff = value }

  /** What the keys go to: the list. */
  fun focusTarget(): JComponent = rows
}
