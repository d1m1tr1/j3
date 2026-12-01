package j3.ui

import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import javax.accessibility.Accessible
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.accessibility.AccessibleState
import javax.accessibility.AccessibleStateSet
import javax.swing.JComponent
import javax.swing.KeyStroke

/**
 * j3's row of tabs for Swing parts, drawn from [TABS_LOOK] and [tabLook] as [TabsRow] is for Compose parts: plain
 * words, a line under the picked one, a count dim beside its word; no ground and no outline. It is one stop of the
 * Tab key: the arrows, Home and End ask for the tab beside ([tabMove]), a click for the word under it. [onPick] is
 * asked with the place of a word; the owner then says what is picked ([picked]). Each word is a tab to whoever does
 * not see it, with its name ([tabName]) and whether it is the selected one.
 */
class J3Tabs(private val onPick: (Int) -> Unit) : JComponent(), Accessible {
  private var words: List<TabWord> = emptyList()

  /** The place of the picked word; -1 for none. */
  var picked: Int = -1
    set(value) {
      if (field == value) return
      val old = field
      field = value
      // The getter, which makes the context: the field of the same name is empty until it is asked for.
      (this as Accessible).accessibleContext.firePropertyChange(AccessibleContext.ACCESSIBLE_SELECTION_PROPERTY, old, value)
      repaint()
    }

