package j3.ui.kit

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI

/**
 * The kit's tokens for Swing panels: a [JBColor] per [KitColor] that follows the theme's light and dark, and the
 * spaces and radii scaled for the screen. No Swing panel of j3 uses it yet; each one moves in its own step.
 */
object KitSwing {
  /** [token] as a colour of both themes. */
  fun color(token: KitColor): JBColor = JBColor(token.light, token.dark)

  /** A space or radius of the kit ([KitSpace], [KitRadius]) in pixels of the screen. */
  fun space(px: Int): Int = JBUI.scale(px)
}
