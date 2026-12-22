package j3.ui.right

import com.intellij.ui.JBColor
import j3.ui.TEXT_CONTRAST
import j3.ui.contrast
import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import javax.swing.SwingUtilities
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Part 40, Task 9: the rows of Files, as the board draws them. */
class FilesRowsTest {
  @Test
  fun `a rename warning wraps within the remaining tree width`() = SwingUtilities.invokeAndWait {
    val tree = javax.swing.JPanel().apply { setSize(240, 400) }
    val root = FilesRoot("k", "t1", "shop", "shop", "/work/shop")
    val target = FileTarget(root, "src/feed.go", RowKind.FILE, ignored = false)
    val rename = RenameField(tree, target, setOf("taken.go"), false, {}, {})
    rename.open(java.awt.Rectangle(120, 30, 120, 24))
    tree.components.filterIsInstance<javax.swing.JTextField>().single().text = "taken.go"
    val warning = rename.said
    assertEquals(RENAME_TAKEN, warning.text)
    assertTrue(warning.x + warning.width <= tree.width)
    val line = warning.getFontMetrics(warning.font).height
    assertTrue(warning.height >= 2 * line + warning.insets.top + warning.insets.bottom)
    tree.setSize(800, 400)
    rename.place(java.awt.Rectangle(0, 30, 240, 24))
    assertTrue(warning.height < 2 * line + warning.insets.top + warning.insets.bottom)
    rename.remove()
  }

  @Test
  fun `refreshing the tree follows the kit and keeps the selected row`() = SwingUtilities.invokeAndWait {
    val originalDark = !JBColor.isBright()
    try {
      val root = DefaultMutableTreeNode("j3").apply { add(DefaultMutableTreeNode("README.md")) }
      val tree = FilesTree(DefaultTreeModel(root)).apply {
        isRootVisible = true
        showsRootHandles = true
        isLargeModel = true
      }
      tree.expandRow(0)
      tree.setSelectionRow(1)
      assertEquals(FilesGround.PICKED, tree.groundOf(1))
      for (dark in listOf(false, true, false)) {
        JBColor.setDark(dark)
        SwingUtilities.updateComponentTreeUI(tree)
        val type = KitSwingType()
        assertEquals(KitSwing.space(type.sizes.row1), tree.rowHeight)
        assertEquals(type.body, tree.font)
        assertEquals(KitColor.SurfaceIsland.of(dark), tree.background.rgb and 0xFFFFFF)
        assertEquals(FilesGround.PICKED, tree.groundOf(1))
      }
    }
    finally {
      JBColor.setDark(originalDark)
    }
  }

