package j3.ui.diff

import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.ui.J3Colors
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.KeyStroke
import javax.swing.plaf.basic.BasicButtonUI

private fun smooth(g: Graphics): Graphics2D = (g.create() as Graphics2D).apply { setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON) }

/** How a button is drawn: its fill, null for none, its outline and its words, each as `0xRRGGBB`. */
data class ButtonLook(val ground: Int?, val line: Int, val text: Int)

/**
 * The look of an [OutlineButton]. A button that is disabled has no fill, also the [main] one and one that is [on],
 * a quiet outline, and words that are dimmer than those of an enabled button and still plainly readable on the panel.
 */
fun buttonLook(main: Boolean, on: Boolean, enabled: Boolean, hover: Boolean, dark: Boolean): ButtonLook {
  fun of(shade: j3.ui.Shade) = if (dark) shade.dark else shade.light
  if (!enabled) return ButtonLook(null, of(j3.ui.J3Palette.line), of(j3.ui.J3Palette.disabledText))
  if (main) return (if (hover) j3.ui.J3Palette.accentHover else j3.ui.J3Palette.accent).let { ButtonLook(of(it), of(it), of(j3.ui.J3Palette.onAccent)) }
  val ground = when {
    on -> of(j3.ui.J3Palette.selection)
    hover -> of(j3.ui.J3Palette.hover)
    else -> null
  }
  return ButtonLook(ground, of(j3.ui.J3Palette.strongLine), if (dark) 0xDFE1E5 else 0x000000)
}

/** The colour of the picture of an icon button, as `0xRRGGBB`: one that is off has a colour of its own, which is still seen on the panel. */
fun iconInk(enabled: Boolean, dark: Boolean): Int = (if (enabled) j3.ui.J3Palette.soft else j3.ui.J3Palette.disabledText).let { if (dark) it.dark else it.light }

/**
 * The words of every kind of button in every state on the ground they stand on, in the theme that is [dark] or
 * light: for the states sheet and for the test of their contrast. A button with no fill stands on the panel, and
 * one that is off also in the box of a comment.
 */
fun buttonInks(dark: Boolean): List<j3.ui.Ink> {
  val palette = j3.ui.J3Palette
  fun of(shade: j3.ui.Shade) = if (dark) shade.dark else shade.light
  fun look(name: String, main: Boolean = false, on: Boolean = false, enabled: Boolean = true, hover: Boolean = false, ground: j3.ui.Shade = palette.panel, limit: Double = j3.ui.TEXT_CONTRAST): j3.ui.Ink {
    val made = buttonLook(main, on, enabled, hover, dark)
    return j3.ui.Ink(name, made.text, made.ground ?: of(ground), limit)
  }
  return listOf(
    look("button"), look("button under the pointer", hover = true), look("button that is on", on = true), look("main button", main = true),
    look("main button under the pointer", main = true, hover = true), look("button that is off", enabled = false, limit = j3.ui.QUIET_CONTRAST),
    look("main button that is off", main = true, enabled = false, limit = j3.ui.QUIET_CONTRAST),
    look("button that is off, in the box of a comment", enabled = false, ground = palette.commentGround, limit = j3.ui.QUIET_CONTRAST),
    j3.ui.Ink("button without an outline", of(palette.dim), of(palette.panel)),
    j3.ui.Ink("icon button", iconInk(true, dark), of(palette.panel), j3.ui.QUIET_CONTRAST), j3.ui.Ink("icon button under the pointer", iconInk(true, dark), of(palette.hover), j3.ui.QUIET_CONTRAST),
    j3.ui.Ink("icon button that is off", iconInk(false, dark), of(palette.panel), j3.ui.QUIET_CONTRAST),
  )
}

/**
 * [text] as it is drawn in [room], measured by [measure]: whole when it fits, else as much of its start as fits
 * with `…` after it, the dots alone when no letter fits beside them, and nothing when not even they do.
 */
