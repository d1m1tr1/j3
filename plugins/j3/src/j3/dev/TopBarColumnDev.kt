package j3.dev

import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ex.ActionButtonLook
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerEx
import com.intellij.openapi.wm.impl.headertoolbar.MainToolbar
import com.intellij.toolWindow.ResizeStripeManager
import com.intellij.toolWindow.ToolWindowToolbar
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import j3.ui.J3_DARK
import j3.ui.J3_LIGHT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.Frame
import java.awt.Point
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.swing.Icon
import javax.swing.JFrame
import javax.swing.SwingUtilities

/*
 * The dev command `top-bar-column [name]` (#83): where the icon at the right end of the top bar stands and where the
 * icons of the side bars stand, in the window's coordinates. It goes through j3 Light and j3 Dark, compact mode, the
 * names of the side bars, a wider side bar, a maximised window and hidden side bars, then through the other themes, and
 * puts every setting back. It paints the top right corner in-process, twice as large:
 * `dev-top-bar-<name>-<theme>[-names].png` in the dev home.
 */

private const val CORNER_W = 160
private const val CORNER_H = 220
private const val SETTLE_MS = 1200L

internal suspend fun topBarColumn(project: Project, name: String, say: (String) -> Unit): String {
  val frame = withContext(Dispatchers.EDT) { WindowManager.getInstance().getFrame(project) } ?: return "no window"
  val laf = LafManager.getInstance()
  val before = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel }
  val settings = UISettings.getInstance()
  val compact = settings.compactMode
  val names = settings.showToolWindowsNames
  val leftWidth = settings.toolWindowLeftSideCustomWidth
  val rightWidth = settings.toolWindowRightSideCustomWidth
  val hidden = settings.hideToolStripes
  val state = frame.extendedState
  var states = 0
  var off = 0
  suspend fun measure(said: String) {
    delay(SETTLE_MS)
    val seen = withContext(Dispatchers.EDT) { frame.validate(); columnOf(frame) }
    states++
    if (!seen.inLine) off++
    say("$said: ${seen.words}")
  }
  try {
    inBothThemes { theme ->
      for (small in listOf(false, true)) {
        withContext(Dispatchers.EDT) { density(small) }
        for (named in listOf(false, true)) {
          withContext(Dispatchers.EDT) { stripeNames(named) }
          val said = "$theme compact=$small names=$named"
          measure(said)
          if (!small) withContext(Dispatchers.EDT) { corner(frame, "dev-top-bar-$name-$theme${if (named) "-names" else ""}.png") }
          withContext(Dispatchers.EDT) { hideStripes(true) }
          measure("$said stripes=hidden")
          withContext(Dispatchers.EDT) { hideStripes(false) }
        }
        // As after a drag of the side bar's edge.
        withContext(Dispatchers.EDT) { rightWidth(project, 80) }
        measure("$theme compact=$small names=true width=80")
      }
      withContext(Dispatchers.EDT) { density(false); stripeNames(false); frame.extendedState = Frame.MAXIMIZED_BOTH }
      measure("$theme maximised")
      withContext(Dispatchers.EDT) { frame.extendedState = state }
      delay(SETTLE_MS)
    }
    for (theme in withContext(Dispatchers.EDT) { laf.installedThemes.filter { it.id != J3_LIGHT && it.id != J3_DARK && !it.name.contains("contrast", ignoreCase = true) }.toList() }) {
      withContext(Dispatchers.EDT) { laf.setCurrentLookAndFeel(theme, false); laf.updateUI() }
      delay(SETTLE_MS)
      for (small in listOf(false, true)) {
        withContext(Dispatchers.EDT) { density(small) }
        measure("'${theme.name}' compact=$small names=false")
      }
    }
  }
  finally {
    withContext(NonCancellable + Dispatchers.EDT) {
      if (before != null) { laf.setCurrentLookAndFeel(before, false); laf.updateUI() }
      frame.extendedState = state
      hideStripes(hidden)
      stripeNames(names)
      settings.toolWindowLeftSideCustomWidth = leftWidth
      settings.toolWindowRightSideCustomWidth = rightWidth
      ToolWindowManagerEx.getInstanceEx(project).setShowNames(names)
      density(compact)
    }
  }
  return "states=$states notInLine=$off"
}

