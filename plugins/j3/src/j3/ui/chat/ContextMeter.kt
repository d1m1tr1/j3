package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import j3.ui.meterColor
import j3.usage.ThreadUsage
import j3.usage.costText
import j3.usage.tokens
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import kotlin.math.roundToInt

/** How full something is: normal under 80%, high from 80%, full from 95%. */
enum class MeterLevel { NORMAL, HIGH, FULL }

fun meterLevel(percent: Int): MeterLevel = when {
  percent >= 95 -> MeterLevel.FULL
  percent >= 80 -> MeterLevel.HIGH
  else -> MeterLevel.NORMAL
}

/** The share of its context a thread's session has used: `68k of 200k tokens · $0.42 this session` is the [tooltip]. */
data class ContextMeter(val percent: Int, val level: MeterLevel, val tooltip: String) {
  /** `68k of 200k tokens`: the tooltip without the cost. */
  val tokens: String get() = tooltip.substringBefore(" · ")
}

/** The words beside the bar in the thread panel. The cost is not among them: there it has a line of its own. */
fun barText(meter: ContextMeter): String = "${meterText(meter)} · ${meter.tokens}"

/** Null when the agent has reported no context size yet: nothing is shown, never a zero nobody measured. */
fun contextMeter(usage: ThreadUsage?): ContextMeter? {
  if (usage == null || usage.size <= 0) return null
  val used = usage.used.coerceAtLeast(0)
  val percent = (used * 100.0 / usage.size).roundToInt().coerceIn(0, 100)
  val tooltip = "${tokens(used)} of ${tokens(usage.size)} tokens" + (costText(usage)?.let { " · $it this session" } ?: "")
  return ContextMeter(percent, meterLevel(percent), tooltip)
}

/** The words beside the meter. A nearly full context says so, so that it does not rest on the colour. */
fun meterText(meter: ContextMeter): String = "${meter.percent}%" + if (meter.level == MeterLevel.FULL) " · almost full" else ""

/** The meter in the composer: a ring filled by the share used, and the percentage. The numbers are in its tooltip. */
@Composable
fun ContextRing(meter: ContextMeter) {
  val ink = meterColor(meter.level)
  val track = JewelTheme.globalColors.borders.normal
  Tooltip(tooltip = { Text(meter.tooltip) }) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
      Canvas(Modifier.size(14.dp)) {
        val stroke = size.width * 0.18f
        val corner = Offset(stroke / 2, stroke / 2)
        val box = Size(size.width - stroke, size.height - stroke)
        drawArc(track, 0f, 360f, useCenter = false, topLeft = corner, size = box, style = Stroke(stroke))
        drawArc(ink, -90f, 3.6f * meter.percent, useCenter = false, topLeft = corner, size = box, style = Stroke(stroke))
      }
      Text(meterText(meter), color = ink, maxLines = 1)
    }
  }
}

/** The same meter as a bar with its numbers beside it, for the thread panel. */
@Composable
fun ContextBar(meter: ContextMeter) {
  val ink = meterColor(meter.level)
  val shape = RoundedCornerShape(3.dp)
  // Everything is in the tooltip as well, for a panel too narrow for the words.
  Tooltip(tooltip = { Text("${meterText(meter)} · ${meter.tooltip}") }) {
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text("Context")
    Box(Modifier.width(72.dp).height(6.dp).background(JewelTheme.globalColors.borders.normal, shape)) {
      if (meter.percent > 0) Box(Modifier.fillMaxWidth(meter.percent / 100f).fillMaxHeight().background(ink, shape))
    }
    Text(barText(meter), color = if (meter.level == MeterLevel.NORMAL) JewelTheme.globalColors.text.info else ink,
         maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
  }
}
