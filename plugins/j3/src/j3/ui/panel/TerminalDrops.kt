package j3.ui.panel

import com.intellij.ide.dnd.FileCopyPasteUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.ui.AbstractPainter
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.IdeGlassPaneUtil
import com.intellij.terminal.JBTerminalWidget
import com.intellij.terminal.ui.TerminalWidget
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBUI
import j3.ui.dropWord
import j3.ui.droppedPaths
import j3.ui.kit.FOCUS_RING
import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import org.jetbrains.plugins.terminal.ShellTerminalWidget
import java.awt.BasicStroke
import java.awt.Component
import java.awt.Graphics2D
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.awt.dnd.DropTargetEvent
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.TransferHandler

/**
 * [paths] as they are typed into a shell: each in single quotes, a space after it, and no line end. Null when one
 * of them has a control character, which a terminal takes for a key, or a backslash, which shells read in two ways.
 */
internal fun shellPaths(paths: List<Path>): String? {
  if (paths.isEmpty() || paths.any { path -> !path.isAbsolute || path.toString().any { it.isISOControl() || it == '\\' } }) return null
  return paths.joinToString(" ", postfix = " ") { "'" + it.toString().replace("'", "'\\''") + "'" }
}

/**
 * Whether what is [typed] on the line of a shell ends inside a quote or behind a backslash: a quoted path put there
 * would end that quote, and its name would be read as commands.
 */
internal fun quoteOpen(typed: String): Boolean {
  var quote: Char? = null
  var at = 0
  while (at < typed.length) {
    val c = typed[at++]
    when {
      c == '\\' && quote != '\'' -> if (at++ >= typed.length) return true
      quote == null -> if (c == '\'' || c == '"' || c == '`') quote = c
      c == quote -> quote = null
    }
  }
  return quote != null
}

/**
 * Files dropped on the shell of [widget] are typed there as their paths, quoted. Enter is never pressed. [refused]
 * is told why nothing was typed.
 */
internal fun installTerminalDrops(widget: TerminalWidget, parent: Disposable, refused: (String) -> Unit) {
  if (java.awt.GraphicsEnvironment.isHeadless()) return
  val jedi = JBTerminalWidget.asJediTermWidget(widget) ?: return
  val panel = jedi.terminalPanel
  val ring = DropRing(panel, parent)
  panel.putClientProperty(DropRing::class.java, ring)
  panel.transferHandler = object : TransferHandler() {
    override fun canImport(support: TransferSupport): Boolean {
      val takes = support.isDrop && support.sourceDropActions and COPY != 0 && widget.ttyConnector != null && FileCopyPasteUtil.isFileListFlavorAvailable(support.dataFlavors)
      if (takes) support.dropAction = COPY
      ring.show(takes)
      return takes
    }

    override fun importData(support: TransferSupport): Boolean {
      val takes = canImport(support)
      ring.show(false)
      if (!takes) return false
      return typePaths(jedi, droppedPaths(support.transferable), refused).also { if (it) widget.requestFocus() }
    }
  }
  panel.dropTarget?.addDropTargetListener(object : DropTargetAdapter() {
    override fun dragExit(e: DropTargetEvent) = ring.show(false)
    override fun drop(e: DropTargetDropEvent) = ring.show(false)
  })
}

/** Types [paths] into the shell of [jedi]; false when nothing was typed, and [refused] is told why. What the user typed on the line is as the platform reads it off the screen. */
internal fun typePaths(jedi: JBTerminalWidget, paths: List<Path>, refused: (String) -> Unit): Boolean {
  val shell = jedi as? ShellTerminalWidget
  val quotes = shellQuotes(shell?.shellCommand, j3.agents.ON_WINDOWS)
  if (quotes == null) {
    refused(dropWord("refused.shell"))
    return false
  }
  val typed = if (j3.agents.ON_WINDOWS) windowsShellPaths(paths.map { it.toString() }, quotes) else shellPaths(paths)
  if (typed == null || shell?.typedShellCommand?.let { quoteOpen(it, quotes) } == true) {
    refused(dropWord(if (typed == null) "refused.terminal" else "refused.quote"))
    return false
  }
  // As the keys and a paste go: off the UI thread, in their order.
  (jedi.terminalStarter ?: return false).sendString(typed, true)
  return true
}

/**
 * The kit's ring inside the terminal [panel], over its text: a border would give the shell another size. It is in the
 * glass pane of the window only while it shows, and not longer than [parent].
 */
internal class DropRing(private val panel: JComponent, private val parent: Disposable) : AbstractPainter() {
  private var shown: Disposable? = null

  fun show(on: Boolean) {
    if (on == (shown != null)) return
    shown?.let(Disposer::dispose)
    shown = null
    if (on && panel.isShowing) shown = Disposer.newDisposable(parent, "j3 terminal drop").also { IdeGlassPaneUtil.find(panel).addPainter(panel, this, it) }
    panel.rootPane?.glassPane?.repaint()
  }

  override fun needsRepaint(): Boolean = shown != null

  override fun executePaint(component: Component, g: Graphics2D) {
    val config = GraphicsUtil.setupAAPainting(g)
    val line = JBUI.scale(FOCUS_RING)
    g.color = KitSwing.color(KitColor.FocusRing)
    g.stroke = BasicStroke(line.toFloat())
    g.drawRect(line / 2, line / 2, component.width - line, component.height - line)
    config.restore()
  }
}
