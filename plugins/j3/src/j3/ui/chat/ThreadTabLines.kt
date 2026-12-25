package j3.ui.chat

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.AbstractPainter
import com.intellij.openapi.wm.IdeGlassPaneUtil
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.util.ui.JBUI
import j3.sessions.ThreadSessions
import java.awt.Component
import java.awt.Graphics2D
import javax.swing.SwingUtilities

/**
 * The colour label of a thread on its tab (board `RowMenu`, 3): a line of 2 px under the tab, in the label's
 * colour. Drawn over the row of tabs, which the platform draws itself: nothing of a tab is changed. Reads what is
 * kept in memory. Made and used on the UI thread.
 */
@Service(Service.Level.PROJECT)
internal class ThreadTabLines(private val project: Project) : Disposable {
  private var over: Component? = null

  /** For a dev command: each paint of the lines, with the rectangles it drew and the clip, in the coordinates of the editor area. */
  @Volatile
  var watch: ((drawn: List<java.awt.Rectangle>, clip: java.awt.Rectangle?) -> Unit)? = null

  /** The tabs of the labelled threads and where each line stands, in the coordinates of [of]: for the painter, and for a dev command. */
  fun lines(of: Component): List<Pair<java.awt.Rectangle, java.awt.Color>> {
    if (project.isDisposed) return emptyList()
    val store = ThreadSessions.getInstance().store
    val dark = j3.ui.darkTheme()
    val out = ArrayList<Pair<java.awt.Rectangle, java.awt.Color>>()
    for (window in FileEditorManagerEx.getInstanceEx(project).windows) {
      val tabs = window.tabbedPane.tabs as? JBTabsImpl ?: continue
      // An editor window that stands apart has its tabs in another window: its lines are not drawn over this one.
      if (!tabsIn(tabs, of)) continue
      for (info in tabs.tabs) {
        val thread = threadOfTab(info.`object`)?.let(store::get) ?: continue
        val argb = j3.ui.labelArgb(thread.label, dark) ?: continue
        val label = tabs.getTabLabel(info)?.takeIf { it.isShowing && it.width > 0 } ?: continue
        val at = SwingUtilities.convertRectangle(label.parent, label.bounds, of)
        // The part of the row of tabs that every parent of it leaves to see: a line never stands outside it.
        val row = SwingUtilities.convertRectangle(tabs, tabs.visibleRect, of)
        val line = tabLineIn(at, row, JBUI.scale(j3.ui.kit.KitSpace.s0_5)) ?: continue
        out += line to j3.ui.kit.KitSwing.argb(argb.toInt())
      }
    }
    return out
  }

  /** Begins to draw the lines, once the window is there; again asked, it only draws anew. */
  fun show() {
    val splitters = FileEditorManagerEx.getInstanceEx(project).splitters
    if (over == null && splitters.isShowing) {
      val painter = object : AbstractPainter() {
        override fun needsRepaint(): Boolean = true
        override fun executePaint(component: Component, g: Graphics2D) {
          val drawn = lines(component)
          // Nothing is drawn outside the editor area, whatever the place the paint was given.
          val inside = g.create(0, 0, component.width, component.height)
          try {
            for ((at, colour) in drawn) {
              inside.color = colour
              inside.fillRect(at.x, at.y, at.width, at.height)
            }
          }
          finally {
            inside.dispose()
          }
          watch?.invoke(drawn.map { it.first }, g.clipBounds)
        }
      }
      val glass = IdeGlassPaneUtil.find(splitters)
      glass.addPainter(splitters, painter, this)
      over = splitters
      follow(splitters, glass as? Component ?: splitters.rootPane?.glassPane)
    }
    over?.repaint()
  }

  /**
   * Paints the whole of [glass] anew, once, each time [editors] stands at another place of it or has another size:
   * a line that was drawn at the old place does not stay there.
   */
  private fun follow(editors: javax.swing.JComponent, glass: Component?) {
    if (glass == null) return
    var before: java.awt.Rectangle? = null
    fun look() {
      if (!editors.isShowing) return
      val now = SwingUtilities.convertRectangle(editors.parent, editors.bounds, glass)
      if (!editorsMoved(before, now)) return
      before = now
      glass.repaint()
    }
    val own = object : java.awt.event.ComponentAdapter() {
      override fun componentMoved(e: java.awt.event.ComponentEvent) = look()
      override fun componentResized(e: java.awt.event.ComponentEvent) = look()
    }
    val parents = object : java.awt.event.HierarchyBoundsAdapter() {
      override fun ancestorMoved(e: java.awt.event.HierarchyEvent) = look()
      override fun ancestorResized(e: java.awt.event.HierarchyEvent) = look()
    }
    editors.addComponentListener(own)
    editors.addHierarchyBoundsListener(parents)
    com.intellij.openapi.util.Disposer.register(this) {
      editors.removeComponentListener(own)
      editors.removeHierarchyBoundsListener(parents)
    }
    look()
  }

  override fun dispose() {
    over = null
  }
}

/** The id of the thread whose colour label the tab of [file] has: its own tab, and each browser tab of it. */
internal fun threadOfTab(file: Any?): String? = when (file) {
  is ThreadVirtualFile -> file.threadId
  is j3.ui.web.BrowserTabFile -> file.threadId.takeIf { j3.ui.web.hasThread(it) }
  else -> null
}

/**
 * The line of a tab: [high] at the foot of [label], and only the part of it that is in [row], the visible part of
 * the row of tabs. Null when no part of it is there.
 */
internal fun tabLineIn(label: java.awt.Rectangle, row: java.awt.Rectangle, high: Int): java.awt.Rectangle? {
  if (high <= 0 || label.isEmpty || row.isEmpty) return null
  return java.awt.Rectangle(label.x, label.y + label.height - high, label.width, high).intersection(row).takeUnless { it.isEmpty }
}

/** Whether the editor area stands at another place of the window, or has another size, than at the paint before: [before] is null at the first. */
internal fun editorsMoved(before: java.awt.Rectangle?, now: java.awt.Rectangle): Boolean = before != now

/** Whether the row of tabs [tabs] is a part of the editor area [area]: the tabs of an editor window that stands apart are not. */
internal fun tabsIn(tabs: Component, area: Component): Boolean = tabs !== area && SwingUtilities.isDescendingFrom(tabs, area)
