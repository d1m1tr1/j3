package j3.ui.diff

import com.intellij.util.ui.JBUI
import j3.ui.kit.ButtonKind
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.ui.kit.PRIMARY_BUTTON
import j3.ui.kit.kitColors
import j3.ui.kit.kitRgb
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.JButton
import javax.swing.plaf.basic.BasicButtonUI

private val lightButtons by lazy { kitColors(false) }
private val darkButtons by lazy { kitColors(true) }
private const val OPAQUE = -0x1000000

private fun smooth(g: Graphics): Graphics2D = (g.create() as Graphics2D).apply { setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON) }

/** How a button is drawn: its fill, null for none, its outline and its words, each as `0xRRGGBB`. */
data class ButtonLook(val ground: Int?, val line: Int?, val text: Int)

/**
 * The look of an [OutlineButton]. A button that is disabled has no fill. This is also true of the [main] one and one
 * that is [on]. It has a quiet outline. Its words are dimmer than those of an enabled button, and they are still
 * plainly readable on the panel.
 */
fun buttonLook(
  main: Boolean, on: Boolean, enabled: Boolean, hover: Boolean, dark: Boolean,
  bare: Boolean = false, inverse: Boolean = false, pressed: Boolean = false,
): ButtonLook {
  val colors = if (dark) darkButtons else lightButtons
  val kind = when {
    main -> ButtonKind.Primary
    bare -> ButtonKind.Ghost
    else -> ButtonKind.Default
  }
  val look = j3.ui.kit.buttonLook(kind, hover, pressed, enabled, colors)
  if (enabled && inverse) return ButtonLook(colors.ink.kitRgb(), colors.ink.kitRgb(), colors.surfaceFrame.kitRgb())
  val fill = if (enabled && on && !main) colors.selection else look.ground
  return ButtonLook(fill.takeIf { it.alpha > 0f }?.kitRgb(), look.edge?.kitRgb(), look.ink.kitRgb())
}

/**
 * The colour of the focus ring of a button, as `0xRRGGBB`, in the theme that is [dark] or light. The ring stands outside
 * the button, next to the [ground] behind it. [fill] is the fill of the button, null for none. The ring is the focus
 * colour. When that has less than 3 to 1 on the ground or the fill, the ring is the text colour.
 */
fun focusRing(fill: Int?, ground: Int, dark: Boolean): Int {
  fun least(ring: Int) = minOf(j3.ui.contrast(ring, ground), fill?.let { j3.ui.contrast(ring, it) } ?: Double.MAX_VALUE)
  val choices = listOf(KitColor.FocusRing.of(dark), KitColor.Ink.of(dark))
  return choices.firstOrNull { least(it) >= 3.0 } ?: choices.maxByOrNull { least(it) }!!
}

/** Whether the outline of an [OutlineButton] is drawn: always, except for a [bare] button that has no focus. A bare button has a ring while it has the focus. */
fun outlineDrawn(bare: Boolean, focused: Boolean): Boolean = !bare || focused

/** The colour of the picture of an icon button, as `0xRRGGBB`: one that is off has a colour of its own, which is still seen on the panel. */
fun iconInk(enabled: Boolean, dark: Boolean, hover: Boolean = false): Int {
  val colors = if (dark) darkButtons else lightButtons
  return j3.ui.kit.iconButtonLook(hover, false, enabled, false, colors).ink.kitRgb()
}

/**
 * The words of every kind of button in every state on the ground they stand on, in the theme that is [dark] or
 * light: for the states sheet and for the test of their contrast. A button with no fill stands on the panel, and
 * one that is off also in the box of a comment.
 */
