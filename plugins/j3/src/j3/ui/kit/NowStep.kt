package j3.ui.kit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** A NOW step's own sizes: its height, the ring, its stroke, the indent of the collapsed line. */
const val NOW_STEP_H = 32
const val NOW_RING = 16
private const val NOW_RING_STROKE = 1.5f
const val NOW_COLLAPSED_INDENT = 32

/** The gap left open in the ring of a live step, in degrees. */
private const val LIVE_GAP = 70f

/** The colours of a NOW step: its ground and outline (High Contrast's live step), its ring, its time. */
data class NowLook(val ground: Color, val outline: Color?, val ring: Color, val time: Color, val text: Color)

/**
 * A NOW step's look: live, the `successSurface` ground (High Contrast: no tint, a 1 px `success` outline), a ring with
 * a gap in `success`, the time in `success`; done, a hollow ring in `inkMuted` and the time in `inkMuted`; under the
 * pointer `surfaceControl`, live or not.
 */
fun nowLook(live: Boolean, hovered: Boolean, colors: KitColors): NowLook = when {
  // Under the pointer a live step has the hover ground too, and keeps its colours.
  live && hovered && colors.hoverOutline == null -> NowLook(colors.surfaceControl, null, colors.success, colors.success, colors.ink)
  live -> NowLook(colors.successSurface ?: Color.Transparent, if (colors.successSurface == null) colors.success else null, colors.success, colors.success, colors.ink)
  hovered && colors.hoverOutline == null -> NowLook(colors.surfaceControl, null, colors.inkMuted, colors.inkMuted, colors.ink)
  hovered -> NowLook(Color.Transparent, colors.hoverOutline, colors.inkMuted, colors.inkMuted, colors.ink)
  else -> NowLook(Color.Transparent, null, colors.inkMuted, colors.inkMuted, colors.ink)
}

/** What a NOW step says: "Codex check, 4 minutes, done" (or "running"). */
fun nowStepSaid(text: String, timeSaid: String, live: Boolean): String = listOf(text, timeSaid, if (live) "running" else "done").filter { it.isNotEmpty() }.joinToString(", ")

/**
 * A NOW step (a row of a [KitList]): 32 high, padding 0 × `s2`, gap `s2`, corner `radius-control`; its ring, its
 * [text] (or a [command] in `code`, cut with an ellipsis), its [time] at the end in `secondary` with tabular figures.
 */
@Composable
fun NowStep(text: String, time: String, live: Boolean, modifier: Modifier = Modifier, command: Boolean = false, timeSaid: String = time, inList: RowShown? = null, onClick: (() -> Unit)? = null) {
  val colors = Kit.colors
  val state = rememberRowShown()
  val own = state.shown()
  val shown = inList?.copy(over = own.over) ?: own
  val look = nowLook(live, shown.over, colors)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  var row = modifier.fillMaxWidth().height(NOW_STEP_H.dp).clip(shape).background(look.ground, shape)
  if (look.outline != null) row = row.border(1.dp, look.outline, shape)
  row = row.kitFocusRing(shown.ring, shape).let {
    val said = nowStepSaid(text, timeSaid, live)
    if (inList != null) it.kitListRowBehaviour(state, said, null, onClick) else it.kitRowBehaviour(state, said, null, onClick)
  }.padding(horizontal = KitSpace.dp.s2)
  Row(row, horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(NOW_RING.dp)) {
      val stroke = NOW_RING_STROKE.dp.toPx()
      val inset = stroke / 2
      val ringSize = Size(size.width - stroke, size.height - stroke)
      if (live) drawArc(look.ring, -90f + LIVE_GAP / 2, 360f - LIVE_GAP, false, Offset(inset, inset), ringSize, style = Stroke(stroke))
      else drawArc(look.ring, 0f, 360f, false, Offset(inset, inset), ringSize, style = Stroke(stroke))
    }
    val style = (if (command) Kit.type.code else Kit.type.body).copy(color = look.text)
    BasicText(text, Modifier.weight(1f), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    BasicText(time, style = Kit.type.secondaryTnum.copy(color = look.time), maxLines = 1)
  }
}

/** The collapsed line under the NOW steps ("207 earlier are in the thread"): `secondary` `inkSubtle`, indented 32. */
@Composable
fun NowCollapsedLine(text: String, modifier: Modifier = Modifier) {
  BasicText(text, modifier.padding(start = NOW_COLLAPSED_INDENT.dp), style = Kit.type.secondary.copy(color = Kit.colors.inkSubtle))
}
