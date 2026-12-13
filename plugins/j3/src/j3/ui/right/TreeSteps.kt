package j3.ui.right

import java.awt.Point
import javax.swing.JTree
import javax.swing.JViewport
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

/** A row of the tree, whatever is drawn of it: the folder that is shown ([root]), the path in it, and whether it is a folder. The row of [root] itself has the path [TOP]. */
data class RowKey(val root: String, val path: String, val folder: Boolean) {
  companion object {
    /** No path below a folder is written so. */
    const val TOP = "/"
  }
}

/** What stands in a node of the tree. */
interface TreeRow {
  val key: RowKey
}

/**
 * One change of the tree. A place is written as the index on each level from the top down. The levels above are
 * already as they are to be when a step is made: the steps are made in their order.
 */
sealed interface TreeStep {
  /** The [count] rows from [from] on go out of the folder at [parent], with all below them. */
  data class Take(val parent: List<Int>, val from: Int, val count: Int) : TreeStep

  /** [nodes] come into the folder at [parent], the first one at [at]. */
  data class Put(val parent: List<Int>, val at: Int, val nodes: List<FileNode>) : TreeStep

  /** The row at [at] is [node] now. What is below it stays. */
  data class Draw(val at: List<Int>, val node: FileNode) : TreeStep
}

/** The steps from one tree to another, and how many rows they touch. */
data class TreeSteps(val steps: List<TreeStep>, val rows: Int)

private fun sizeOf(node: FileNode): Int = 1 + node.children.sumOf(::sizeOf)

/**
 * The steps from [before] to [after], and how many rows they touch. A row is the same one when its path and its kind
 * are. Null when the order of the rows that stay is another: the tree is built anew then.
 */
fun treeSteps(before: List<FileNode>, after: List<FileNode>): TreeSteps? {
  val steps = ArrayList<TreeStep>()
  var rows = 0
  fun keyOf(node: FileNode) = node.path to node.folder

  /** False when the order is another. */
  fun level(at: List<Int>, before: List<FileNode>, after: List<FileNode>): Boolean {
    if (before == after) return true
    val had = before.associateBy(::keyOf)
    val has = after.mapTo(HashSet(), ::keyOf)
    // Two rows of one key cannot be told apart.
    if (had.size != before.size || has.size != after.size) return false
    if (before.map(::keyOf).filter { it in has } != after.map(::keyOf).filter { it in had }) return false
    // Out from the end, so that an index holds until its step.
    var end = before.size
    while (end > 0) {
      if (keyOf(before[end - 1]) in has) { end--; continue }
      var from = end - 1
      while (from > 0 && keyOf(before[from - 1]) !in has) from--
      steps += TreeStep.Take(at, from, end - from)
      for (index in from until end) rows += sizeOf(before[index])
      end = from
    }
    // In from the start, for the same reason.
    var index = 0
    while (index < after.size) {
      if (keyOf(after[index]) in had) { index++; continue }
      var to = index + 1
      while (to < after.size && keyOf(after[to]) !in had) to++
      val nodes = after.subList(index, to).toList()
      steps += TreeStep.Put(at, index, nodes)
      rows += nodes.sumOf(::sizeOf)
      index = to
    }
    for ((place, node) in after.withIndex()) {
      val was = had[keyOf(node)] ?: continue
      if (was.copy(children = emptyList()) != node.copy(children = emptyList())) {
        steps += TreeStep.Draw(at + place, node)
        rows++
      }
      if (!level(at + place, was.children, node.children)) return false
    }
    return true
  }
  return if (level(emptyList(), before, after)) TreeSteps(steps, rows) else null
}

/**
 * Where the user is in the tree: what is open, what is picked, and the first row on screen with the pixels of it that
 * are hidden. [folders] are the folders that the tree had, open or closed: it is there for a place that is kept.
 */
data class TreePlace(val open: Set<RowKey>, val picked: RowKey?, val top: RowKey?, val hidden: Int, val folders: Set<RowKey> = emptySet())

/**
 * The keys of the folders among [after], rows of [root], that are open when [open] were: a folder that was open, and
 * one that has such a folder below it. So a chain of folders that was split or joined stays open.
 */
