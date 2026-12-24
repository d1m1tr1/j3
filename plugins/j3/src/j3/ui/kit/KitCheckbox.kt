package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import j3.ui.chat.LineIcon

/** The side of the box. */
private const val BOX = 16
private val CHECK = listOf("M3.5 8.5l3 3 6-7")

/** A box with its [label] in `body` `ink`; a press on either, Space and Enter flip it. */
@Composable
fun KitCheckbox(label: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
  val state = rememberRowShown()
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val box = Modifier.size(BOX.dp).kitFocusRing(state.partShown().ring, shape).clip(shape)
  Row(
    modifier.kitPress(state, label, Role.Checkbox, enabled, { onChange(!checked) }, toggled = checked),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(if (checked) box.background(if (enabled) colors.accent else colors.border, shape) else box.background(Color.Transparent, shape).border(KitSpace.stroke, colors.borderStrong, shape), contentAlignment = Alignment.Center) {
      if (checked) LineIcon(CHECK, if (enabled) colors.inkOnAccent else colors.inkSubtle, size = BOX.toFloat())
    }
    BasicText(label, style = Kit.type.body.copy(color = if (enabled) colors.ink else colors.inkSubtle))
  }
}
