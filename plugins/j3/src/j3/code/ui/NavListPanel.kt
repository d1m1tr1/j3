package j3.code.ui

import j3.code.OutlineRow
import j3.code.Resolution
import j3.code.Target
import j3.ui.ListKey
import j3.ui.listMove
import java.awt.Dimension
import java.awt.Graphics
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent

/** How many rows of a list are in sight at once; the rest is reached with the keys and the wheel. */
const val NAV_LIST_ROWS: Int = 14

/** The first row in sight so that the picked one is: [first] as it was, moved no further than needed. */
fun listWindow(first: Int, selected: Int, count: Int, visible: Int = NAV_LIST_ROWS): Int {
  val last = maxOf(0, count - visible)
  var at = first.coerceIn(0, last)
  if (selected in 0 until count) {
    if (selected < at) at = selected
    if (selected >= at + visible) at = selected - visible + 1
  }
  return at.coerceIn(0, last)
}

/** The key of a list as [listMove] knows it; null for any other. */
internal fun listKey(code: Int): ListKey? = when (code) {
  KeyEvent.VK_UP -> ListKey.UP
  KeyEvent.VK_DOWN -> ListKey.DOWN
  KeyEvent.VK_HOME -> ListKey.HOME
  KeyEvent.VK_END -> ListKey.END
  else -> null
}

/**
 * A list popup's content exactly as the boards `Definition` (2) and `Structure` (1) draw it: the title, the rows
 * (the kind in its column, the text in the code font, what stands in the middle, the place at the end), the picked
 * row filled, the footer under a line. It only draws and says which row the pointer is on: [onRow] when the pointer
 * moves onto a row, [onPick] when one is clicked. Whoever owns it holds the state and calls [show].
 */
class NavListPanel(private val look: NavLook, private var list: NavList, private var selected: Int, private val onRow: (Int) -> Unit, private val onPick: (Int) -> Unit) : NavPart() {
  private var first = 0
  private var widest = 0

  init {
    isOpaque = false
    getAccessibleContext().accessibleName = list.title
    val mouse = object : MouseAdapter() {
      override fun mouseMoved(e: MouseEvent) {
        val row = rowAt(e.y)
        if (row >= 0 && row != selected) onRow(row)
      }

      override fun mouseClicked(e: MouseEvent) {
        if (!javax.swing.SwingUtilities.isLeftMouseButton(e)) return
        val row = rowAt(e.y)
        if (row >= 0) onPick(row)
      }
    }
    addMouseListener(mouse)
    addMouseMotionListener(mouse)
    addMouseWheelListener { turn ->
      val moved = (first + turn.wheelRotation).coerceIn(0, maxOf(0, list.rows.size - NAV_LIST_ROWS))
      if (moved != first) {
        first = moved
        repaint()
      }
      turn.consume()
    }
    first = listWindow(0, selected, list.rows.size)
    say()
  }

  /** The picked row in words, for a reader of the screen: the list's name is its title. */
  private fun say() {
    getAccessibleContext().accessibleDescription = list.rows.getOrNull(selected)?.let { row -> listOf(row.kind, row.text.trim(), row.middle, row.place).filter { it.isNotEmpty() }.joinToString(" ") }
      ?: list.none.takeIf { list.rows.isEmpty() && it.isNotEmpty() }?.joinToString("") { it.text }
  }

  fun show(list: NavList, selected: Int) {
    val resized = list.rows.size != this.list.rows.size || list.none.isEmpty() != this.list.none.isEmpty()
    this.list = list
    this.selected = selected
    first = listWindow(first, selected, list.rows.size)
    getAccessibleContext().accessibleName = list.title
    say()
    if (resized) revalidate()
    repaint()
  }

  /** Whether the one line that says there is nothing stands in place of the rows. */
  private val saysNone: Boolean get() = list.rows.isEmpty() && list.none.isNotEmpty()
  private val shownRows: Int get() = if (saysNone) 1 else minOf(list.rows.size, NAV_LIST_ROWS)
  private val pad: Int get() = look.px(j3.ui.kit.KitSpace.s1) + 1
  private val titleHeight: Int get() = look.px(look.type.body.line + j3.ui.kit.KitSpace.s1_5)
  private val rowHeight: Int get() = look.px(look.type.body.line + j3.ui.kit.KitSpace.s2)
  private val gap: Int get() = maxOf(1, look.px(1))
  private val footHeight: Int get() = look.px(3) + 1 + rowHeight