fun openAfter(open: Set<RowKey>, after: List<FileNode>, root: String): Set<RowKey> {
  val paths = withFoldersAbove(open.filter { it.root == root && it.path != RowKey.TOP }.mapTo(HashSet()) { it.path })
  val found = HashSet<RowKey>()
  // The repository at the top of a short list has the empty path.
  val top = RowKey(root, "", true)
  fun look(nodes: List<FileNode>) {
    for (node in nodes) {
      if (!node.folder) continue
      if (node.path in paths || (node.path.isEmpty() && top in open)) found += RowKey(root, node.path, true)
      look(node.children)
    }
  }
  look(after)
  return found
}

/**
 * [open] with the folder [from] of [root] that j3 renamed to [to] open under its new path when it was open, and so
 * each folder below it that was open. What was open stays: a key of a path that is gone opens nothing.
 */
fun openAfterRename(open: Set<RowKey>, root: String, from: String, to: String): Set<RowKey> =
  movedOpen(open, root, from, to).let { moved -> if (moved.isEmpty()) open else open + moved }

/** The folders among [open] at [from] of [root] and below it, under the new path [to]: what is open after a rename. */
fun movedOpen(open: Set<RowKey>, root: String, from: String, to: String): Set<RowKey> = open.mapNotNullTo(HashSet()) { key ->
  if (key.root != root || !key.folder) null
  else if (key.path == from) key.copy(path = to)
  else if (key.path.startsWith("$from/")) key.copy(path = to + key.path.substring(from.length))
  else null
}

/** The keys of every folder among [nodes], rows of [root]. */
fun folderKeys(nodes: List<FileNode>, root: String): Set<RowKey> {
  val found = HashSet<RowKey>()
  fun look(nodes: List<FileNode>) {
    for (node in nodes) if (node.folder) { found += RowKey(root, node.path, true); look(node.children) }
  }
  look(nodes)
  return found
}

/** The folders that are open in a short list, as Changed is: each of them, until the user closed it. A folder that is not among [before], the folders that the list had, is open. */
fun openInShortList(open: Set<RowKey>, before: Set<RowKey>, after: List<FileNode>, root: String): Set<RowKey> =
  openAfter(open, after, root) + (folderKeys(after, root) - before)

/** The rows of the shown folders at [places] themselves that are open when [open] were. [had] says that the tree had rows below the one folder. */
fun topsOpen(open: Set<RowKey>, places: List<String>, had: Boolean): Set<RowKey> =
  if (places.size == 1 && !had) setOf(RowKey(places[0], RowKey.TOP, true)) else open.filterTo(HashSet()) { it.path == RowKey.TOP }

/**
 * Puts changes into a tree whose nodes hold [TreeRow]s, and keeps the place of the user: the open folders, the picked
 * row, and the first row on screen at its very pixel. A selection that it makes is told to the listeners of the tree
 * as any other: the caller knows that it is not the user's. Used on the UI thread.
 */
internal class TreeHand(private val tree: JTree, private val model: DefaultTreeModel) {
  private val viewport: JViewport? get() = tree.parent as? JViewport

