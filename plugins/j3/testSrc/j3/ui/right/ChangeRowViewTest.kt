package j3.ui.right

import com.intellij.ui.components.JBList
import com.intellij.ui.render.RenderingUtil
import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import java.awt.Point
import javax.swing.JList

class ChangeRowViewTest {
  private fun file(path: String, folder: String = "", name: String = path.substringAfterLast('/'), untracked: Boolean = false) =
    ChangeRow.File(FileChange(path, ChangeKind.ADDED, 3, 0, binary = false, committed = false, untracked = untracked), name, viewed = false, folder = folder)

  private val folderRow = ChangeRow.Folder("src", "src/j3", 2, open = true)

  private fun listOf(vararg rows: ChangeRow): JBList<ChangeRow> = JBList(rows.toList())

  /** The components of [view] that can be seen: each is visible, and so is each parent of it up to [view]. */
  private fun seen(view: Container): List<Component> = view.components.filter { it.isVisible }

  @Test
  fun `a folder row after a file row shows no letter and no words of the file, and a file row after it no chevron`() {
    val view = ChangeRowView { true }
    val list = listOf(file("src/a.kt"), folderRow)
    view.getListCellRendererComponent(list, file("src/a.kt"), 0, false, false)
    val withFile = seen(view).size
    view.getListCellRendererComponent(list, folderRow, 1, false, false)
    val onFolder = view.components.toList()
    assertEquals(3, onFolder.size, "chevron, name and tag only")
    assertTrue(onFolder.none { it.javaClass.simpleName == "ChangeFileText" }, "the words of the file are gone")
    assertTrue(view.components.none { it is javax.swing.JLabel && it.text in setOf("A", "M", "D", "R") })
    view.getListCellRendererComponent(list, file("src/a.kt"), 0, false, false)
    assertEquals(3, view.components.size)
    assertEquals(withFile, seen(view).size)
    assertTrue(view.components.none { it is com.intellij.ui.components.JBLabel && it.icon != null }, "no chevron on a file row")
  }

  @Test
  fun `the status word is the tooltip over the letter and not elsewhere, by the real place of the letter`() {
    val view = ChangeRowView { false }
    val list = listOf(file("a/b.kt"))
    view.getListCellRendererComponent(list, file("a/b.kt", folder = "a", untracked = true), 0, false, false)
    val left = view.insets.left
    fun tip(x: Int) = view.getToolTipText(java.awt.event.MouseEvent(view, 0, 0, 0, x, 5, 0, false))
    assertEquals("Added, untracked", tip(left + 1))
    assertNull(tip(left - 1))
    assertNull(tip(left + view.components.first { it is javax.swing.JLabel }.preferredSize.width + 1))
  }

  @Test
  fun `a file row in a list of groups says its full folder to a reader of the screen`() {
    val view = ChangeRowView { true }
    val row = file("src/j3/ui/Composer.kt", folder = "", name = "Composer.kt")
    view.getListCellRendererComponent(listOf(row), row, 0, false, false)
    val said = view.accessibleContext.accessibleName
    assertTrue("src/j3/ui" in said && "Composer.kt" in said && "Added" in said, said)
  }

  @Test
  fun `the list has one hover ground, painted by the row, and the ground of the plain row`() {
    val list = JBList<ChangeRow>()
    styleChangeList(list)
    assertTrue(RenderingUtil.isHoverPaintingDisabled(list))
    assertEquals(KitSwing.color(KitColor.SurfaceIsland), list.background)
  }

  @Test
  fun `the platform paints the plain ground of the list under a selected row, so only the rounded ground of the row shows`() {
    val list = JBList<ChangeRow>()
    styleChangeList(list)
    assertEquals(list.background, RenderingUtil.getSelectionBackground(list))
  }

  @Test
  fun `the pointer in the empty space under the last row hovers no row`() {
    val list: JList<ChangeRow> = listOf(file("a.kt"), file("b.kt"))
    list.setSize(300, 500)
    list.cellRenderer = ChangeRowView { false }
    val last = list.getCellBounds(1, 1)
    assertEquals(1, changeHoverIndex(list, Point(10, last.y + 1)))
    assertEquals(-1, changeHoverIndex(list, Point(10, last.y + last.height + 40)))
    assertNotNull(last)
  }

  @Test
  fun `the hovered row follows the pointer when the list moves under it, and is none without a pointer`() {
    val rows = listOf(0..9, 10..19)
    val hit = { point: Point -> rows.indexOfFirst { point.y in it }}
    assertEquals(1, changeHoverAfterMove(Point(5, 12), hit))
    assertEquals(0, changeHoverAfterMove(Point(5, 2), hit))
    assertEquals(-1, changeHoverAfterMove(null, hit))
    assertEquals(-1, changeHoverAfterMove(Point(5, 99), hit))
  }

  @Test
  fun `the row of a file can be dragged, and one of a deleted file or of a group cannot`() {
    fun row(kind: ChangeKind) = ChangeRow.File(FileChange("src/a b.kt", kind, 1, 0, binary = false, committed = false), "a b.kt", viewed = false)
    assertEquals(java.nio.file.Path.of("/work/shop/src/a b.kt"), changedFile("/work/shop", row(ChangeKind.MODIFIED)))
    assertNull(changedFile("/work/shop", row(ChangeKind.DELETED)))
    assertNull(changedFile("/work/shop", null))
  }
}