  /** The row at the height [y] of this component, or -1. */
  private fun rowAt(y: Int): Int {
    val top = pad + titleHeight + gap
    if (y < top) return -1
    val at = (y - top) / (rowHeight + gap)
    return if (!saysNone && at < shownRows && (y - top) % (rowHeight + gap) < rowHeight) first + at else -1
  }

  private fun rowWidth(row: NavRow): Int {
    val middle = if (row.middle.isEmpty()) 0 else look.width(look.words(), row.middle) + look.px(10)
    return look.px(10 + 34 + 10) + look.width(look.code(), row.text) + look.px(10) + middle + look.width(look.code(), row.place) + look.px(10)
  }

  override fun getPreferredSize(): Dimension {
    var width = look.px(20) + maxOf(look.width(look.words(look.type.badge.size), list.title), look.width(look.secondary, list.footer))
    for (row in list.rows) width = maxOf(width, rowWidth(row))
    if (saysNone) width = maxOf(width, look.px(20) + list.none.sumOf { look.width(if (it.mono) look.code() else look.words(), it.text) })
    val height = 2 * pad + titleHeight + shownRows * (rowHeight + gap) + gap + footHeight
    // Never narrower than it was: a list that is filtered keeps its width.
    widest = maxOf(widest, width.coerceIn(look.px(320), look.px(696)))
    return Dimension(widest + 2 * pad, height)
  }

  override fun paintComponent(graphics: Graphics) {
    val g = graphics.smooth()
    try {
      g.fillRound(look.color(NavShades.popupGround), 0, 0, width, height, look.px(j3.ui.kit.KitRadius.popup))
      g.lineRound(look.color(NavShades.popupLine), 0, 0, width, height, look.px(j3.ui.kit.KitRadius.popup))
      val left = pad
      val inner = width - 2 * pad
      var y = pad
      g.font = look.words(look.type.badge.size)
      g.color = look.color(NavShades.dim)
      g.drawString(fitted(look, g.font, list.title, inner - look.px(20)), left + look.px(10), baseline(look, y + look.px(3)))
      y += titleHeight + gap
      for (index in first until minOf(list.rows.size, first + NAV_LIST_ROWS)) {
        val row = list.rows[index]
        val dim = look.color(if (index == selected) NavShades.selectedDim else NavShades.dim)
        if (index == selected) g.fillRound(look.color(NavShades.selection), left, y, inner, rowHeight, look.px(j3.ui.kit.KitRadius.control))
        val line = baseline(look, y + look.px(j3.ui.kit.KitSpace.s1))
        g.font = look.words(look.type.badge.size)
        g.color = dim
        g.drawString(row.kind, left + look.px(10), line)
        val code = look.code()
        // A place longer than half the row is cut at its start, so the declaration keeps its room.
        val place = fittedTail(look, code, row.place, (inner - look.px(10 + 34 + 10 + 10 + 10)) / 2)
        val placeWidth = look.width(code, place)
        val placeAt = left + inner - look.px(10) - placeWidth
        val textAt = left + look.px(10 + 34 + 10)
        g.font = look.code()
        g.color = dim
        g.drawString(place, placeAt, line)
        g.color = look.color(NavShades.text)
        val text = fitted(look, code, row.text, placeAt - look.px(10) - textAt)
        g.drawString(text, textAt, line)
        if (row.middle.isNotEmpty()) {
          val from = textAt + look.width(code, text) + look.px(10)
          g.font = look.words()
          g.color = dim
          g.drawString(fitted(look, g.font, row.middle, placeAt - look.px(10) - from), from, line)
        }
        y += rowHeight + gap
      }
      if (saysNone) {
        // No row is picked and none can be: the words quieter, what was typed in the code font.
        val line = baseline(look, y + look.px(j3.ui.kit.KitSpace.s1))
        var x = left + look.px(10)
        val room = left + inner - look.px(10)
        for (part in list.none) {
          g.font = if (part.mono) look.code() else look.words()
          g.color = look.color(if (part.dim) NavShades.dim else NavShades.text)
          val text = fitted(look, g.font, part.text, maxOf(0, room - x))
          g.drawString(text, x, line)
          x += look.width(g.font, text)
        }
        y += rowHeight + gap
      }
      y += look.px(3)
      g.color = look.color(NavShades.line)
      g.fillRect(left, y, inner, 1)
      g.font = look.secondary
      g.color = look.color(NavShades.quiet)
      g.drawString(fitted(look, g.font, list.footer, inner - look.px(20)), left + look.px(10), baseline(look, y + 1 + look.px(j3.ui.kit.KitSpace.s1)))
    }
    finally {
      g.dispose()
    }
  }
}