fun clipped(text: String, room: Int, measure: (String) -> Int): String {
  if (text.isEmpty() || measure(text) <= room) return text
  for (kept in text.length - 1 downTo 1) {
    val cut = text.substring(0, kept).trimEnd() + "…"
    if (measure(cut) <= room) return cut
  }
  return if (measure("…") <= room) "…" else ""
}

/**
 * A button as the boards draw one: its words in a thin rounded outline. [main] fills it with the accent, for the
 * one main act of a row. [small] is the size of a control of a toolbar. [bare] has no outline: `Cancel`.
 * While [on] is true the button is filled as a choice that is picked.
 */
internal class OutlineButton(text: String, private val main: Boolean = false, private val small: Boolean = false, private val bare: Boolean = false) : JButton(text) {
  var on: Boolean = false
    set(value) {
      field = value
      repaint()
    }

  /** A picture that is drawn in place of the words, where there is no room for them; null for the words. Its tooltip says the words. */
  var picture: javax.swing.Icon? = null
    set(value) {
      if (field === value) return
      field = value
      repaint()
    }

  /** For the states sheet: the pointer and the keyboard as the button is drawn with, whatever they do. Null in every window. */
  var shown: j3.ui.Shown? = null

  /** Drawn at the size of a control of a toolbar, for a row with little room. */
  var compact: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      applySize()
      revalidate()
      repaint()
    }

  private fun applySize() {
    val tight = small || compact
    border = if (tight) JBUI.Borders.empty(if (small) 1 else 2, if (bare && compact) 4 else 8) else JBUI.Borders.empty(3, 10)
    font = if (tight) JBUI.Fonts.smallFont() else UIUtil.getLabelFont()
  }

  init {
    setUI(BasicButtonUI())
    isOpaque = false
    isContentAreaFilled = false
    isBorderPainted = false
    isFocusPainted = false
    isRolloverEnabled = true
    applySize()
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
  }

  override fun updateUI() = setUI(BasicButtonUI())

  override fun setEnabled(enabled: Boolean) {
    super.setEnabled(enabled)
    // A button that does nothing does not offer the hand.
    cursor = if (enabled) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else Cursor.getDefaultCursor()
  }

  override fun paintComponent(g: Graphics) {
    val g2 = smooth(g)
    try {
      val arc = JBUI.scale(6) * 2
      // A disabled button is drawn from its look alone; an enabled one in the colours of the theme, as before.
      val off = if (isEnabled) null else buttonLook(main, on, enabled = false, hover = false, dark = !com.intellij.ui.JBColor.isBright())
      val over = shown?.hovered ?: model.isRollover
      val focused = shown?.focused ?: isFocusOwner
      val ground = when {
        off != null -> null
        main -> java.awt.Color(buttonLook(main = true, on = on, enabled = true, hover = over, dark = !com.intellij.ui.JBColor.isBright()).ground!!)
        on -> J3Colors.selection
        over && !bare -> J3Colors.hover
        else -> null
      }
      if (ground != null) {
        g2.color = ground
        g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
      }
      if (!bare) {
        g2.color = when {
          off != null -> java.awt.Color(off.line)
          focused -> JBUI.CurrentTheme.Focus.focusColor()
          main -> ground ?: J3Colors.accent
          small -> J3Colors.line
          else -> J3Colors.strongLine
        }
        g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
      }
      // The words, once, in the middle of what the border leaves: where the platform's own painter put them, without
      // its second, shifted pass for a disabled button.
      g2.color = when {
        off != null -> java.awt.Color(off.text)
        main -> J3Colors.onAccent
        bare -> J3Colors.dim
        else -> UIUtil.getLabelForeground()
      }
      g2.font = font
      // Measured as the button's size was, and drawn by the painter the platform's own buttons use, with their smoothing.
      val metrics = getFontMetrics(font)
      val box = insets
      val room = width - box.left - box.right
      // A button that is a picture for now draws the picture, in the middle, and no words.
      picture?.let { drawn ->
        val shown = if (isEnabled) drawn else com.intellij.openapi.util.IconLoader.getDisabledIcon(drawn)
        shown.paintIcon(this, g2, box.left + (room - shown.iconWidth) / 2, (height - shown.iconHeight) / 2)
        return
      }
      val words = clipped(text.orEmpty(), room, metrics::stringWidth)
      val x = box.left + (room - metrics.stringWidth(words)) / 2
      val y = box.top + (height - box.top - box.bottom - metrics.height) / 2 + metrics.ascent
      javax.swing.plaf.basic.BasicGraphicsUtils.drawString(this, g2, words, x.toFloat(), y.toFloat())
    }
    finally {
      g2.dispose()
    }
  }
}

