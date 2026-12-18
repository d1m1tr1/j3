package j3.ui

import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import java.awt.Color
import javax.swing.UIManager

/**
 * The colours j3 draws its items of the title bar in: "New thread", the run widget, the worktree mark. They are the
 * header's, never the panel's: a light theme may have a dark header, and the words of its panel are unreadable there.
 */
data class HeaderPaint(val dark: Boolean, val foreground: Color, val dim: Color, val hover: Color, val pillGround: Color)

/**
 * The header's colours out of the main toolbar's keys of the [theme]. What the theme has no key for is the [panel]'s:
 * a theme whose header is drawn like its panel (j3 Dark) says nothing of the header's words, and keeps them.
 */
fun headerPaint(theme: (String) -> Color?, panel: HeaderPaint): HeaderPaint {
  val ground = theme("MainToolbar.background")
  val words = theme("MainToolbar.foreground")
  val dark = ground?.let { ColorUtil.isDark(it) } ?: panel.dark
  return HeaderPaint(
    dark = dark,
    foreground = words ?: panel.foreground,
    // The header has no key for dimmer words. On a header as dark as the panel the panel's fit; on another they lie
    // between the header's words and its ground.
    dim = if (dark != panel.dark && words != null && ground != null) ColorUtil.mix(ground, words, 0.6) else panel.dim,
    hover = theme("MainToolbar.Icon.hoverBackground") ?: panel.hover,
    pillGround = theme("MainToolbar.Dropdown.background") ?: panel.pillGround,
  )
}

/** The shade of a colour of the boards that fits a header that is [dark] or light, whatever the theme is. */
fun headerShade(shade: KitColor, dark: Boolean): Color = Color(shade.of(dark))

/** The header's colours of the theme that is on. On the UI thread. */
internal fun currentHeaderPaint(): HeaderPaint = headerPaint(
  { key -> UIManager.getColor(key) },
  HeaderPaint(dark = !JBColor.isBright(), foreground = UIUtil.getLabelForeground(), dim = KitSwing.color(KitColor.InkMuted), hover = KitSwing.color(KitColor.SurfaceControl), pillGround = KitSwing.color(KitColor.SurfaceIsland)),
)
