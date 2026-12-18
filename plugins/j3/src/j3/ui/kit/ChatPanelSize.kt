package j3.ui.kit

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Upper limits keep long output and many choices scrollable inside the chat panel. */
internal object ChatPanelSize {
  val backgroundWidth = 620.dp
  val stepsHeight = 360.dp
  val outputHeight = 240.dp
  val choicesHeight = 260.dp
  val talkWidth = 520.dp
  val talkLabelWidth = 90.dp
}

/** Keep the thread visible behind the dialog that shows background work. */
internal fun chatVeil(mode: KitMode): Color = Color.Black.copy(alpha = if (mode == KitMode.Light) 0.25f else 0.45f)
