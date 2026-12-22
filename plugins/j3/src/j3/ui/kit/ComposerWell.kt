package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The composer well's sizes at a base, in px: its padding (vertical, horizontal), the gap between field and bar, the bar's gap. */
data class ComposerSizes(val padV: Int, val padH: Int, val fieldGap: Int, val barGap: Int)

/** The composer well's sizes: padding `s3` × `s4`, `s6` between the field and the bar, `s4` in the bar. Fixed: they are spaces of the scale. */
fun composerSizes(): ComposerSizes = ComposerSizes(KitSpace.s3, KitSpace.s4, KitSpace.s6, KitSpace.s4)

/**
 * The composer well (slots only: the field, its keys and its words stay the chat's until its step): `surfaceFrame`, a
 * 1 px `border`, corner `radius-card`, padding `s3` × `s4`, `s6` between the [field] and the [bar]. The [statusLine]
 * stands above the well. The bar's items stand `s4` apart: attach, a spacer, mode, model, hint, the round button.
 * While files that would land here are dragged, [dropWords] stand in the place of the bar and the well has the ring.
 */
@Composable
fun ComposerWell(
  field: @Composable () -> Unit, bar: @Composable RowScope.() -> Unit, modifier: Modifier = Modifier, statusLine: (@Composable () -> Unit)? = null,
  dropWords: String? = null,
) {
  val colors = Kit.colors
  val sizes = composerSizes()
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Column(modifier, verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
    statusLine?.invoke()
    Column(
      Modifier.fillMaxWidth().clip(shape).background(colors.surfaceFrame, shape).border(1.dp, colors.border, shape).kitFocusRing(dropWords != null, shape)
        .padding(vertical = sizes.padV.dp, horizontal = sizes.padH.dp),
      verticalArrangement = Arrangement.spacedBy(sizes.fieldGap.dp),
    ) {
      Box(Modifier.fillMaxWidth()) { field() }
      Box(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(sizes.barGap.dp), verticalAlignment = Alignment.CenterVertically) { bar() }
        // Over the bar, which keeps its height: nothing under the pointer moves.
        if (dropWords != null) Box(Modifier.matchParentSize().background(colors.surfaceFrame), contentAlignment = Alignment.Center) {
          BasicText(dropWords, style = Kit.type.body.copy(color = colors.accentText), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
    }
  }
}

/** The hint of the composer's bar, in `inkMuted`: quiet words on the frame are `inkMuted` (spec 3.7: light `inkSubtle` on the frame is 4.44). */
@Composable
fun ComposerHint(text: String) {
  BasicText(text, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted), maxLines = 1)
}
