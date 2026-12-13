package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.awt.Point
import javax.swing.JScrollPane
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

class TreeStepsTest {
  private fun tree(vararg paths: String, changes: List<FileChange> = emptyList(), ignored: List<String> = emptyList(), notes: Map<String, String> = emptyMap(), links: Map<String, String> = emptyMap()) =
    fileTree(paths.toList().sorted(), changes, ignored, notes, links)

  private fun added(path: String) = FileChange(path, ChangeKind.ADDED, 1, 0, binary = false, committed = false)

  /** A tree that steps are put into, with nothing of Swing. */
  private class Node(var row: FileNode, val below: MutableList<Node>) {
    fun whole(): FileNode = row.copy(children = below.map { it.whole() })
  }

  private fun node(from: FileNode): Node = Node(from.copy(children = emptyList()), from.children.mapTo(ArrayList(), ::node))

  private fun played(before: List<FileNode>, steps: List<TreeStep>): List<FileNode> {
    val top = node(FileNode("", "", true, before))
    fun at(place: List<Int>) = place.fold(top) { node, index -> node.below[index] }
    for (step in steps) when (step) {
      is TreeStep.Take -> repeat(step.count) { at(step.parent).below.removeAt(step.from) }
      is TreeStep.Put -> at(step.parent).below.addAll(step.at, step.nodes.map(::node))
      is TreeStep.Draw -> at(step.at).row = step.node.copy(children = emptyList())
    }
    return top.whole().children
  }

  @Test
  fun `one new file is one row put at its place, one that is gone is one row taken`() {
    val before = tree("src/a.kt", "src/b.kt", "src/d.kt", "src/e.kt", "README.md")
    val after = tree("src/a.kt", "src/b.kt", "src/c.kt", "src/d.kt", "src/e.kt", "README.md")
    val put = treeSteps(before, after)!!
    assertEquals(TreeSteps(listOf(TreeStep.Put(listOf(0), 2, listOf(FileNode("c.kt", "src/c.kt", false)))), 1), put)
    assertEquals(TreeSteps(listOf(TreeStep.Take(listOf(0), 2, 1)), 1), treeSteps(after, before))
  }

  @Test
  fun `equal lists give no step`() {
    assertEquals(TreeSteps(emptyList(), 0), treeSteps(tree("src/a.kt", "b"), tree("src/a.kt", "b")))
    assertEquals(TreeSteps(emptyList(), 0), treeSteps(emptyList(), emptyList()))
  }

  @Test
  fun `a colour, a link, a note and an ignored folder that has files now are drawn, and what is below stays`() {
    val before = tree("src/a.kt", "src/b.kt")
    assertEquals(listOf(TreeStep.Draw(listOf(0, 1), FileNode("b.kt", "src/b.kt", false, status = FileStatus.ADDED))), treeSteps(before, tree("src/a.kt", "src/b.kt", changes = listOf(added("src/b.kt"))))!!.steps)
    assertEquals(listOf(TreeStep.Draw(listOf(0, 1), FileNode("b.kt", "src/b.kt", false, link = "../x"))), treeSteps(before, tree("src/a.kt", "src/b.kt", links = mapOf("src/b.kt" to "../x")))!!.steps)
    val noted = treeSteps(tree("api/a.kt", notes = mapOf("api" to "main")), tree("api/a.kt", notes = mapOf("api" to "fix")))!!
    assertEquals(listOf(listOf(0)), noted.steps.map { (it as TreeStep.Draw).at })
    val opened = treeSteps(tree("a.txt", ignored = listOf("build/")), tree("a.txt", "build/x"))!!
    assertEquals(2, opened.steps.size)
    assertTrue(opened.steps[0] is TreeStep.Put || opened.steps[0] is TreeStep.Draw)
  }

  @Test
  fun `a file and a folder of one name change places`() {
    val before = tree("a", "z")
    val after = tree("a/b", "z")
    val steps = treeSteps(before, after)!!
    assertEquals(after, played(before, steps.steps))
    assertEquals(3, steps.rows)
  }

  @Test
  fun `another order of the rows that stay gives no steps`() {
    val one = listOf(FileNode("a", "a", false), FileNode("b", "b", false))
    assertNull(treeSteps(one, one.reversed()))
  }