  init {
    isFocusable = true
    isOpaque = false
    for (code in listOf(KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_HOME, KeyEvent.VK_END)) {
      val key = tabKey(code) ?: continue
      registerKeyboardAction({
        val next = tabMove(picked, words.map { it.enabled }, key)
        if (isEnabled && next >= 0 && next != picked) onPick(next)
      }, KeyStroke.getKeyStroke(code, 0), WHEN_FOCUSED)
    }
    addFocusListener(object : FocusAdapter() {
      override fun focusGained(e: FocusEvent) = repaint()
      override fun focusLost(e: FocusEvent) = repaint()
    })
    addMouseListener(object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) {
        if (!isEnabled || e.button != MouseEvent.BUTTON1) return
        requestFocusInWindow()
        clickAt(e.x)
      }

      override fun mouseExited(e: MouseEvent) {
        cursor = Cursor.getDefaultCursor()
      }
    })
    addMouseMotionListener(object : MouseMotionAdapter() {
      override fun mouseMoved(e: MouseEvent) {
        val at = tabAt(e.x, wordWidths(), gap())
        cursor = if (at != null && at != picked && words[at].enabled && isEnabled) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else Cursor.getDefaultCursor()
      }
    })
    // Asked for by the tooltip manager once a tip may be there.
    toolTipText = ""
  }

  /** Says the [words] of the row and which is [picked]. On the UI thread. */
  fun show(words: List<TabWord>, picked: Int) {
    val changed = words != this.words
    this.words = words
    this.picked = picked
    if (changed) {
      revalidate()
      repaint()
    }
  }

  /** The words of the row, for whoever checks it without looking: `All`, `Changed 14`. */
  fun said(): List<String> = words.map { it.label + (it.count?.let { count -> " $count" } ?: "") }

  /** Between two words, at the scale of the screen. */
  internal fun gap(): Int = JBUI.scale(TABS_LOOK.gap)
  private fun wordFont(): Font = JBUI.Fonts.label(TABS_LOOK.textSize.toFloat())
  private fun countFont(): Font = JBUI.Fonts.label(TABS_LOOK.countSize.toFloat())

  /** How wide each word is, its count with it. */
  internal fun wordWidths(): List<Int> = widths(words, this)

  /** A click at [x]: asks for the word there, unless it is the picked one or one that is off. */
  internal fun clickAt(x: Int) {
    val at = tabAt(x, wordWidths(), gap()) ?: return
    if (at != picked && words[at].enabled) onPick(at)
  }

  override fun getToolTipText(event: MouseEvent): String? = tabAt(event.x, wordWidths(), gap())?.let { words[it].tip }

  override fun getPreferredSize(): Dimension {
    if (isPreferredSizeSet) return super.getPreferredSize()
    val look = TABS_LOOK
    return Dimension(tabsWidth(wordWidths(), gap()), getFontMetrics(wordFont()).height + JBUI.scale(look.padY * 2 + look.line))
  }

  override fun getMinimumSize(): Dimension = preferredSize
  override fun getMaximumSize(): Dimension = preferredSize

  override fun getBaseline(width: Int, height: Int): Int = getFontMetrics(wordFont()).let { (height - JBUI.scale(TABS_LOOK.line) - it.height) / 2 + it.ascent }

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      com.intellij.ide.ui.UISettings.setupAntialiasing(g2)
      val look = TABS_LOOK
      val dark = darkTheme()
      val count = g2.getFontMetrics(countFont())
      val line = JBUI.scale(look.line)
      val baseline = getBaseline(width, height)
      var left = 0
      for ((index, width) in wordWidths().withIndex()) {
        val word = words[index]
        val tab = tabLook(selected = index == picked, enabled = word.enabled && isEnabled, dark = dark)
        g2.font = wordFont()
        g2.color = Color(tab.text)
        g2.drawString(word.label, left, baseline)
        word.count?.let {
          g2.font = countFont()
          g2.color = Color(tab.count)
          g2.drawString(it.toString(), left + width - count.stringWidth(it.toString()), baseline)
        }
        tab.line?.let {
          g2.color = Color(it)
          g2.fillRect(left, height - line, width, line)
        }
        // The keyboard is here: the picked word says so, in the colour of the platform's focus.
        if (isFocusOwner && index == picked.coerceAtLeast(0)) {
          g2.color = JBUI.CurrentTheme.Focus.focusColor()
          g2.drawRoundRect(left - JBUI.scale(3), 0, width + JBUI.scale(6) - 1, height - line - JBUI.scale(1), JBUI.scale(6), JBUI.scale(6))
        }
        left += width + gap()
      }
    }
    finally {
      g2.dispose()
    }
  }

  override fun getAccessibleContext(): AccessibleContext {
    if (accessibleContext == null) accessibleContext = object : AccessibleJComponent() {
      override fun getAccessibleRole(): AccessibleRole = AccessibleRole.PAGE_TAB_LIST
      override fun getAccessibleChildrenCount(): Int = words.size
      override fun getAccessibleChild(i: Int): Accessible? = if (i in words.indices) Tab(i) else null
    }
    return accessibleContext
  }

  companion object {
    private fun widths(words: List<TabWord>, on: JComponent): List<Int> {
      val text = on.getFontMetrics(JBUI.Fonts.label(TABS_LOOK.textSize.toFloat()))
      val count = on.getFontMetrics(JBUI.Fonts.label(TABS_LOOK.countSize.toFloat()))
      return words.map { word -> text.stringWidth(word.label) + (word.count?.let { JBUI.scale(TABS_LOOK.countGap) + count.stringWidth(it.toString()) } ?: 0) }
    }

    /** How wide a row of [words] is drawn, by the fonts as [on] has them. */
    fun width(words: List<TabWord>, on: JComponent): Int = tabsWidth(widths(words, on), JBUI.scale(TABS_LOOK.gap))
  }

  /** One word of the row, for whoever does not see it. */
  private inner class Tab(private val index: Int) : AccessibleContext(), Accessible {
    init {
      accessibleParent = this@J3Tabs
    }

    override fun getAccessibleContext(): AccessibleContext = this
    override fun getAccessibleName(): String = words.getOrNull(index)?.let { tabName(it) }.orEmpty()
    override fun getAccessibleRole(): AccessibleRole = AccessibleRole.PAGE_TAB
    override fun getAccessibleIndexInParent(): Int = index
    override fun getAccessibleChildrenCount(): Int = 0
    override fun getAccessibleChild(i: Int): Accessible? = null
    override fun getLocale(): java.util.Locale = this@J3Tabs.locale

    override fun getAccessibleStateSet(): AccessibleStateSet = AccessibleStateSet().apply {
      add(AccessibleState.VISIBLE)
      add(AccessibleState.SELECTABLE)
      if (words.getOrNull(index)?.enabled == true && this@J3Tabs.isEnabled) add(AccessibleState.ENABLED)
      if (index == picked) add(AccessibleState.SELECTED)
    }
  }
}
