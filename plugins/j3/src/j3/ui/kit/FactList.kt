package j3.ui.kit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp

/** The width of a fact list's name column (Details). */
const val FACT_NAME_W = 90

/** One fact: its [name], its [value]; [code] sets the value in `code`, [path] cuts it in the middle when it does not fit. */
data class Fact(val name: String, val value: String, val code: Boolean = false, val path: Boolean = false)

/** The middle cut of a path: [text] in [room] characters at most, the start and the end kept round a `…`. */
fun middleCut(text: String, room: Int): String {
  if (text.length <= room) return text
  if (room <= 1) return "…".take(maxOf(room, 0))
  val kept = room - 1
  val end = (kept + 1) / 2
  val start = kept - end
  return text.take(start) + "…" + text.takeLast(end)
}

/**
 * A list of facts: the name column 90 wide in `secondary` `inkMuted`, the value in `body` (or `code`) `ink`, a row
 * gap of `s1`. A path that does not fit is cut in the middle, and its whole is in the tooltip.
 */
@Composable
fun FactList(facts: List<Fact>, modifier: Modifier = Modifier) {
  val colors = Kit.colors
  Column(modifier, verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1)) {
    for (fact in facts) {
      FactLine(fact.name) {
        val style = (if (fact.code) Kit.type.code else Kit.type.body).copy(color = colors.ink)
        if (fact.path) FittedPath(fact.value, style) else BasicText(fact.value, style = style)
      }
    }
  }
}

/** A fact with a plain name and a value that can include an icon, note or action. */
@Composable
internal fun FactLine(name: String, stacked: Boolean = false, value: @Composable () -> Unit) {
  val label = Kit.type.secondary.copy(color = Kit.colors.inkMuted)
  if (stacked) Column {
    BasicText(name, style = label)
    value()
  }
  else Row(verticalAlignment = Alignment.CenterVertically) {
    BasicText(name, Modifier.width(FACT_NAME_W.dp), style = label)
    value()
  }
}

/** [path] in [style], cut in the middle to the width it has; the whole in a tooltip when it is cut. */
@Composable
internal fun FittedPath(path: String, style: TextStyle, tip: String = path) {
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  BoxWithConstraints {
    val width = with(density) { maxWidth.roundToPx() }
    fun fits(text: String) = measurer.measure(text, style, maxLines = 1).size.width <= width
    var room = 1
    var high = path.length
    while (room < high) {
      val mid = (room + high + 1) / 2
      if (fits(middleCut(path, mid))) room = mid else high = mid - 1
    }
    val shown = middleCut(path, room)
    if (shown == path && tip == path) BasicText(path, style = style, maxLines = 1)
    // The whole path is said, and shown in the tooltip: only the eye gets the cut one.
    else KitTooltip(tip) { BasicText(shown, Modifier.clearAndSetSemantics { contentDescription = tip }, style = style, maxLines = 1) }
  }
}