  @Test
  fun `the steps make the new tree, for 200 pairs of random lists`() {
    val random = java.util.Random(40)
    val names = listOf("a", "b", "c", "d")
    fun paths(): List<String> = List(random.nextInt(25)) { List(1 + random.nextInt(4)) { names[random.nextInt(names.size)] }.joinToString("/") }.distinct()
    fun list(): List<FileNode> {
      val paths = paths()
      return fileTree(paths, paths.filter { random.nextInt(5) == 0 }.map(::added), links = paths.filter { random.nextInt(9) == 0 }.associateWith { "x" })
    }
    repeat(200) {
      val before = list()
      val after = list()
      val steps = treeSteps(before, after)
      assertNotNull(steps)
      assertEquals(after, played(before, steps!!.steps))
    }
  }

  @Test
  fun `a chain of folders that was split or joined stays open`() {
    fun open(vararg paths: String) = paths.mapTo(HashSet()) { RowKey("r", it, true) }
    val chain = tree("a/b/c/one.txt", "a/b/c/two.txt")
    val split = tree("a/b/c/one.txt", "a/b/c/two.txt", "a/b/x.txt")
    assertEquals(open("a/b", "a/b/c"), openAfter(open("a/b/c"), split, "r"))
    assertEquals(open("a/b/c"), openAfter(open("a/b", "a/b/c"), chain, "r"))
    assertEquals(emptySet<RowKey>(), openAfter(open("a/b"), chain, "r"))
    assertEquals(emptySet<RowKey>(), openAfter(open("a/b/c"), split, "another"))
  }

  @Test
  fun `#36 - a folder that j3 renamed is open under its new path, with what was open below it`() {
    fun open(vararg paths: String) = paths.mapTo(HashSet()) { RowKey("r", it, true) }
    val was = open("docs", "docs/old", "docs/old/deep", "docs/older", "src") + RowKey("r", "docs/old/a.md", false) + RowKey("other", "docs/old", true)
    assertEquals(
      was + open("docs/new", "docs/new/deep"),
      openAfterRename(was, "r", "docs/old", "docs/new"),
    )
    // A folder that was closed stays closed.
    assertEquals(open("src"), openAfterRename(open("src"), "r", "docs/old", "docs/new"))
  }

  @Test
  fun `#36 - a renamed folder that was open is open again in the tree`() {
    val shown = Shown(tree("docs/old/a.md", "docs/c.md", "src/b.kt"))
    shown.open("docs")
    shown.open("docs/old")
    val after = tree("docs/new/a.md", "docs/c.md", "src/b.kt")
    shown.hand.apply(shown.top, treeSteps(shown.rows, after)!!.steps, { Row(RowKey("r", it.path, it.folder)) }) {
      openAfter(openAfterRename(it, "r", "docs/old", "docs/new"), after, "r") + RowKey("r", RowKey.TOP, true)
    }
    assertEquals(listOf("/", "docs", "docs/new", "docs/new/a.md", "docs/c.md", "src"), shown.shown())
  }

  @Test
  fun `Codex on #36 - what was open of a renamed folder is held from the rename, also through a list that has neither folder`() {
    fun open(vararg paths: String) = paths.mapTo(HashSet()) { RowKey("r", it, true) }
    assertEquals(open("docs/new", "docs/new/deep"), movedOpen(open("docs", "docs/old", "docs/old/deep", "src"), "r", "docs/old", "docs/new"))
    val shown = Shown(tree("docs/old/a.md", "docs/c.md", "src/b.kt"))
    shown.open("docs")
    shown.open("docs/old")
    val held = movedOpen(shown.hand.place().open, "r", "docs/old", "docs/new")
    // A list read while the rename ran: the old files are gone, the new ones not yet there.
    shown.change(tree("docs/c.md", "src/b.kt"))
    val after = tree("docs/new/a.md", "docs/c.md", "src/b.kt")
    shown.hand.apply(shown.top, treeSteps(shown.rows, after)!!.steps, { Row(RowKey("r", it.path, it.folder)) }) {
      openAfter(it + held, after, "r") + RowKey("r", RowKey.TOP, true)
    }
    assertEquals(listOf("/", "docs", "docs/new", "docs/new/a.md", "docs/c.md", "src"), shown.shown())
  }