  @Test
  fun `the folder that takes a drop has the ring, and a tree that changes has none`() = SwingUtilities.invokeAndWait {
    val originalDark = !JBColor.isBright()
    try {
      for (dark in listOf(false, true)) {
        JBColor.setDark(dark)
        val docs = DefaultMutableTreeNode("docs").apply { add(DefaultMutableTreeNode("plan.md")); add(DefaultMutableTreeNode("release.md")) }
        val root = DefaultMutableTreeNode("shop").apply { add(docs); add(DefaultMutableTreeNode("src").apply { add(DefaultMutableTreeNode("feed.go")) }); add(DefaultMutableTreeNode("README.md")) }
        val model = DefaultTreeModel(root)
        val tree = FilesTree(model).apply {
          isRootVisible = true
          showsRootHandles = true
          isLargeModel = true
          cellRenderer = object : javax.swing.tree.DefaultTreeCellRenderer() {
            override fun getTreeCellRendererComponent(tree: javax.swing.JTree, value: Any?, sel: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean): java.awt.Component {
              super.getTreeCellRendererComponent(tree, value, false, expanded, leaf, row, false)
              backgroundNonSelectionColor = null
              font = tree.font
              foreground = KitSwing.color(KitColor.Ink)
              icon = if (leaf) j3.ui.files.FilePictures.of(value.toString()) else j3.ui.files.FilePictures.folder
              return this
            }
          }
          setSize(320, 170)
        }
        SwingUtilities.updateComponentTreeUI(tree)
        tree.expandRow(0)
        tree.expandRow(1)
        tree.setSelectionRow(5)
        fun shot(name: String): java.awt.image.BufferedImage {
          val image = java.awt.image.BufferedImage(tree.width, tree.height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
          image.createGraphics().let { tree.paint(it); it.dispose() }
          if (System.getenv("J3_DROPS_SHOTS") == "1") {
            val folder = java.nio.file.Files.createDirectories(java.nio.file.Path.of(System.getenv("TEST_UNDECLARED_OUTPUTS_DIR")).resolve("drops"))
            javax.imageio.ImageIO.write(image, "png", folder.resolve("$name-${if (dark) "dark" else "light"}.png").toFile())
          }
          return image
        }
        val at = tree.getRowBounds(1)
        fun ringed(image: java.awt.image.BufferedImage) = (image.getRGB(tree.width / 2, at.y) and 0xFFFFFF) == KitColor.FocusRing.of(dark)
        assertFalse(ringed(shot("files-rest")))
        tree.dropRow = 1
        assertTrue(ringed(shot("files-folder")))
        model.insertNodeInto(DefaultMutableTreeNode("new.md"), docs, 0)
        assertEquals(-1, tree.dropRow)
        assertFalse(ringed(shot("files-after")))
      }
    }
    finally {
      JBColor.setDark(originalDark)
    }
  }

  @Test
  fun `a file of tests is told by its folders and by its name, for endings of code only`() {
    for (path in listOf("test/a.kt", "tests/b.py", "__tests__/c.js", "plugins/j3/testSrc/j3/D.kt", "src/test/java/A.java", "x/test/deep/e.go")) assertTrue(isTestFile(path), path)
    for (path in listOf("test_a.py", "a_test.go", "a.spec.ts", "a.test.tsx", "ATests.swift", "FeedTest.kt", "internal/pricing/book_test.go")) assertTrue(isTestFile(path), path)
    // An ending that is no code, a name that only holds the word, and a picture in a folder of tests.
    for (path in listOf("src/test/data.json", "contest.go", "latest/a.kt", "Attest.kt", "test.md", "tests.txt", "tests/shot.png", "testing/a.kt", "a.kt", "")) {
      assertFalse(isTestFile(path), path)
    }
  }

  @Test
  fun `selection wins over hover and test files keep their spoken description without a tinted band`() {
    assertEquals(FilesGround.NONE, filesGround(under = false, picked = false))
    assertEquals(FilesGround.HOVER, filesGround(under = true, picked = false))
    assertEquals(FilesGround.PICKED, filesGround(under = true, picked = true))
    assertEquals(FilesGround.PICKED, filesGround(under = false, picked = true))
    assertEquals("FileTest.kt, test file", rowSaid(FileNode("FileTest.kt", "FileTest.kt", folder = false)))
  }

  @Test
  fun `each name has text contrast on its actual ground in both themes`() {
    for (ground in FilesGround.entries) for (status in listOf(null) + FileStatus.entries) {
      val ink = nameInk(status, ground)
      for (dark in listOf(false, true)) {
        val ratio = contrast(ink.of(dark), ground.token.of(dark))
        assertTrue(ratio >= TEXT_CONTRAST, "$status on $ground, dark=$dark: $ratio")
      }
    }
    assertEquals(KitColor.Success, nameInk(FileStatus.ADDED, FilesGround.NONE))
    assertEquals(KitColor.Link, nameInk(FileStatus.MODIFIED, FilesGround.HOVER))
    assertEquals(KitColor.InkSubtle, nameInk(FileStatus.IGNORED, FilesGround.NONE))
    assertEquals(KitColor.InkOnSelectionMuted, nameInk(FileStatus.IGNORED, FilesGround.PICKED))
  }

  @Test
  fun `the pointer and a screen reader hear the status, the link and a test`() {
    assertEquals("added", rowTip(FileStatus.ADDED, null))
    assertEquals("modified", rowTip(FileStatus.MODIFIED, null))
    assertEquals("ignored", rowTip(FileStatus.IGNORED, null))
    assertNull(rowTip(null, null))
    assertEquals(linkTip("../x"), rowTip(null, "../x"))
    assertEquals("modified. " + linkTip("../x"), rowTip(FileStatus.MODIFIED, "../x"))
    assertEquals("feed.go, modified", rowSaid(FileNode("feed.go", "internal/pricing/feed.go", folder = false, status = FileStatus.MODIFIED)))
    assertEquals("book_test.go, added, test file", rowSaid(FileNode("book_test.go", "internal/pricing/book_test.go", folder = false, status = FileStatus.ADDED)))
    assertEquals("docs", rowSaid(FileNode("docs", "docs", folder = true)))
    assertEquals("tests", rowSaid(FileNode("tests", "tests", folder = true)))
  }

  @Test
  fun `the name of a row starts at 44, 60 and 76 from the left of its ground`() {
    assertEquals(listOf(44, 60, 76), (0..2).map { nameLeft(it) })
    // The platform's depth of a row is one more than the board's: the project's own row has the depth 1 there.
    for (depth in 0..4) {
      assertEquals(FilesLook.SIDE + nameLeft(depth), rendererLeft(depth + 1) + FilesLook.PICTURE + FilesLook.GAP)
      assertEquals(FilesLook.SIDE + FilesLook.PAD + depth * FilesLook.STEP, markLeft(depth + 1))
    }
    assertEquals(FilesLook.MARK + FilesLook.GAP, FilesLook.HANDLE)
  }

  @Test
  fun `a name that is only Test or Tests before its ending is a file of tests too`() {
    assertTrue(isTestFile("Test.kt"))
    assertTrue(isTestFile("src/Tests.swift"))
  }

  @Test
  fun `only the mark of a folder is the platform's to open and close it, not the gap after it nor above and below it`() {
    // The picture of the row starts at 46; the mark stands from 28 to 40, and 14 high in the middle of a row of 24.
    val left = 46
    assertTrue(onFolderMark(x = 28, y = 12, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertTrue(onFolderMark(x = 39, y = 5, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertFalse(onFolderMark(x = 41, y = 12, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertFalse(onFolderMark(x = 27, y = 12, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertFalse(onFolderMark(x = 30, y = 2, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertFalse(onFolderMark(x = 30, y = 22, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertTrue(onFolderMark(x = 30, y = 112, labelLeft = left, rowTop = 100, rowHeight = 24))
  }
}
