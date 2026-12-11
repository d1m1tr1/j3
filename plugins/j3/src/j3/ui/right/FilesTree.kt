package j3.ui.right

import com.intellij.ui.ClientProperty
import com.intellij.ui.JBColor
import com.intellij.ui.hover.TreeHoverListener
import com.intellij.ui.render.RenderingUtil
import com.intellij.ui.tree.ui.Control
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.tree.TreeUtil
import j3.ui.J3Palette
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.util.function.Supplier
import javax.swing.Icon
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreeModel
import javax.swing.tree.TreePath

/**
 * The tree of Files as the board draws it. It paints the grounds of the rows on screen itself, over the width of
 * the screen less [FilesLook.SIDE] at each side, then lets the platform draw the marks and the rows. The platform's
 * own grounds are off: its picked ground stops short of the edge, and its others have no margin. [testRow] says
 * whether the row of a node is a file of tests. Made and used on the UI thread.
 */
internal class FilesTree(model: TreeModel, private val testRow: (Any?) -> Boolean) : Tree(model) {
  /** The row under the pointer; -1 for none. */
  var hovered = -1
    private set

  private val picked = JBColor(J3Palette.filesPicked.light, J3Palette.filesPicked.dark)
  private val hover = JBColor(J3Palette.hover.light, J3Palette.hover.dark)
  private val test = JBColor(J3Palette.filesTest.light, J3Palette.filesTest.dark)

  init {
    ClientProperty.put(this, RenderingUtil.CUSTOM_SELECTION_BACKGROUND, Supplier<Color> { CLEAR })
    RenderingUtil.setHoverPaintingDisabled(this, true)
    ClientProperty.put(this, Control.Painter.KEY, FilesPainter)
    ClientProperty.put(this, Control.CUSTOM_CONTROL, java.util.function.Function<TreePath, Control?> { FilesMark })
    object : TreeHoverListener() {
      override fun onHover(tree: JTree, row: Int) {
        val before = hovered
        hovered = row
        if (before != row) {
          TreeUtil.repaintRow(tree, before)
          TreeUtil.repaintRow(tree, row)
        }
      }
    }.addTo(this)
    // Rows that come or go move the row under the pointer: it is found again with the next move of the pointer.
    model.addTreeModelListener(object : javax.swing.event.TreeModelListener {
      override fun treeNodesChanged(e: javax.swing.event.TreeModelEvent) = forget()
      override fun treeNodesInserted(e: javax.swing.event.TreeModelEvent) = forget()
      override fun treeNodesRemoved(e: javax.swing.event.TreeModelEvent) = forget()
      override fun treeStructureChanged(e: javax.swing.event.TreeModelEvent) = forget()
    })
    addTreeExpansionListener(object : javax.swing.event.TreeExpansionListener {
      override fun treeExpanded(event: javax.swing.event.TreeExpansionEvent) = forget()
      override fun treeCollapsed(event: javax.swing.event.TreeExpansionEvent) = forget()
    })
  }

  /** The row under the pointer is not known any more. */
  private fun forget() {
    if (hovered < 0) return
    TreeUtil.repaintRow(this, hovered)
    hovered = -1
  }

  /** The ground of [row] as the board draws it. */
  fun groundOf(row: Int): FilesGround {
    val node = (getPathForRow(row)?.lastPathComponent as? DefaultMutableTreeNode)?.userObject
    return filesGround(testRow(node), row == hovered, isRowSelected(row))
  }

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      if (isOpaque) {
        g2.color = background
        g2.fillRect(0, 0, width, height)
      }
      val clip = g2.clipBounds ?: visibleRect
      val first = getClosestRowForLocation(0, clip.y).coerceAtLeast(0)
      val last = getClosestRowForLocation(0, clip.y + clip.height)
      if (rowCount > 0) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        // The ground follows the screen, not the width of the tree: a wide row in a narrow panel is lit as far as is seen.
        val side = JBUI.scale(FilesLook.SIDE)
        val left = visibleRect.x + side
        val wide = visibleRect.width - 2 * side
        val arc = JBUI.scale(FilesLook.CORNER * 2).toFloat()
        for (row in first..last) {
          val bounds = getRowBounds(row) ?: continue
          when (groundOf(row)) {
            FilesGround.NONE -> continue
            FilesGround.TEST -> {
              g2.color = test
              g2.fillRect(left, bounds.y, wide, bounds.height)
            }
            FilesGround.HOVER, FilesGround.PICKED -> {
              g2.color = if (isRowSelected(row)) picked else hover
              g2.fill(RoundRectangle2D.Float(left.toFloat(), bounds.y.toFloat(), wide.toFloat(), bounds.height.toFloat(), arc, arc))
            }
          }
        }
      }
    }
    finally {
      g2.dispose()
    }
    // The platform draws the marks and the rows over the grounds: its own fill of the tree is done above.
    val rows = g.create()
    try {
      ui?.paint(rows, this)
      // What the tree says when it has no rows: the platform's own tree draws it after its rows.
      emptyText.paint(this, rows)
    }
    finally {
      rows.dispose()
    }
  }

  private companion object {
    val CLEAR = Color(0, 0, 0, 0)
  }
}

/** Where the marks and the rows of [FilesTree] stand: all sizes are those of [FilesLook]. */
internal object FilesPainter : Control.Painter {
  override fun getRendererOffset(control: Control, depth: Int, leaf: Boolean): Int = if (depth < 0) -1 else JBUI.scale(rendererLeft(depth))

  override fun getControlOffset(control: Control, depth: Int, leaf: Boolean): Int = if (depth <= 0 || leaf) -1 else JBUI.scale(markLeft(depth))

  override fun paint(c: Component, g: Graphics, x: Int, y: Int, width: Int, height: Int, control: Control, depth: Int, leaf: Boolean, expanded: Boolean, selected: Boolean) {
    if (depth <= 0 || leaf) return
    control.paint(c, g, x + JBUI.scale(markLeft(depth)), y, JBUI.scale(FilesLook.MARK), height, expanded, selected)
  }
}

/** The mark that opens and closes a folder: a chevron of 12, in the faint ink of the board. */
internal object FilesMark : Control {
  private val ink = JBColor(J3Palette.faint.light, J3Palette.faint.dark)

  override fun getIcon(expanded: Boolean, selected: Boolean): Icon = com.intellij.util.ui.EmptyIcon.create(JBUI.scale(FilesLook.MARK))

  override fun getWidth(): Int = JBUI.scale(FilesLook.MARK)

  override fun getHeight(): Int = JBUI.scale(FilesLook.MARK)

  override fun paint(c: Component, g: Graphics, x: Int, y: Int, width: Int, height: Int, expanded: Boolean, selected: Boolean) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      g2.color = ink
      val size = JBUI.scale(FilesLook.MARK).toFloat()
      // The board's chevron: a path of a 24 box, drawn at 12 with a line of 1.9 there.
      val unit = size / 24f
      g2.stroke = BasicStroke(1.9f * unit, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
      val left = x + (width - size) / 2f
      val top = y + (height - size) / 2f
      val line = Path2D.Float()
      if (expanded) {
        line.moveTo(left + 6 * unit, top + 9 * unit); line.lineTo(left + 12 * unit, top + 15 * unit); line.lineTo(left + 18 * unit, top + 9 * unit)
      }
      else {
        line.moveTo(left + 9 * unit, top + 6 * unit); line.lineTo(left + 15 * unit, top + 12 * unit); line.lineTo(left + 9 * unit, top + 18 * unit)
      }
      g2.draw(line)
    }
    finally {
      g2.dispose()
    }
  }
}