  @Test
  fun `in a short list a folder that comes is open, and one that the user closed stays closed`() {
    fun key(path: String) = RowKey("r", path, true)
    val before = tree("a/x.kt", "b/x.kt", "b/y.kt")
    val after = tree("a/x.kt", "b/x.kt", "c/x.kt")
    assertEquals(setOf(key("a"), key("c")), openInShortList(setOf(key("a")), folderKeys(before, "r"), after, "r"))
    assertEquals(setOf(key("a"), key("b")), openInShortList(emptySet(), emptySet(), before, "r"))
  }

  @Test
  fun `the row of the one folder stays closed when the user closed it, and is open when it had nothing to show`() {
    val top = RowKey("r", RowKey.TOP, true)
    assertEquals(setOf(top), topsOpen(setOf(top, RowKey("r", "a", true)), listOf("r"), had = true))
    assertEquals(emptySet<RowKey>(), topsOpen(emptySet(), listOf("r"), had = true))
    assertEquals(setOf(top), topsOpen(emptySet(), listOf("r"), had = false))
    // Of several, a project is closed until it is opened.
    assertEquals(emptySet<RowKey>(), topsOpen(emptySet(), listOf("r", "s"), had = false))
    assertEquals(setOf(top), topsOpen(setOf(top, RowKey("r", "a", true)), listOf("r", "s"), had = false))
  }

  // With a tree of Swing.

  private class Row(override val key: RowKey) : TreeRow

  private class Shown(var rows: List<FileNode>, height: Int = 120) {
    val top = DefaultMutableTreeNode(Row(RowKey("r", RowKey.TOP, true)))
    val model = DefaultTreeModel(top)
    val tree = JTree(model).apply { rowHeight = 20; isLargeModel = true; toggleClickCount = 0 }
    val pane = JScrollPane(tree)
    val hand = TreeHand(tree, model)
    val heard = ArrayList<String?>()
    private fun row(node: FileNode): TreeRow = Row(RowKey("r", node.path, node.folder))

    init {
      for (node in rows) top.add(hand.nodeOf(node, ::row))
      model.reload()
      pane.size = Dimension(200, height)
      pane.doLayout()
      pane.viewport.doLayout()
      tree.addTreeSelectionListener { heard += tree.lastSelectedPathComponent?.let { ((it as DefaultMutableTreeNode).userObject as Row).key.path } }
    }

    fun path(of: String, folder: Boolean) = TreePath(hand.find(RowKey("r", of, folder))!!.path)
    fun open(of: String) = tree.expandPath(path(of, true))
    fun shown(): List<String> = (0 until tree.rowCount).map { key(it).path }
    fun key(row: Int) = ((tree.getPathForRow(row).lastPathComponent as DefaultMutableTreeNode).userObject as Row).key
    fun screenY(of: String) = tree.getRowBounds(shown().indexOf(of)).y - pane.viewport.viewPosition.y
    fun scroll(y: Int) { pane.viewport.viewPosition = Point(0, y) }
    fun picked(): String? = tree.lastSelectedPathComponent?.let { ((it as DefaultMutableTreeNode).userObject as Row).key.path }

    fun change(to: List<FileNode>) {
      hand.apply(top, treeSteps(rows, to)!!.steps, ::row) { openAfter(it, to, "r") + RowKey("r", RowKey.TOP, true) }
      rows = to
    }

    fun rebuild(to: List<FileNode>) {
      val place = hand.place()
      hand.rebuild(place, openAfter(place.open, to, "r") + RowKey("r", RowKey.TOP, true)) {
        top.removeAllChildren()
        for (node in to) top.add(hand.nodeOf(node, ::row))
      }
      rows = to
    }
  }

  private fun numbered(folder: String, count: Int) = List(count) { "$folder/f%04d.txt".format(it) }

