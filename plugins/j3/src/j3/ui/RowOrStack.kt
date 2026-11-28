package j3.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

/**
 * Whether buttons as wide as [widths], [gap] apart, go one under the other: they do when there are two or more and
 * they do not fit side by side in [available].
 */
fun stacked(available: Int, widths: List<Int>, gap: Int): Boolean = widths.size > 1 && widths.sum() + gap * (widths.size - 1) > available

/** How wide and how high the buttons of [sizes] (width to height) are together, in a row or in a stack. */
fun extent(sizes: List<Pair<Int, Int>>, gap: Int, stack: Boolean): Pair<Int, Int> {
  if (sizes.isEmpty()) return 0 to 0
  val gaps = gap * (sizes.size - 1)
  return if (stack) sizes.maxOf { it.first } to sizes.sumOf { it.second } + gaps else sizes.sumOf { it.first } + gaps to sizes.maxOf { it.second }
}

/**
 * Where each button of [sizes] goes, as x to y. In a row: from the left, each in the middle of the row's height.
 * In a stack: from the top, each in the middle of the stack's width when [centred], else at its left.
 */
fun places(sizes: List<Pair<Int, Int>>, gap: Int, stack: Boolean, centred: Boolean): List<Pair<Int, Int>> {
  val (width, height) = extent(sizes, gap, stack)
  var at = 0
  return sizes.map { (w, h) ->
    val place = if (stack) (if (centred) (width - w) / 2 else 0) to at else at to (height - h) / 2
    at += (if (stack) h else w) + gap
    place
  }
}

/**
 * Lays [content] out in a row, and one under the other when the row does not fit the width there is. Each child is
 * as wide as it wants to be and never wider than the width there is. See [stacked].
 */
@Composable
fun RowOrStack(modifier: Modifier = Modifier, gap: Dp = 8.dp, centred: Boolean = true, content: @Composable () -> Unit) {
  Layout(content, modifier) { measurables, constraints ->
    val between = gap.roundToPx()
    val available = if (constraints.hasBoundedWidth) constraints.maxWidth else Constraints.Infinity
    val wanted = measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }
    val stack = constraints.hasBoundedWidth && stacked(available, wanted, between)
    val placeables = measurables.map { it.measure(Constraints(maxWidth = available)) }
    val sizes = placeables.map { it.width to it.height }
    val (width, height) = extent(sizes, between, stack)
    layout(constraints.constrainWidth(width), constraints.constrainHeight(height)) {
      for ((placeable, place) in placeables.zip(places(sizes, between, stack, centred))) placeable.place(place.first, place.second)
    }
  }
}

/** The side padding of the text of a page that asks where to begin. */
val START_PADDING = 16.dp

/**
 * The two ways to begin, as buttons: a project, or no project. Their labels are one line each. Side by side where
 * they fit, else one under the other. Used wherever j3 asks where to begin.
 */
@Composable
fun StartButtons(addLabel: String, onAdd: () -> Unit, onStartWithout: () -> Unit, modifier: Modifier = Modifier, centred: Boolean = true) {
  RowOrStack(modifier, centred = centred) {
    // One line each. A label wider than the whole width, as with a very large font, ends in `…` and is not cut through.
    DefaultButton(onClick = onAdd) { Text(addLabel, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
    OutlinedButton(onClick = onStartWithout) { Text("Start without a project", maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
  }
}

/** A line of a page that asks where to begin: in the middle, and broken where the width ends. */
@Composable
fun StartText(text: String, modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
              fontSize: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified, fontWeight: androidx.compose.ui.text.font.FontWeight? = null) {
  Text(text, modifier, color = color, fontSize = fontSize, fontWeight = fontWeight, textAlign = TextAlign.Center)
}
