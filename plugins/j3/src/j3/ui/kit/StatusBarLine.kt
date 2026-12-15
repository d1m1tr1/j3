package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** The status bar's own height. */
const val STATUS_BAR_H = 28

/** A status bar item's look: `inkMuted` words; an item that acts is `ink` on `surfaceControl` under the pointer. */
fun statusItemLook(acts: Boolean, hovered: Boolean, colors: KitColors): PartLook = when {
  acts && hovered && colors.hoverOutline != null -> PartLook(Color.Transparent, colors.hoverOutline, colors.ink)
  acts && hovered -> PartLook(colors.surfaceControl, null, colors.ink)
  else -> PartLook(Color.Transparent, null, colors.inkMuted)
}

/**
 * The status bar's line: 28 high on `surfaceFrame`, padding 0 × `s3` (the lead's ruling: 14 snaps to 12), gap `s4`,
 * [left] items at the start and [right] ones at the end, in `secondary` `inkMuted`.
 */
@Composable
fun StatusBarLine(left: @Composable RowScope.() -> Unit, right: @Composable RowScope.() -> Unit, modifier: Modifier = Modifier) {
  Row(
    modifier.fillMaxWidth().height(STATUS_BAR_H.dp).background(Kit.colors.surfaceFrame).padding(horizontal = KitSpace.dp.s3),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4), verticalAlignment = Alignment.CenterVertically,
  ) {
    left()
    Box(Modifier.weight(1f))
    right()
  }
}

/** An item of the status bar: [text] in `secondary`; with [onClick] it acts, a Tab stop said as [text]. */
@Composable
fun StatusItem(text: String, onClick: (() -> Unit)? = null) {
  val state = rememberRowShown()
  val shown = state.partShown()
  val look = statusItemLook(onClick != null, shown.hovered, Kit.colors)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  var item: Modifier = Modifier
  if (onClick != null) item = item.kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON).partFrame(look, shape).kitPress(state, text, Role.Button, true, onClick)
  // No padding of its own: the line's padding (12) and gap (16) are the room round its words.
  BasicText(text, item.clip(shape), style = Kit.type.secondary.copy(color = look.ink), maxLines = 1)
}
