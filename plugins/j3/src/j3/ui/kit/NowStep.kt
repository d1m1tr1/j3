package j3.ui.kit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import j3.ui.RowFact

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

/** A wait has an open ring like work in progress, but no green ground. A failure has a closed ring. */
fun nowLook(tone: RowFact, hovered: Boolean, colors: KitColors): NowLook {
  val look = nowLook(tone == RowFact.LIVE, hovered, colors)
  return when (tone) {
    RowFact.ASK -> look.copy(ring = colors.warning, time = colors.warning)
    RowFact.FAILED -> look.copy(ring = colors.danger, time = colors.danger)
    else -> look
  }
}

/** The fact may already name a wait or failure. Say it once, even while the action takes its place. */
fun nowStepSaid(
  text: String, timeSaid: String, live: Boolean, tone: RowFact = if (live) RowFact.LIVE else RowFact.QUIET, tail: String = "",
): String {
  val state = when (tone) {
    RowFact.ASK -> "needs you"
    RowFact.FAILED -> "failed"
    RowFact.LIVE -> "running"
    RowFact.QUIET -> if (timeSaid == "interrupted" || timeSaid == "rejected") "" else "done"
  }
  return listOf(text, tail, timeSaid, state.takeUnless { it == timeSaid }.orEmpty()).filter { it.isNotEmpty() }.joinToString(", ")
}

/**
 * A NOW step (a row of a [KitList]): 32 high, padding 0 × `s2`, gap `s2`, corner `radius-control`; its ring, its
 * [text] (or a [command] in `code`, cut with an ellipsis), its [time] at the end in `secondary` with tabular figures.
 */
@Composable
fun NowStep(
  text: String, time: String, live: Boolean, modifier: Modifier = Modifier, command: Boolean = false, timeSaid: String = time,
  inList: RowShown? = null, tone: RowFact = if (live) RowFact.LIVE else RowFact.QUIET, tail: String = "",
  action: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null,
) {
  val colors = Kit.colors
  val state = rememberRowShown()
  val own = state.shown()
  val shown = inList?.copy(over = own.over) ?: own
  val look = nowLook(tone, shown.over, colors)
  var actionFocused by remember(action != null) { mutableStateOf(false) }
  val shape = RoundedCornerShape(KitRadius.dp.control)
  var row = modifier.fillMaxWidth().height(NOW_STEP_H.dp).clip(shape).background(look.ground, shape)
  if (look.outline != null) row = row.border(1.dp, look.outline, shape)
  row = row.kitFocusRing(shown.ring, shape).let {
    val said = nowStepSaid(text, timeSaid, live, tone, tail)
    if (inList != null) it.kitListRowBehaviour(state, said, null, onClick) else it.kitRowBehaviour(state, said, null, onClick)
  }
  // A step with only an action still needs a Tab stop to reveal it.
  if (action != null && onClick == null && inList == null) row = row.focusable()
  row = row.padding(horizontal = KitSpace.dp.s2)
  Row(row, horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(NOW_RING.dp)) {
      val stroke = NOW_RING_STROKE.dp.toPx()
      val inset = stroke / 2
      val ringSize = Size(size.width - stroke, size.height - stroke)
      val gap = if (tone == RowFact.LIVE || tone == RowFact.ASK) LIVE_GAP else 0f
      drawArc(look.ring, -90f + gap / 2, 360f - gap, false, Offset(inset, inset), ringSize, style = Stroke(stroke))
    }
    val style = (if (command) Kit.type.code else Kit.type.body).copy(color = look.text)
    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
      BasicText(text, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      if (tail.isNotEmpty()) {
        BasicText(tail, style = Kit.type.secondary.copy(color = colors.inkMuted), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      }
    }
    if (action != null && (shown.over || shown.inside || actionFocused)) {
      val request = inList?.actionsFocus
      val report = inList?.actionsShown
      DisposableEffect(request, report) {
        report?.invoke(request != null)
        onDispose { if (request != null) report?.invoke(false) }
      }
      val group = if (request != null) Modifier.focusRequester(request) else Modifier
      Box(group.onFocusChanged {
        actionFocused = it.hasFocus
        inList?.actionsFocused?.invoke(it.hasFocus)
      }.focusGroup()) { action() }
    }
    else if (time.isNotEmpty()) {
      BasicText(time, style = Kit.type.secondaryTnum.copy(color = look.time), maxLines = 1, softWrap = false)
    }
  }
}

/** The collapsed line under the NOW steps ("207 earlier are in the thread"): `secondary` `inkSubtle`, indented 32. */
@Composable
fun NowCollapsedLine(text: String, modifier: Modifier = Modifier) {
  BasicText(text, modifier.padding(start = NOW_COLLAPSED_INDENT.dp), style = Kit.type.secondary.copy(color = Kit.colors.inkSubtle))
}
