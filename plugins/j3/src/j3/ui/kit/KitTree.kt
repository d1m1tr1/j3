package j3.ui.kit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

/** The size of a tree's fold chevron, and its stroke. */
const val CHEVRON = 12
private const val CHEVRON_STROKE = 1.2f
private const val CHEVRON_OPEN_TURN = 90f

/** One shown node of a [KitTree]: its [label], [depth] (0 at the top), whether it [expandable] and [expanded], and a [count] said and drawn after it. */
data class KitTreeNode(val label: String, val depth: Int, val expandable: Boolean = false, val expanded: Boolean = false, val count: String = "")

/** The nodes as their keys see them: each one's parent and first child among the shown rows. */
fun treeViews(nodes: List<KitTreeNode>): List<TreeNodeView> = nodes.mapIndexed { index, node ->
  val parent = (index - 1 downTo 0).firstOrNull { nodes[it].depth < node.depth }
  val child = (index + 1).takeIf { it < nodes.size && nodes[it].depth > node.depth }
  TreeNodeView(index, node.depth, node.expandable, node.expanded, parent, child)
}

/** The turn of a chevron that points up: a menu trigger whose menu is open. */
private const val CHEVRON_UP_TURN = 270f

/**
 * A fold chevron in [color]: pointing right when closed, down when [open], up with [up]. It is turned as it is
 * drawn, not by a turned layer: a turned layer leaves a frame on a Swing timer when its window closes.
 */
@Composable
fun FoldChevron(open: Boolean, color: Color, modifier: Modifier = Modifier, up: Boolean = false) {
  val turn = when {
    up -> CHEVRON_UP_TURN
    open -> CHEVRON_OPEN_TURN
    else -> 0f
  }
  Canvas(modifier.size(CHEVRON.dp)) {
    val w = size.width
    val stroke = CHEVRON_STROKE.dp.toPx()
    // A right-pointing chevron, a third of the box wide.
    rotate(turn) {
      drawLine(color, Offset(w * 0.375f, w * 0.25f), Offset(w * 0.625f, w * 0.5f), stroke, StrokeCap.Round)
      drawLine(color, Offset(w * 0.625f, w * 0.5f), Offset(w * 0.375f, w * 0.75f), stroke, StrokeCap.Round)
    }
  }
}

/**
 * A kit tree on [KitList]: rows of `row1`, a fold chevron and a 16 [icon] slot, indented `s4` a level, the count in
 * `inkMuted`. Left folds an open node or goes to its parent; Right unfolds a closed one or goes to its first child
 * ([treeKey]); [onToggle] folds and unfolds. Each row says expanded or collapsed.
 */
@Composable
fun KitTree(
  nodes: List<KitTreeNode>, state: KitListState, modifier: Modifier = Modifier, selectable: Boolean = true,
  icon: (@Composable (Int) -> Unit)? = null, onToggle: (Int) -> Unit, onOpen: (Int) -> Unit = {}, onMenu: ((Int) -> Unit)? = null,
  /** The key of each node: given, the focus and the selection stay on their nodes when nodes before them fold or unfold. */
  key: ((Int) -> Any)? = null,
) {
  val views = treeViews(nodes)
  KitList(
    nodes.size, state, modifier, selectable = selectable, label = { nodes[it].label }, onMenu = onMenu, key = key,
    onOpen = { if (nodes[it].expandable) onToggle(it) else onOpen(it) },
    onKey = { index, key ->
      when (val action = treeKey(views[index], key)) {
        is TreeAction.Fold -> { onToggle(action.index); true }
        is TreeAction.Unfold -> { onToggle(action.index); true }
        is TreeAction.Focus -> { state.focused = action.index; if (selectable) state.selected = action.index; true }
        TreeAction.None -> key == ListKey.Left || key == ListKey.Right
      }
    },
  ) { index, shown ->
    val node = nodes[index]
    val colors = Kit.colors
    val chevronColor = if (state.selected == index && selectable) colors.ink else colors.inkMuted
    KitRow(
      AnnotatedString(node.label), Modifier.padding(start = (KitSpace.s4 * node.depth).dp),
      lead = {
        Row(verticalAlignment = Alignment.CenterVertically) {
          if (node.expandable) FoldChevron(node.expanded, chevronColor) else Spacer(Modifier.width(CHEVRON.dp))
          if (icon != null) Box(Modifier.size(Kit.size.icon.dp)) { icon(index) }
        }
      },
      fact = node.count, selected = selectable && state.selected == index, expanded = if (node.expandable) node.expanded else null,
      onMenu = onMenu?.let { { it(index) } }, onClick = { if (node.expandable) onToggle(index) else onOpen(index) }, inList = shown,
    )
  }
}