/**
 * A choice of one of a few words, drawn as one outline with a line between the words: `Side by side | Unified`.
 * A click on a word picks it, and so do the arrow keys. [onPick] gets the place of the word that the user picked.
 */
internal class Segmented(private val words: List<String>, private val onPick: (Int) -> Unit) : JComponent() {
  var picked: Int = 0
    set(value) {
      field = value
      repaint()
    }

  init {
    font = JBUI.Fonts.smallFont()
    isFocusable = true
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    addMouseListener(object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) {
        if (!isEnabled) return
        requestFocusInWindow()
        at(e.x)?.takeIf { it != picked }?.let(onPick)
      }
    })
    fun onKey(key: Int, step: Int) = registerKeyboardAction({
      val next = (picked + step).coerceIn(0, words.lastIndex)
      if (isEnabled && next != picked) onPick(next)
    }, KeyStroke.getKeyStroke(key, 0), WHEN_FOCUSED)
    onKey(KeyEvent.VK_LEFT, -1)
    onKey(KeyEvent.VK_RIGHT, 1)
    addFocusListener(object : FocusAdapter() {
      override fun focusGained(e: FocusEvent) = repaint()
      override fun focusLost(e: FocusEvent) = repaint()
    })
  }

  private fun pad() = JBUI.scale(8)
  private fun widths(): List<Int> = getFontMetrics(font).let { metrics -> words.map { metrics.stringWidth(it) + 2 * pad() } }

  /** The place of the word under the point [x], or null. */
  private fun at(x: Int): Int? {
    var left = 0
    for ((index, width) in widths().withIndex()) {
      if (x < left + width) return index
      left += width
    }
    return null
  }

  override fun getPreferredSize(): Dimension = Dimension(widths().sum() + 1, getFontMetrics(font).height + JBUI.scale(2) + 2)
  override fun getMinimumSize(): Dimension = preferredSize
  override fun getMaximumSize(): Dimension = preferredSize

  override fun paintComponent(g: Graphics) {
    val g2 = smooth(g)
    try {
      val arc = JBUI.scale(6) * 2
      val metrics = g2.getFontMetrics(font)
      val shape = java.awt.geom.RoundRectangle2D.Float(0f, 0f, (width - 1).toFloat(), (height - 1).toFloat(), arc.toFloat(), arc.toFloat())
      val clip = g2.clip
      g2.clip(shape)
      var left = 0
      for ((index, width) in widths().withIndex()) {
        if (index == picked) {
          g2.color = J3Colors.selection
          g2.fillRect(left, 0, width, height)
        }
        if (index > 0) {
          g2.color = J3Colors.line
          g2.drawLine(left, 0, left, height)
        }
        g2.color = if (index == picked) UIUtil.getLabelForeground() else J3Colors.soft
        g2.font = font
        g2.drawString(words[index], left + pad(), (height - metrics.height) / 2 + metrics.ascent)
        left += width
      }
      g2.clip = clip
      g2.color = if (isFocusOwner) JBUI.CurrentTheme.Focus.focusColor() else J3Colors.line
      g2.draw(shape)
    }
    finally {
      g2.dispose()
    }
  }
}