  private fun rowAt(row: Int): TreeRow? = ((tree.getPathForRow(row)?.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? TreeRow)

  /** The rows on screen, the first one first, each with how far above it the view begins. */
  private fun onScreen(): List<Pair<RowKey, Int>> {
    val view = viewport?.viewRect ?: return emptyList()
    if (view.height <= 0 || tree.rowCount == 0) return emptyList()
    val found = ArrayList<Pair<RowKey, Int>>()
    var row = tree.getClosestRowForLocation(0, view.y)
    while (row in 0 until tree.rowCount) {
      val bounds = tree.getRowBounds(row) ?: break
      if (bounds.y >= view.y + view.height) break
      rowAt(row)?.let { found += it.key to view.y - bounds.y }
      row++
    }
    return found
  }

  fun place(): TreePlace {
    val open = HashSet<RowKey>()
    for (row in 0 until tree.rowCount) if (tree.isExpanded(row)) rowAt(row)?.let { open += it.key }
    val top = onScreen().firstOrNull()
    return TreePlace(open, ((tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? TreeRow)?.key, top?.first, top?.second ?: 0)
  }

  /** Makes a node of [node] with all below it, each with the row that [row] makes. */
  fun nodeOf(node: FileNode, row: (FileNode) -> TreeRow): DefaultMutableTreeNode =
    DefaultMutableTreeNode(row(node)).also { made -> for (child in node.children) made.add(nodeOf(child, row)) }

  /**
   * Makes [steps] below [top], whose rows come from [row]. [open] are the folders that are open afterwards beside those
   * that are: given what was open, the ones that a step made anew.
   */
  fun apply(top: DefaultMutableTreeNode, steps: List<TreeStep>, row: (FileNode) -> TreeRow, open: (Set<RowKey>) -> Set<RowKey>) {
    if (steps.isEmpty()) return
    val place = place()
    val screen = onScreen()
    fun at(place: List<Int>): DefaultMutableTreeNode = place.fold(top) { node, index -> node.getChildAt(index) as DefaultMutableTreeNode }
    val made = ArrayList<DefaultMutableTreeNode>()
    for (step in steps) when (step) {
      is TreeStep.Take -> {
        val parent = at(step.parent)
        val indexes = IntArray(step.count) { step.from + it }
        val gone = Array<Any>(step.count) { parent.getChildAt(step.from + it) }
        repeat(step.count) { parent.remove(step.from) }
        // Told after the rows are out, with the places they had: the model's contract.
        model.nodesWereRemoved(parent, indexes, gone)
      }
      is TreeStep.Put -> {
        val parent = at(step.parent)
        for ((index, node) in step.nodes.withIndex()) parent.insert(nodeOf(node, row).also { made += it }, step.at + index)
        model.nodesWereInserted(parent, IntArray(step.nodes.size) { step.at + it })
        // A folder that had no row in it could not be open.
        made += parent
      }
      is TreeStep.Draw -> {
        val node = at(step.at)
        node.userObject = row(step.node)
        (node.parent as? DefaultMutableTreeNode)?.let { model.nodesChanged(it, intArrayOf(it.getIndex(node))) }
      }
    }
    val wanted = open(place.open)
    for (node in made) expand(node, wanted)
    if (place.picked != null && tree.selectionPath == null) select(place.picked)
    scrollTo(screen)
  }

  /** Builds the tree anew with [build], which fills the nodes, and puts [place] back. [open] are the folders that are open then. */
  fun rebuild(place: TreePlace, open: Set<RowKey>, build: () -> Unit) {
    build()
    model.reload()
    expand(model.root as DefaultMutableTreeNode, open)
    if (place.picked != null) select(place.picked)
    scrollTo(listOfNotNull(place.top?.let { it to place.hidden }))
  }

  /** Opens [node] and what is below it as far as [open] says. The folders above it are open, or it is not looked at. */
  private fun expand(node: DefaultMutableTreeNode, open: Set<RowKey>) {
    val path = TreePath(node.path)
    val key = (node.userObject as? TreeRow)?.key
    // The unseen root of several folders has no row. It is always open.
    if (key != null && key !in open) return
    if (node.childCount == 0) return
    if (node.parent != null && !tree.isExpanded(path.parentPath)) return
    if (!tree.isExpanded(path)) tree.expandPath(path)
    for (index in 0 until node.childCount) (node.getChildAt(index) as DefaultMutableTreeNode).let { if (it.childCount > 0) expand(it, open) }
  }

  fun find(key: RowKey): DefaultMutableTreeNode? =
    (model.root as DefaultMutableTreeNode).preorderEnumeration().asSequence().filterIsInstance<DefaultMutableTreeNode>().firstOrNull { (it.userObject as? TreeRow)?.key == key }

  /** Picks the row of [key] when it is there and in an open folder: to pick a row is not to open its folder. */
  private fun select(key: RowKey) {
    val path = TreePath((find(key) ?: return).path)
    if (tree.isVisible(path)) tree.selectionPath = path
  }

  /** Puts the first of [rows] that is still there where it stood on screen. */
  private fun scrollTo(rows: List<Pair<RowKey, Int>>) {
    val view = viewport ?: return
    // The tree has its new height only when it is laid out. Without this the view would be cut at the old one.
    view.doLayout()
    val known = HashMap<RowKey, Int>()
    for (row in 0 until tree.rowCount) rowAt(row)?.let { known[it.key] = row }
    val (key, hidden) = rows.firstOrNull { it.first in known } ?: return
    val y = (tree.getRowBounds(known.getValue(key)) ?: return).y + hidden
    view.viewPosition = Point(view.viewPosition.x, y.coerceIn(0, maxOf(0, tree.height - view.extentSize.height)))
  }

  companion object {
    /** A change of more rows than this builds the tree anew: the steps would cost more. */
    const val REBUILD_OVER = 2_000
  }
}
