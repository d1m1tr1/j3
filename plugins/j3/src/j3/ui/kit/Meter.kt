package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** A meter's own height and corner. */
const val METER_H = 4
const val METER_CORNER = 2

/** A meter: a `surfaceControl` track 4 high and its [fraction] (0 to 1) in `accent`, corner 2. Said as [said] with its value. */
@Composable
fun Meter(fraction: Float, said: String, modifier: Modifier = Modifier, fill: androidx.compose.ui.graphics.Color = Kit.colors.accent) {
  val colors = Kit.colors
  val shape = RoundedCornerShape(METER_CORNER.dp)
  val part = fraction.coerceIn(0f, 1f)
  Box(
    modifier.fillMaxWidth().height(METER_H.dp).clip(shape).background(colors.surfaceControl, shape).semantics {
      contentDescription = said
      progressBarRangeInfo = ProgressBarRangeInfo(part, 0f..1f)
    },
  ) { Box(Modifier.fillMaxWidth(part).fillMaxHeight().clip(shape).background(fill, shape)) }
}