private fun density(compact: Boolean) {
  if (UISettings.getInstance().compactMode == compact) return
  UISettings.getInstance().compactMode = compact
  LafManager.getInstance().applyDensity()
}

private fun stripeNames(on: Boolean) {
  if (UISettings.getInstance().showToolWindowsNames == on) return
  UISettings.getInstance().showToolWindowsNames = on
  ResizeStripeManager.applyShowNames()
}

private fun rightWidth(project: Project, width: Int) {
  UISettings.getInstance().toolWindowRightSideCustomWidth = width
  ToolWindowManagerEx.getInstanceEx(project).setShowNames(true)
}

private fun hideStripes(hide: Boolean) {
  UISettings.getInstance().hideToolStripes = hide
  UISettings.getInstance().fireUISettingsChanged()
}

private class Column(val inLine: Boolean, val words: String)

/** With the side bar hidden there is nothing to be in line with. */
private fun columnOf(frame: JFrame): Column {
  val bar = UIUtil.findComponentOfType(frame.rootPane, MainToolbar::class.java) ?: return Column(false, "no top bar")
  val groups = bar.components.filter { it is ActionToolbar && it.isVisible && it.width > 0 }
  val last = (groups.lastOrNull() as? java.awt.Container)?.components?.lastOrNull { it.isVisible }
  val first = (groups.firstOrNull() as? java.awt.Container)?.components?.firstOrNull { it.isVisible }
  val gear = (last as? ActionButton)?.let { iconCentre(it, frame) }
  val right = stripeCentres(frame, ToolWindowAnchor.RIGHT)
  val left = stripeCentres(frame, ToolWindowAnchor.LEFT)
  val start = first?.let { SwingUtilities.convertRectangle(it.parent, it.bounds, frame) }
  return Column(gear != null && right.all { it == gear },
                "width=${frame.width} gear=$gear button=${last?.width}x${last?.height} right=${right.distinct()} of ${right.size} " +
                "fromRight=${gear?.let { frame.width - it }} left=${left.distinct()} of ${left.size} barStarts=${start?.x} width=${start?.width} (${first?.javaClass?.simpleName})")
}

private fun stripeCentres(frame: JFrame, side: ToolWindowAnchor): List<Double> =
  UIUtil.findComponentsOfType(frame.rootPane, ToolWindowToolbar::class.java).filter { it.anchor == side && it.isShowing }
    .flatMap { UIUtil.findComponentsOfType(it, ActionButton::class.java) }.filter { it.isShowing && it.width > 0 }.map { iconCentre(it, frame) }

/** The middle of the icon as the button's own look places it. The platform keeps the look and its place to itself. */
private fun iconCentre(button: ActionButton, frame: Component): Double {
  val icon = button.icon
  val look = ActionButton::class.java.getDeclaredMethod("getButtonLook").apply { isAccessible = true }.invoke(button) as ActionButtonLook
  val place = generateSequence<Class<*>>(look.javaClass) { it.superclass }.firstNotNullOf { type ->
    type.declaredMethods.firstOrNull { it.name == "getIconPosition" && !it.isBridge && it.parameterTypes.lastOrNull() == Icon::class.java }
  }.apply { isAccessible = true }.invoke(look, button, icon) as Point
  return SwingUtilities.convertPoint(button, place.x, 0, frame).x + icon.iconWidth / 2.0
}

private fun corner(frame: JFrame, name: String) {
  val image = BufferedImage(CORNER_W * 2, CORNER_H * 2, BufferedImage.TYPE_INT_RGB)
  val g = image.createGraphics()
  g.scale(2.0, 2.0)
  g.translate(CORNER_W - frame.width, 0)
  frame.paint(g)
  g.dispose()
  ImageIO.write(image, "png", J3Paths.home().resolve(name).toFile())
}