fun buttonInks(dark: Boolean): List<j3.ui.Ink> {
  fun look(
    name: String, main: Boolean = false, on: Boolean = false, enabled: Boolean = true, hover: Boolean = false,
    ground: KitColor = KitColor.SurfaceIsland, bare: Boolean = false,
  ): j3.ui.Ink {
    val made = buttonLook(main, on, enabled, hover, dark, bare = bare)
    return j3.ui.Ink(name, made.text, made.ground ?: ground.of(dark), if (enabled) j3.ui.TEXT_CONTRAST else j3.ui.QUIET_CONTRAST)
  }
  fun icon(name: String, enabled: Boolean, ground: KitColor) =
    j3.ui.Ink(name, iconInk(enabled, dark, hover = ground == KitColor.SurfaceControl), ground.of(dark), j3.ui.QUIET_CONTRAST)
  return listOf(
    look("button"), look("button under the pointer", hover = true), look("button that is on", on = true),
    look(PRIMARY_BUTTON, main = true), look("primary button under the pointer", main = true, hover = true),
    look("button that is off", enabled = false), look("main button that is off", main = true, enabled = false),
    look("button that is off, in the box of a comment", enabled = false, ground = KitColor.SurfaceSunken),
    look("button without an outline", bare = true),
    look("Cancel in the box of a comment", bare = true, ground = KitColor.SurfaceSunken),
    icon("icon button", true, KitColor.SurfaceIsland), icon("icon button under the pointer", true, KitColor.SurfaceControl),
    icon("icon button that is off", false, KitColor.SurfaceIsland),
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
internal class OutlineButton(
  text: String,
  private val main: Boolean = false,
  private val small: Boolean = false,
  private val bare: Boolean = false,
  private val inverse: Boolean = false,
) : JButton(text) {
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
    standsOn ?: generateSequence<java.awt.Component>(this) { it.parent }.firstOrNull { it !== this && it.isOpaque }?.background ?: KitSwing.color(KitColor.SurfaceIsland)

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
    val type = KitSwingType()
    border = JBUI.Borders.empty(KitSpace.s0_5, when {
      bare && compact -> KitSpace.s1
      tight -> KitSpace.s2
      else -> KitSpace.s3
    })
    font = when {
      main -> type.bodyStrong
      tight -> type.secondary
      else -> type.body
    }
    minimumHeight = KitSwing.space(if (tight) type.sizes.row1 else type.sizes.controlH)
  }

  private var minimumHeight = 0

  override fun getPreferredSize() = super.getPreferredSize().apply { height = maxOf(height, minimumHeight) }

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
      val arc = KitSwing.space(KitRadius.control) * 2
      val over = shown?.hovered ?: model.isRollover
      val focused = isEnabled && (shown?.focused ?: isFocusOwner)
      val dark = !com.intellij.ui.JBColor.isBright()
      val look = buttonLook(main, on, isEnabled, over, dark, bare, inverse, model.isPressed)
      val ground = look.ground?.let { KitSwing.argb(it or OPAQUE) }
      val gap = if (focused) KitSwing.space(j3.ui.kit.FOCUS_RING + j3.ui.kit.FOCUS_OFFSET_BUTTON) else 0
      if (focused) {
        // The ring is the outermost line. One pixel of the ground behind stays between it and the button, which is drawn smaller.
        val behind = ringGround()
        val fill = ground?.let { it.rgb and 0xFFFFFF }
        g2.color = KitSwing.argb(focusRing(fill, behind.rgb and 0xFFFFFF, dark) or OPAQUE)
        val ring = KitSwing.space(j3.ui.kit.FOCUS_RING)
        val oldStroke = g2.stroke
        g2.stroke = java.awt.BasicStroke(ring.toFloat())
        g2.drawRoundRect(ring / 2, ring / 2, width - ring, height - ring, arc, arc)
        g2.stroke = oldStroke
        g2.translate(gap, gap)
      }
      val w = width - 2 * gap
      val h = height - 2 * gap
      if (ground != null) {
        g2.color = ground
        g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc)
      }
      val edge = look.line?.let { KitSwing.argb(it or OPAQUE) }
      if (edge != null) {
        g2.color = edge
        g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc)
      }
      g2.translate(-gap, -gap)
      g2.color = KitSwing.argb(look.text or OPAQUE)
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

internal fun reviewButton(text: String, main: Boolean = false, small: Boolean = false, bare: Boolean = false, inverse: Boolean = false) =
  OutlineButton(text, main, small, bare, inverse)