/**
 * The content of the popup a click with several answers opens (board `Definition`, 2). ↑ ↓ Home End move, ⏎ and a
 * click call [onOpen] with the target of the row, Esc calls [onCancel]. The component takes the keys itself: it is
 * what the popup gives the focus to.
 */
fun candidatesContent(found: Resolution.Candidates, ownRoot: String?, look: NavLook, onOpen: (Target) -> Unit, onCancel: () -> Unit): JComponent {
  val list = candidatesList(found, ownRoot)
  var selected = if (found.targets.isEmpty()) -1 else 0
  lateinit var panel: NavListPanel
  fun pick(row: Int) {
    found.targets.getOrNull(row)?.let(onOpen)
  }
  panel = NavListPanel(look, list, selected, { row ->
    selected = row
    panel.show(list, selected)
  }, ::pick)
  panel.isFocusable = true
  panel.addKeyListener(object : KeyAdapter() {
    override fun keyPressed(e: KeyEvent) {
      val key = listKey(e.keyCode)
      when {
        key != null -> {
          selected = listMove(selected, found.targets.size, key)
          panel.show(list, selected)
        }
        e.keyCode == KeyEvent.VK_ENTER -> pick(selected)
        e.keyCode == KeyEvent.VK_ESCAPE -> onCancel()
        else -> return
      }
      e.consume()
    }
  })
  return panel
}

/**
 * The content of the structure popup (board `Structure`, 1), opened on the declaration the caret's line ([caretLine])
 * is in. Typing filters the rows, ⌫ takes a character back, ↑ ↓ Home End move, ⏎ and a click call [onGo] with the
 * row, Esc calls [onCancel].
 */
fun structureContent(fileName: String, rows: List<OutlineRow>, caretLine: Int?, look: NavLook, onGo: (OutlineRow) -> Unit, onCancel: () -> Unit): JComponent {
  var state = structureOpened(rows, caretLine)
  lateinit var panel: NavListPanel
  fun redraw() = panel.show(structureList(fileName, state), state.selected)
  panel = NavListPanel(look, structureList(fileName, state), state.selected, { row ->
    state = state.copy(selected = row)
    redraw()
  }, { row -> state.shown.getOrNull(row)?.let(onGo) })
  panel.isFocusable = true
  panel.addKeyListener(object : KeyAdapter() {
    override fun keyPressed(e: KeyEvent) {
      val key = listKey(e.keyCode)
      when {
        key != null -> state = structureMoved(state, key)
        e.keyCode == KeyEvent.VK_BACK_SPACE -> state = structureErased(state)
        e.keyCode == KeyEvent.VK_ENTER -> {
          structurePicked(state)?.let(onGo)
          e.consume()
          return
        }
        e.keyCode == KeyEvent.VK_ESCAPE -> {
          onCancel()
          e.consume()
          return
        }
        else -> return
      }
      redraw()
      e.consume()
    }

    override fun keyTyped(e: KeyEvent) {
      if (e.isControlDown || e.isMetaDown || e.isAltDown) return
      val next = structureTyped(state, e.keyChar)
      if (next === state) return
      state = next
      redraw()
      e.consume()
    }
  })
  return panel
}
