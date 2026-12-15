package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The kind column of a change row. */
const val CHANGE_KIND_W = 12

/** What happened to a file: added, modified, deleted. */
enum class ChangeKind(val letter: String) { Added("A"), Modified("M"), Deleted("D") }

/**
 * The colour of a change's letter: `A` `success`, `M` `inkMuted`, `D` `danger`. On a selected row a letter is words
 * on the selection: `A` and `D` take `ink` (the user's ruling for state words), `M` `inkOnSelectionMuted`.
 */
fun changeKindColor(kind: ChangeKind, selected: Boolean, colors: KitColors): Color = when (kind) {
  ChangeKind.Added -> if (selected) stateWordOnSelection(colors) else colors.success
  ChangeKind.Modified -> if (selected) colors.inkOnSelectionMuted else colors.inkMuted
  ChangeKind.Deleted -> if (selected) stateWordOnSelection(colors) else colors.danger
}

/**
 * A change row's ground: `selection` (the inactive one in a list without the focus), `surfaceControl` under the
 * pointer, else none. High Contrast's pointer draws an outline ([changeRowOutline]).
 */
fun changeRowGround(selected: Boolean, over: Boolean, listFocused: Boolean, colors: KitColors): Color = when {
  selected && !listFocused -> colors.selectionInactive
  selected -> colors.selection
  over && colors.hoverOutline == null -> colors.surfaceControl
  else -> Color.Transparent
}

/** High Contrast's outline of a change row under the pointer; null elsewhere. */
fun changeRowOutline(selected: Boolean, over: Boolean, colors: KitColors): Color? = if (over && !selected) colors.hoverOutline else null

/** A folder cut from the left to [room] characters, with `…/` in front of what is kept: its end, the part that names it. */
fun leftCut(folder: String, room: Int): String {
  if (folder.length <= room) return folder
  val keep = maxOf(room - 2, 0)
  return "…/" + folder.takeLast(keep).substringAfter('/', folder.takeLast(keep))
}

/** [folder] in [style], cut from the left ([leftCut]) to the width it has. */
@Composable
private fun FittedFolder(folder: String, style: androidx.compose.ui.text.TextStyle, modifier: Modifier) {
  val measurer = androidx.compose.ui.text.rememberTextMeasurer()
  androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
    val width = constraints.maxWidth
    fun fits(text: String) = measurer.measure(text, style, maxLines = 1).size.width <= width
    var room = folder.length
    while (room > 2 && !fits(leftCut(folder, room))) room--
    BasicText(leftCut(folder, room), style = style, maxLines = 1, overflow = TextOverflow.Clip)
  }
}

/** The counts at a change row's end: `+N` and `−N`, each only when it is not 0 (an added file has no `−`). */
fun changeCounts(added: Int, removed: Int): List<String> = listOfNotNull(if (added > 0) "+$added" else null, if (removed > 0) "−$removed" else null)

/**
 * A change row (a row of a [KitList]): `row1`; the kind letter in a 12 column in `secondary`; the file [name] in
 * `ink`; the [folder] in `secondary` `inkMuted` cut from the left; `+N` in `success` and `−N` in `danger` in `code`
 * at the end; selected `selection`, the folder `inkOnSelectionMuted`.
 */
@Composable
fun ChangeRow(
  kind: ChangeKind, name: String, folder: String, added: Int, removed: Int, modifier: Modifier = Modifier, selected: Boolean = false,
  inList: RowShown? = null, onClick: (() -> Unit)? = null,
) {
  val colors = Kit.colors
  val state = rememberRowShown()
  val own = state.shown()
  val shown = inList?.copy(over = own.over) ?: own
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val ground = changeRowGround(selected, shown.over, inList?.listFocused ?: true, colors)
  val outline = changeRowOutline(selected, shown.over, colors)
  val counts = changeCounts(added, removed)
  val said = listOf(name, folder, kind.name.lowercase()).plus(counts).joinToString(", ")
  var framed = modifier.fillMaxWidth().height(Kit.size.row1.dp).clip(shape).background(ground, shape)
  if (outline != null) framed = framed.border(1.dp, outline, shape)
  val row = framed.kitFocusRing(shown.ring && !selected, shape)
    .let { if (inList != null) it.kitListRowBehaviour(state, said, null, onClick, selected = selected) else it.kitRowBehaviour(state, said, null, onClick, selected = selected) }
    .padding(horizontal = KitSpace.dp.s2)
  Row(row, horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
    BasicText(kind.letter, Modifier.width(CHANGE_KIND_W.dp), style = Kit.type.secondary.copy(color = changeKindColor(kind, selected, colors)))
    // The counts are measured first and always stand at the end; the name has what they leave, the folder the rest.
    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
      BasicText(name, style = Kit.type.body.copy(color = colors.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
      FittedFolder(folder, Kit.type.secondary.copy(color = if (selected) colors.inkOnSelectionMuted else colors.inkMuted), Modifier.weight(1f))
    }
    for (count in counts) {
      val ink = if (count.startsWith("+")) colors.success else colors.danger
      BasicText(count, style = Kit.type.code.copy(color = if (selected) stateWordOnSelection(colors) else ink, fontFeatureSettings = "tnum"))
    }
  }
}
