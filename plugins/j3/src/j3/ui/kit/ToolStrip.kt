package j3.ui.kit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import j3.ui.chat.LineIcon

/** Match the Settings button in the main toolbar. Keep the smaller icons in content rows. */
const val TOOL_ICON_SIZE = 20
const val TOOL_BUTTON_SIZE = 30
const val TOOL_STRIP_W = TOOL_BUTTON_SIZE + 2 * KitSpace.s0_5

/** The line that the platform keeps between a side bar and the window's content. It is a part of the side bar's width. */
const val SIDE_BAR_LINE = 1

/** One button of the tool strip: its [icon], its [tip] and [shortcut], whether its window is [open]. */
data class ToolButton(val icon: List<String>, val tip: String, val shortcut: String?, val open: Boolean, val onClick: () -> Unit)

/** A tool button's look: `inkMuted`; under the pointer `ink` on `surfaceControl` (High Contrast: an outline); its window open, `ink` on `selection`. */
fun toolButtonLook(open: Boolean, hovered: Boolean, colors: KitColors): PartLook = when {
  open -> PartLook(colors.selection, null, colors.ink)
  hovered && colors.hoverOutline != null -> PartLook(Color.Transparent, colors.hoverOutline, colors.ink)
  hovered -> PartLook(colors.surfaceControl, null, colors.ink)
  else -> PartLook(Color.Transparent, null, colors.inkMuted)
}

/**
 * The tool strip beside an island: square buttons of [TOOL_BUTTON_SIZE], corner `radius-card`, gap `s1_5`; each has
 * a tooltip with its shortcut and says its tip, a toggle of its window.
 */
@Composable
fun ToolStrip(buttons: List<ToolButton>, modifier: Modifier = Modifier) {
  Column(modifier.width(TOOL_STRIP_W.dp), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5), horizontalAlignment = Alignment.CenterHorizontally) {
    for (button in buttons) {
      val state = rememberRowShown()
      val shown = state.partShown()
      val look = toolButtonLook(button.open, shown.hovered || shown.pressed, Kit.colors)
      val shape = RoundedCornerShape(KitRadius.dp.card)
      KitTooltip(button.tip, button.shortcut) {
        Box(
          Modifier.size(TOOL_BUTTON_SIZE.dp).kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON).partFrame(look, shape)
            .kitPress(state, button.tip, Role.Switch, true, button.onClick, toggled = button.open),
          contentAlignment = Alignment.Center,
        ) { LineIcon(button.icon, look.ink, size = TOOL_ICON_SIZE.toFloat()) }
      }
    }
  }
}
