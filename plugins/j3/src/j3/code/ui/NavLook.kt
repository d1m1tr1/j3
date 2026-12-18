package j3.code.ui

import j3.ui.kit.KIT_BASE
import j3.ui.kit.KitColor
import j3.ui.kit.kitType
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.font.TextAttribute
import java.awt.geom.RoundRectangle2D
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.JComponent

/**
 * How the navigation parts are drawn: the theme ([dark] or light), the font of words ([ui]) and of code ([mono]),
 * and the [scale] of the screen (1 is the boards' own pixels). Plain values: whoever shows a part reads them from
 * the theme and hands them in; nothing here asks the platform for anything.
 */
class NavLook(val dark: Boolean, private val ui: Font, private val mono: Font, val scale: Float = 1f) {
  internal val type = kitType(Math.round(ui.size2D / scale))
  internal val secondary: Font get() = words(type.secondary.size)

  /** [px] of the boards as pixels here. */
  fun px(px: Int): Int = Math.round(px * scale)

  /** The font of words, [px] high as the boards count it. */
  fun words(px: Int = type.body.size, bold: Boolean = false): Font = ui.deriveFont(if (bold) Font.BOLD else Font.PLAIN, px * scale)

  /** The code family at the kit size, 12 px on the boards. */
  fun code(px: Int = type.code.size, bold: Boolean = false): Font = mono.deriveFont(if (bold) Font.BOLD else Font.PLAIN, px * scale)

  /** A caption in capitals: 11 px, heavy, its letters a little apart. */
  fun caption(): Font = words(type.badge.size, bold = true).deriveFont(mapOf(TextAttribute.TRACKING to 0.06f))

  fun color(token: KitColor): Color = Color(token.of(dark))

  /** How wide [text] is in [font] as it is drawn here: smoothed, its letters at their own widths and not at whole pixels. */
  fun width(font: Font, text: String): Int = if (text.isEmpty()) 0 else Math.ceil(font.getStringBounds(text, DRAWN).width).toInt()

  private companion object {
    val DRAWN = FontRenderContext(null, true, true)
  }
}

/** The kit colours for navigation parts, resolved by [NavLook] for both on-screen and offscreen use. */
object NavShades {
  val text = KitColor.Ink
  val dim = KitColor.InkMuted
  val selectedDim = KitColor.InkOnSelectionMuted
  val quiet = KitColor.InkMuted
  val faint = KitColor.InkMuted
  val line = KitColor.Border
  val panel = KitColor.SurfaceIsland
  val selection = KitColor.Selection
  val link = KitColor.Link
  val popupGround = KitColor.SurfaceIsland
  val popupLine = KitColor.BorderStrong
  val buttonLine = KitColor.BorderStrong
  val stripGround = KitColor.SurfaceSunken
  val warnLine = KitColor.Warning
  val warnText = KitColor.Warning
  val rowUnder = KitColor.SurfaceControl
}

/** The first of [families] this machine has, else [fallback]. */
private fun family(families: List<String>, fallback: String): String {
  val have = try {
    GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.toSet()
  }
  catch (_: Throwable) {
    emptySet()
  }
  return families.firstOrNull { it in have } ?: fallback
}

/**
 * The look of the boards themselves, for pictures drawn off screen: the dark theme, Inter where the machine has it,
 * and the system's own fixed-width font. No font of a product is named here: the app hands its code font to
 * [NavLook] itself.
 */
fun boardLook(dark: Boolean = true, scale: Float = 1f): NavLook =
  NavLook(
    dark, Font(family(listOf("Inter", "Helvetica Neue", "Arial"), Font.SANS_SERIF), Font.PLAIN, KIT_BASE).deriveFont(KIT_BASE * scale),
    Font(Font.MONOSPACED, Font.PLAIN, kitType().code.size), scale,
  )

