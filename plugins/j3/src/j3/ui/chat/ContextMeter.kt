package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import j3.ui.kit.Kit
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.usage.ThreadUsage
import j3.usage.costText
import j3.usage.meterLevel
import j3.usage.tokens
import kotlin.math.roundToInt
import org.jetbrains.jewel.ui.component.Text

typealias MeterLevel = j3.usage.MeterLevel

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

@Composable
private fun contextInk(level: MeterLevel) = when (level) {
  MeterLevel.NORMAL -> Kit.colors.inkMuted
  MeterLevel.HIGH -> Kit.colors.warning
  MeterLevel.FULL -> Kit.colors.danger
}

/** The meter in the composer: a ring filled by the share used, and the percentage. The numbers are in its tooltip. */
@Composable
fun ContextRing(meter: ContextMeter) {
  val ink = contextInk(meter.level)
  val track = Kit.colors.border
  KitTooltip(meter.tooltip) {
    Row(horizontalArrangement = Arrangement.spacedBy(S.s1), verticalAlignment = Alignment.CenterVertically) {
      Canvas(Modifier.size(S.s4)) {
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
  val ink = contextInk(meter.level)
  // Everything is in the tooltip as well, for a panel too narrow for the words.
  KitTooltip("${meterText(meter)} · ${meter.tooltip}") {
  Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    Text("Context")
    j3.ui.kit.Meter(meter.percent / 100f, meter.tooltip, Modifier.width(S.s6 * 3), fill = ink)
    Text(barText(meter), color = if (meter.level == MeterLevel.NORMAL) Kit.colors.inkMuted else ink,
         maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
  }
}