  @Test
  fun `a file above the screen moves nothing on it`() {
    val before = numbered("a", 5) + numbered("b", 40) + numbered("c", 3)
    val shown = Shown(tree(*before.toTypedArray()))
    shown.open("a")
    shown.open("b")
    shown.tree.selectionPath = shown.path("b/f0020.txt", false)
    shown.scroll(shown.tree.getRowBounds(shown.shown().indexOf("b/f0018.txt")).y + 7)
    shown.heard.clear()
    assertEquals(-7, shown.screenY("b/f0018.txt"))
    shown.change(tree(*(before + "a/aa.txt" + "b/a-new.txt").toTypedArray()))
    assertEquals(-7, shown.screenY("b/f0018.txt"))
    assertEquals("b/f0020.txt", shown.picked())
    assertTrue("a/aa.txt" in shown.shown() && "b/a-new.txt" in shown.shown())
    // c was closed and is.
    assertFalse("c/f0000.txt" in shown.shown())
    assertEquals(emptyList<String?>(), shown.heard)
    // And when they go again.
    shown.change(tree(*before.toTypedArray()))
    assertEquals(-7, shown.screenY("b/f0018.txt"))
    assertEquals("b/f0020.txt", shown.picked())
  }

  @Test
  fun `the neighbour of the picked file goes, then the picked file itself`() {
    val before = numbered("a", 6)
    val shown = Shown(tree(*before.toTypedArray()))
    shown.open("a")
    shown.tree.selectionPath = shown.path("a/f0003.txt", false)
    shown.heard.clear()
    shown.change(tree(*(before - "a/f0002.txt" - "a/f0004.txt").toTypedArray()))
    assertEquals("a/f0003.txt", shown.picked())
    assertEquals(emptyList<String?>(), shown.heard)
    shown.change(tree("a/f0000.txt", "a/f0001.txt"))
    // Nothing takes its place.
    assertNull(shown.picked())
    assertTrue(shown.heard.all { it == null })
    assertEquals(listOf("/", "a", "a/f0000.txt", "a/f0001.txt"), shown.shown())
  }

  @Test
  fun `the first row on screen goes, and the next one stays where it is`() {
    val before = numbered("a", 40)
    val shown = Shown(tree(*before.toTypedArray()))
    shown.open("a")
    shown.scroll(shown.tree.getRowBounds(shown.shown().indexOf("a/f0010.txt")).y + 5)
    val y = shown.screenY("a/f0011.txt")
    shown.change(tree(*(before - "a/f0010.txt" - "a/f0002.txt").toTypedArray()))
    assertEquals(y, shown.screenY("a/f0011.txt"))
  }

  @Test
  fun `a chain that splits keeps the picked file below it, and one that joins too`() {
    val shown = Shown(tree("a/b/c/one.txt", "a/b/c/two.txt", "z.txt"))
    shown.open("a/b/c")
    shown.tree.selectionPath = shown.path("a/b/c/two.txt", false)
    shown.change(tree("a/b/c/one.txt", "a/b/c/two.txt", "a/b/x.txt", "z.txt"))
    assertEquals(listOf("/", "a/b", "a/b/c", "a/b/c/one.txt", "a/b/c/two.txt", "a/b/x.txt", "z.txt"), shown.shown())
    assertEquals("a/b/c/two.txt", shown.picked())
    shown.change(tree("a/b/c/one.txt", "a/b/c/two.txt", "z.txt"))
    assertEquals(listOf("/", "a/b/c", "a/b/c/one.txt", "a/b/c/two.txt", "z.txt"), shown.shown())
    assertEquals("a/b/c/two.txt", shown.picked())
  }

  @Test
  fun `the first files of an empty folder are shown`() {
    val shown = Shown(emptyList())
    shown.change(tree("a.txt", "src/b.txt"))
    assertEquals(listOf("/", "src", "a.txt"), shown.shown())
  }

  @Test
  fun `a tree that is built anew keeps what is open, what is picked and the pixel of the first row`() {
    val before = numbered("a", 5) + numbered("b", 3_000)
    val shown = Shown(tree(*before.toTypedArray()))
    shown.open("b")
    shown.tree.selectionPath = shown.path("b/f1500.txt", false)
    shown.scroll(shown.tree.getRowBounds(shown.shown().indexOf("b/f1498.txt")).y + 11)
    shown.rebuild(tree(*(before + numbered("a/new", 3_000)).toTypedArray()))
    assertEquals(-11, shown.screenY("b/f1498.txt"))
    assertEquals("b/f1500.txt", shown.picked())
    assertFalse("a/f0000.txt" in shown.shown())
  }
}
