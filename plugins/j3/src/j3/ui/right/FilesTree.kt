package j3.ui.right

import com.intellij.ui.ClientProperty
import com.intellij.ui.hover.TreeHoverListener
import com.intellij.ui.render.RenderingUtil
import com.intellij.ui.tree.ui.Control
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.tree.TreeUtil
import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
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
import javax.swing.tree.TreeModel
import javax.swing.tree.TreePath

/**
 * The tree of Files as the board draws it. It paints the grounds of the rows on screen itself, over the width of
 * the screen less [FilesLook.SIDE] at each side, then lets the platform draw the marks and the rows. The platform's
 * own grounds are off: its picked ground stops short of the edge, and its others have no margin. Made and used on the UI thread.
 */
internal class FilesTree(model: TreeModel) : Tree(model) {
  override fun updateUI() {
    super.updateUI()
    val type = KitSwingType()
    rowHeight = KitSwing.space(type.sizes.row1)
    font = type.body
    background = KitSwing.color(FilesGround.NONE.token)
  }

  /** The row under the pointer; -1 for none. */
  var hovered = -1
    private set

  /** The row of the folder that takes what is dragged over the tree: it has the ring. -1 for none. */
  var dropRow = -1
    set(row) {
      if (field == row) return
      TreeUtil.repaintRow(this, field)
      field = row
      TreeUtil.repaintRow(this, row)
    }

  private val picked = KitSwing.color(FilesGround.PICKED.token)
  private val hover = KitSwing.color(FilesGround.HOVER.token)
  private val ring = KitSwing.color(KitColor.FocusRing)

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
    dropRow = -1
    if (hovered < 0) return
    TreeUtil.repaintRow(this, hovered)
    hovered = -1
  }

  /** The ground of [row] as the board draws it. */
  fun groundOf(row: Int): FilesGround = filesGround(row == hovered, isRowSelected(row))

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
    paintDrop(g)
  }

  /** The kit's focus ring round the ground of [dropRow]. */
  private fun paintDrop(g: Graphics) {
    val bounds = getRowBounds(dropRow) ?: return
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      // The line stands where it is given, not moved to the next pixel.
      g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      g2.color = ring
      val line = JBUI.scale(j3.ui.kit.FOCUS_RING).toFloat()
      g2.stroke = java.awt.BasicStroke(line)
      val left = visibleRect.x + JBUI.scale(FilesLook.SIDE)
      val wide = visibleRect.width - 2 * JBUI.scale(FilesLook.SIDE)
      val arc = JBUI.scale(FilesLook.CORNER * 2).toFloat()
      g2.draw(RoundRectangle2D.Float(left + line / 2, bounds.y + line / 2, wide - line, bounds.height - line, arc, arc))
    }
    finally {
      g2.dispose()
    }
  }

  private companion object {
    val CLEAR = KitSwing.argb(0)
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
  private val ink = KitSwing.color(KitColor.InkMuted)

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
