package j3.ui.kit

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI

/**
 * The kit's tokens for Swing panels: a [JBColor] per [KitColor] that follows the theme's light and dark, and the
 * spaces and radii scaled for the screen.
 */
object KitSwing {
  /** [token] as a colour of both themes. */
  fun color(token: KitColor): JBColor = JBColor(token.light, token.dark)

  /** A resolved label colour with its alpha channel. */
  fun argb(value: Int): java.awt.Color = java.awt.Color(value, true)

  /** Inset a row on the sides and below, without adding room above it. */
  fun rowInsets(left: Int, bottom: Int, right: Int) = JBUI.Borders.empty(0, left, bottom, right)

  fun horizontalInsets(gap: Int) = JBUI.Borders.empty(0, gap)

  /** A hairline and the optically heavier stroke of small overlaid glyphs. */
  val hairline: Int get() = space(1)
  val glyphStroke: Float get() = JBUI.scale(1.2f)

  /** A space or radius of the kit ([KitSpace], [KitRadius]) in pixels of the screen. */
  fun space(px: Int): Int = JBUI.scale(px)
}
