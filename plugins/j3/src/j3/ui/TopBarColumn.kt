package j3.ui

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.impl.headertoolbar.MainToolbar
import com.intellij.toolWindow.ToolWindowToolbar
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.ui.kit.SIDE_BAR_LINE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.Container
import java.awt.Graphics
import java.awt.Insets
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.ContainerEvent
import java.awt.event.ContainerListener
import javax.swing.JLayeredPane
import javax.swing.JRootPane
import javax.swing.border.Border

/*
 * The last button of the top bar, the settings gear, stands in one column with the icons of the right side bar. The
 * platform gives every button of the top bar the same room on both sides, so the two agree only when the theme's
 * numbers happen to. Here the room right of the last button is worked out from the side bar instead. A user who puts
 * another button at the end of the bar has that one in the column.
 */

/** What places an icon in the right side bar, in pixels: the [width] of its button, the room the theme keeps at its sides and the [icon]. */
internal data class SideBarColumn(val width: Int, val left: Int, val right: Int, val icon: Int) {
  /** Twice the distance from the window's right edge to the middle of the icon. The side bar rounds as its button does. */
  val twiceFromRight: Int get() = 2 * (width - left - (width - left - right - icon) / 2) - icon
}

/** The room to keep right of a top bar button [button] wide, so that its middle is on the [column]. */
internal fun roomAfterLast(column: SideBarColumn, button: Int): Int = ((column.twiceFromRight - button) / 2).coerceAtLeast(0)

/**
 * The column by the theme and the settings, not by the side bar on the screen: a hidden side bar has the same column.
 * A side bar with names has the width the user gave it, and that width holds its line.
 */
internal fun currentSideBarColumn(): SideBarColumn {
  val settings = UISettings.getInstance()
  val names = settings.showToolWindowsNames
  val theirs = settings.toolWindowRightSideCustomWidth
  val room = JBUI.CurrentTheme.Toolbar.stripeToolbarButtonIconPadding(false, names)
  return SideBarColumn(
    width = if (names && theirs > 0) theirs - JBUI.scale(SIDE_BAR_LINE) else JBUI.CurrentTheme.Toolbar.stripeToolbarButtonSize().width,
    left = room.left,
    right = room.right,
    icon = JBUI.scale(JBUI.CurrentTheme.Toolbar.stripeToolbarButtonIconSize()),
  )
}

/** The [platform]'s border of a top bar button, with the room at the right asked anew each time the bar is laid out. */
internal class LastButtonBorder(val platform: Border?, private val room: () -> Int) : Border {
  override fun getBorderInsets(c: Component): Insets =
    (platform?.getBorderInsets(c) ?: JBUI.emptyInsets()).let { Insets(it.top, it.left, it.bottom, room()) }

  override fun isBorderOpaque(): Boolean = false
  override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, width: Int, height: Int) {}
}

/** Keeps the last button of the top bar of one window on the column. The platform makes the bar and its buttons anew when it likes. */
internal class TopBarColumn(private val root: JRootPane) : ContainerListener {
  private val sideBarMoved = object : ComponentAdapter() {
    override fun componentResized(e: ComponentEvent) = layOut()
    override fun componentShown(e: ComponentEvent) = layOut()
  }

  init {
    root.layeredPane.addContainerListener(this)
    root.layeredPane.components.filter(::isBar).forEach(::follow)
    place()
  }

  /** The header and the bar are under the window's content; balloons and popups are over it. */
  private fun isBar(child: Component): Boolean =
    child !== root.contentPane && child is Container && JLayeredPane.getLayer(child as? javax.swing.JComponent ?: return false) < JLayeredPane.DEFAULT_LAYER

  /** The buttons themselves are not looked into. */
  private fun follow(part: Component) {
    if (part !is Container || part is ActionButton) return
    part.removeContainerListener(this)
    part.addContainerListener(this)
    if (part !is ActionToolbar) part.components.forEach(::follow)
  }

  private fun leave(part: Component) {
    if (part !is Container) return
    part.removeContainerListener(this)
    part.components.forEach(::leave)
  }

  override fun componentAdded(e: ContainerEvent) {
    if (e.container !== root.layeredPane) {
      if (e.container !is ActionToolbar) follow(e.child)
    }
    else if (isBar(e.child)) follow(e.child)
    else return
    place()
  }

  override fun componentRemoved(e: ContainerEvent) {
    leave(e.child)
    if (e.container !== root.layeredPane) place()
  }

  private fun buttons(): List<Component> = UIUtil.findComponentOfType(root, MainToolbar::class.java)?.components
    ?.filter { it is ActionToolbar && it.isVisible }?.flatMap { (it as Container).components.asList() }.orEmpty()

  private fun place() {
    val buttons = buttons()
    val last = buttons.lastOrNull { it.isVisible }
    for (button in buttons.filterIsInstance<ActionButton>()) {
      val border = button.border
      if (button === last) {
        if (border !is LastButtonBorder) button.border = LastButtonBorder(border) {
          roomAfterLast(currentSideBarColumn(), maxOf(ActionToolbar.experimentalToolbarMinimumButtonSize().width, button.icon.iconWidth))
        }
      }
      else if (border is LastButtonBorder) button.border = border.platform
    }
  }

  private fun layOut() {
    buttons().lastOrNull { it.isVisible }?.revalidate()
  }

  /** Follows the right side bar of the project that is in the window now. */
  fun followSideBar() {
    for (bar in UIUtil.findComponentsOfType(root, ToolWindowToolbar::class.java)) {
      if (bar.anchor != ToolWindowAnchor.RIGHT) continue
      bar.removeComponentListener(sideBarMoved)
      bar.addComponentListener(sideBarMoved)
    }
    layOut()
  }

  companion object {
    private val KEY = Any()

    /** On macOS only: elsewhere the window's own buttons stand at the right end of the top bar. */
    suspend fun install(project: Project) {
      if (!SystemInfoRt.isMac) return
      withContext(Dispatchers.EDT) {
        // The side bars are in the window once the tool windows are made.
        ToolWindowManager.getInstance(project).invokeLater {
          val root = WindowManager.getInstance().getFrame(project)?.rootPane ?: return@invokeLater
          val column = root.getClientProperty(KEY) as? TopBarColumn ?: TopBarColumn(root).also { root.putClientProperty(KEY, it) }
          column.followSideBar()
        }
      }
    }
  }
}
