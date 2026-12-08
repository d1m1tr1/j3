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
 * The look of an [OutlineButton]. A button that is disabled has no fill. This is also true of the [main] one and one
 * that is [on]. It has a quiet outline. Its words are dimmer than those of an enabled button, and they are still
 * plainly readable on the panel.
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
  return ButtonLook(ground, of(j3.ui.J3Palette.strongLine), of(j3.ui.J3Palette.text))
}

/**
 * The colour of the focus ring of a button, as `0xRRGGBB`, in the theme that is [dark] or light. The ring stands outside
 * the button, next to the [ground] behind it. [fill] is the fill of the button, null for none. The ring is the focus
 * colour. When that has less than 3 to 1 on the ground or the fill, the ring is the text colour.
 */
fun focusRing(fill: Int?, ground: Int, dark: Boolean): Int {
  fun of(shade: j3.ui.Shade) = if (dark) shade.dark else shade.light
  fun least(ring: Int) = minOf(j3.ui.contrast(ring, ground), fill?.let { j3.ui.contrast(ring, it) } ?: Double.MAX_VALUE)
  val choices = listOf(of(j3.ui.J3Palette.focus), of(j3.ui.J3Palette.text))
  return choices.firstOrNull { least(it) >= 3.0 } ?: choices.maxByOrNull { least(it) }!!
}

/** Whether the outline of an [OutlineButton] is drawn: always, except for a [bare] button that has no focus. A bare button has a ring while it has the focus. */
fun outlineDrawn(bare: Boolean, focused: Boolean): Boolean = !bare || focused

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
    j3.ui.Ink("Cancel in the box of a comment", of(palette.boxDim), of(palette.commentGround)),
    j3.ui.Ink("icon button", iconInk(true, dark), of(palette.panel), j3.ui.QUIET_CONTRAST), j3.ui.Ink("icon button under the pointer", iconInk(true, dark), of(palette.hover), j3.ui.QUIET_CONTRAST),
    j3.ui.Ink("icon button that is off", iconInk(false, dark), of(palette.panel), j3.ui.QUIET_CONTRAST),
  )
}

/** The parts of [text] that a reader sees as one character each: an emoji, or a letter with its accents, is one part. */
fun graphemes(text: String): List<String> {
  val breaks = java.text.BreakIterator.getCharacterInstance()
  breaks.setText(text)
  val parts = mutableListOf<String>()
  var start = breaks.first()
  var end = breaks.next()
  while (end != java.text.BreakIterator.DONE) {
    parts += text.substring(start, end)
    start = end
    end = breaks.next()
  }
  return parts
}

/**
 * [text] as it is drawn in [room], measured by [measure]. It is whole when it fits. Else it is as much of its start as
 * fits, cut between whole characters, with `…` after it. It is the dots alone when no letter fits beside them, and
 * nothing when not even they do.
 */
fun clipped(text: String, room: Int, measure: (String) -> Int): String {
  if (text.isEmpty() || measure(text) <= room) return text
  val parts = graphemes(text)
  for (kept in parts.size - 1 downTo 1) {
    val cut = parts.take(kept).joinToString("").trimEnd() + "…"
    if (measure(cut) <= room) return cut
  }
  return if (measure("…") <= room) "…" else ""
}

/**
 * A button as the boards draw one: its words in a thin rounded outline. [main] fills it with the accent, for the
 * one main act of a row. [small] is the size of a control of a toolbar. [bare] has no outline: `Cancel`.
 * While [on] is true the button is filled as a choice that is picked.
 */
internal class OutlineButton(text: String, private val main: Boolean = false, private val small: Boolean = false, private val bare: Boolean = false, private val inverse: Boolean = false) : JButton(text) {
  /** The colour of the words of a [bare] button; null for the dim one. */
  var bareInk: java.awt.Color? = null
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

  /**
   * The ground the button stands on, when its owner paints one that is not opaque: the box of a commit or a comment.
   * The ring is chosen against it. Null: the ground of the first opaque ancestor.
   */
  var standsOn: java.awt.Color? = null

  /** The ground behind the button, which the ring has to show on: [standsOn], else the first opaque ancestor, else the panel. */
  internal fun ringGround(): java.awt.Color =
    standsOn ?: generateSequence<java.awt.Component>(this) { it.parent }.firstOrNull { it !== this && it.isOpaque }?.background ?: J3Colors.panel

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
      val dark = !com.intellij.ui.JBColor.isBright()
      val ground = when {
        off != null -> null
        main -> java.awt.Color(buttonLook(main = true, on = on, enabled = true, hover = over, dark = dark).ground!!)
        inverse -> J3Colors.text
        on -> J3Colors.selection
        over && !bare -> J3Colors.hover
        else -> null
      }
      if (focused && off == null) {
        // The ring is the outermost line. One pixel of the ground behind stays between it and the button, which is drawn smaller.
        val behind = ringGround()
        val fill = ground?.let { it.rgb and 0xFFFFFF }
        g2.color = java.awt.Color(focusRing(fill, behind.rgb and 0xFFFFFF, dark))
        g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
        val gap = JBUI.scale(2)
        g2.translate(gap, gap)
      }
      val w = if (focused && off == null) width - 2 * JBUI.scale(2) else width
      val h = if (focused && off == null) height - 2 * JBUI.scale(2) else height
      if (ground != null) {
        g2.color = ground
        g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc)
      }
      if (outlineDrawn(bare, focused) && !(bare && focused)) {
        g2.color = when {
          off != null -> java.awt.Color(off.line)
          main -> ground ?: J3Colors.accent
          inverse -> J3Colors.text
          small -> J3Colors.line
          else -> J3Colors.strongLine
        }
        g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc)
      }
      if (focused && off == null) JBUI.scale(2).let { g2.translate(-it, -it) }
      // The words, once, in the middle of what the border leaves: where the platform's own painter put them, without
      // its second, shifted pass for a disabled button.
      g2.color = when {
        off != null -> java.awt.Color(off.text)
        main -> J3Colors.onAccent
        inverse -> J3Colors.window
        bare -> bareInk ?: J3Colors.dim
        else -> J3Colors.text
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
