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

  /** The tabs of the labelled threads and where each line stands, in the coordinates of [of]: for the painter, and for a dev command. */
  fun lines(of: Component): List<Pair<java.awt.Rectangle, java.awt.Color>> {
    if (project.isDisposed) return emptyList()
    val store = ThreadSessions.getInstance().store
    val dark = j3.ui.darkTheme()
    val out = ArrayList<Pair<java.awt.Rectangle, java.awt.Color>>()
    for (window in FileEditorManagerEx.getInstanceEx(project).windows) {
      val tabs = window.tabbedPane.tabs as? JBTabsImpl ?: continue
      for (info in tabs.tabs) {
        val thread = (info.`object` as? ThreadVirtualFile)?.let { store.get(it.threadId) } ?: continue
        val argb = j3.ui.labelArgb(thread.label, dark) ?: continue
        val label = tabs.getTabLabel(info)?.takeIf { it.isShowing && it.width > 0 } ?: continue
        val at = SwingUtilities.convertRectangle(label.parent, label.bounds, of)
        val high = JBUI.scale(2)
        out += java.awt.Rectangle(at.x, at.y + at.height - high, at.width, high) to java.awt.Color(argb.toInt(), true)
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
          for ((at, colour) in lines(component)) {
            g.color = colour
            g.fillRect(at.x, at.y, at.width, at.height)
          }
        }
      }
      IdeGlassPaneUtil.find(splitters).addPainter(splitters, painter, this)
      over = splitters
    }
    over?.repaint()
  }

  override fun dispose() {
    over = null
  }
}