/** A part that draws itself, and has a name for a reader of the screen: a bare component has none. */
open class NavPart : JComponent() {
  override fun getAccessibleContext(): AccessibleContext {
    val have = accessibleContext
    if (have != null) return have
    val made = object : AccessibleJComponent() {
      override fun getAccessibleRole(): AccessibleRole = AccessibleRole.PANEL
    }
    accessibleContext = made
    return made
  }
}

internal fun Graphics.smooth(): Graphics2D = (create() as Graphics2D).apply {
  setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
  setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
  setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
  setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
}

internal fun Graphics2D.fillRound(color: Color, x: Int, y: Int, width: Int, height: Int, radius: Int) {
  this.color = color
  fill(RoundRectangle2D.Float(x.toFloat(), y.toFloat(), width.toFloat(), height.toFloat(), radius * 2f, radius * 2f))
}

/** A line one pixel wide round the inside of the box; [dashed] as the empty state of the usages list has it. */
internal fun Graphics2D.lineRound(color: Color, x: Int, y: Int, width: Int, height: Int, radius: Int, dashed: Boolean = false) {
  val before = stroke
  this.color = color
  if (dashed) stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(4f, 3f), 0f)
  draw(RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, radius * 2f, radius * 2f))
  stroke = before
}

/** [text] cut with `…` at its end so that it is no wider than [width]; empty when not even the dots fit. */
internal fun fitted(look: NavLook, font: Font, text: String, width: Int): String {
  if (width <= 0) return ""
  if (look.width(font, text) <= width) return text
  val dots = "…"
  var low = 0
  var high = text.length
  while (low < high) {
    val middle = (low + high + 1) ushr 1
    if (look.width(font, text.substring(0, middle) + dots) <= width) low = middle else high = middle - 1
  }
  return if (low == 0 && look.width(font, dots) > width) "" else text.substring(0, low).trimEnd() + dots
}

/** [text] cut with `…` at its start so that it is no wider than [width]: of a path the end is what tells. */
internal fun fittedTail(look: NavLook, font: Font, text: String, width: Int): String {
  if (width <= 0) return ""
  if (look.width(font, text) <= width) return text
  val dots = "…"
  var low = 0
  var high = text.length
  while (low < high) {
    val middle = (low + high + 1) ushr 1
    if (look.width(font, dots + text.substring(text.length - middle)) <= width) low = middle else high = middle - 1
  }
  return if (low == 0 && look.width(font, dots) > width) "" else dots + text.substring(text.length - low)
}

/** Where the words of a line box [box] high that begins at [top] stand: all fonts of one row stand on the line of the words' own font. */
internal fun JComponent.baseline(look: NavLook, top: Int, box: Int = 18): Int {
  val metrics = getFontMetrics(look.words())
  return top + (look.px(box) + metrics.ascent - metrics.descent) / 2
}

/** The font and the colour of a [part] among words that are [px] high and coloured [color]. */
internal fun partFont(look: NavLook, part: Part, px: Int): Font = if (part.mono) look.code(bold = part.bold) else look.words(px, part.bold)

internal fun partColor(look: NavLook, part: Part, color: KitColor, loud: KitColor = NavShades.text): Color =
  look.color(if (part.dim) NavShades.dim else if (part.mono && color === NavShades.dim) loud else color)

/** How wide [parts] are, drawn one after the other. */
internal fun partsWidth(look: NavLook, parts: List<Part>, px: Int = look.type.body.size): Int = parts.sumOf { look.width(partFont(look, it, px), it.text) }

/** Draws [parts] one after the other from [x] on the line [baseline]; gives where they end. A part that is quieter than the rest is drawn so; code among quiet words is as loud as text. */
internal fun JComponent.drawParts(g: Graphics2D, look: NavLook, parts: List<Part>, x: Int, baseline: Int, color: KitColor = NavShades.text, px: Int = look.type.body.size): Int {
  var at = x
  for (part in parts) {
    val font = partFont(look, part, px)
    g.font = font
    g.color = partColor(look, part, color)
    g.drawString(part.text, at, baseline)
    at += look.width(font, part.text)
  }
  return at
}
