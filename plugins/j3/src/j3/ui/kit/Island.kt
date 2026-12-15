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
import androidx.compose.ui.unit.dp

/**
 * An island: `surfaceIsland`, corner `radius-panel` (High Contrast: square), no border, no shadow, never nested. Its
 * header is `headerH` high, padding 0 × `s3`, gap `s2`: the [title] in `bodyStrong`, the [aside] in `inkMuted`, the
 * [actions] at the end (ghost buttons, in Tab order). The [body] has padding 0 `s3` `s3`.
 */
@Composable
fun Island(title: String, modifier: Modifier = Modifier, aside: String? = null, actions: (@Composable RowScope.() -> Unit)? = null, body: @Composable () -> Unit) {
  val colors = Kit.colors
  val shape = RoundedCornerShape(colors.radiusPanel.dp)
  Column(modifier.clip(shape).background(colors.surfaceIsland, shape)) {
    Row(
      Modifier.fillMaxWidth().height(Kit.size.headerH.dp).padding(horizontal = KitSpace.dp.s3),
      horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
    ) {
      // The title and the aside share what the actions leave: the actions are measured first and always stand.
      BasicText(title, Modifier.weight(1f, fill = false).semantics { heading() }, style = Kit.type.bodyStrong.copy(color = colors.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (aside != null) BasicText(aside, Modifier.weight(1f, fill = false), style = Kit.type.body.copy(color = colors.inkMuted), maxLines = 1, overflow = TextOverflow.Ellipsis)
      Box(Modifier.weight(1f))
      actions?.invoke(this)
    }
    Box(Modifier.padding(start = KitSpace.dp.s3, end = KitSpace.dp.s3, bottom = KitSpace.dp.s3)) { body() }
  }
}
