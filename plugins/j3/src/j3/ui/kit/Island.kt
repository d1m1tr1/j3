package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/**
 * An island: `surfaceIsland`, corner `radius-panel` (High Contrast: square), no border, no shadow, never nested. Its
 * header is `headerH` high, padding 0 × `s3`, gap `s2`: the [title] in `bodyStrong`, the [aside] in `inkMuted`, the
 * [actions] at the end (ghost buttons, in Tab order). The [body] has padding 0 `s3` `s3`.
 */
/** The widths an island's header gives its title, aside and actions in [room]: the actions first, then the title, then the aside; [gap] between two that are drawn. */
data class HeaderWidths(val title: Int, val aside: Int, val actions: Int)

fun islandHeaderWidths(room: Int, title: Int, aside: Int, actions: Int, gap: Int): HeaderWidths {
  val actionsW = actions.coerceAtMost(room).coerceAtLeast(0)
  var left = room - actionsW - if (actionsW > 0) gap else 0
  val titleW = title.coerceAtMost(left).coerceAtLeast(0)
  left -= titleW + if (titleW > 0) gap else 0
  return HeaderWidths(titleW, aside.coerceAtMost(left).coerceAtLeast(0), actionsW)
}

@Composable
fun Island(title: String, modifier: Modifier = Modifier, aside: String? = null, actions: (@Composable RowScope.() -> Unit)? = null, body: @Composable () -> Unit) {
  val colors = Kit.colors
  val shape = RoundedCornerShape(colors.radiusPanel.dp)
  Column(modifier.clip(shape).background(colors.surfaceIsland, shape)) {
    // The actions always stand; the title has what they leave, the aside what the title leaves ([islandHeaderWidths]).
    Layout(
      content = {
        BasicText(title, Modifier.semantics { heading() }, style = Kit.type.bodyStrong.copy(color = colors.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicText(aside.orEmpty(), style = Kit.type.body.copy(color = colors.inkMuted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) { actions?.invoke(this) }
      },
      modifier = Modifier.fillMaxWidth().height(Kit.size.headerH.dp).padding(horizontal = KitSpace.dp.s3),
    ) { measurables, constraints ->
      val (titleM, asideM, actionsM) = measurables
      val height = constraints.maxHeight
      val gap = KitSpace.dp.s2.roundToPx()
      val widths = islandHeaderWidths(
        constraints.maxWidth, titleM.maxIntrinsicWidth(height), if (aside == null) 0 else asideM.maxIntrinsicWidth(height), actionsM.maxIntrinsicWidth(height), gap,
      )
      fun fixed(width: Int) = Constraints(maxWidth = width, maxHeight = height)
      val titleP = titleM.measure(fixed(widths.title))
      val asideP = asideM.measure(fixed(widths.aside))
      val actionsP = actionsM.measure(fixed(widths.actions))
      layout(constraints.maxWidth, height) {
        fun middle(h: Int) = (height - h) / 2
        // Relative: a right-to-left window mirrors the header.
        titleP.placeRelative(0, middle(titleP.height))
        if (widths.aside > 0) asideP.placeRelative(widths.title + gap, middle(asideP.height))
        actionsP.placeRelative(constraints.maxWidth - widths.actions, middle(actionsP.height))
      }
    }
    Box(Modifier.padding(start = KitSpace.dp.s3, end = KitSpace.dp.s3, bottom = KitSpace.dp.s3)) { body() }
  }
}
