package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** The toggle's own sizes (bundle.css `.j3-toggle`): 36 × 20, a 16 thumb, 2 round it. */
const val TOGGLE_W = 36
const val TOGGLE_H = 20
const val TOGGLE_THUMB = 16
const val TOGGLE_PAD = 2

/** The colours of a toggle: its [track], an [edge] (High Contrast's outline; null elsewhere), the [thumb], and whether the thumb stands at the end. */
data class ToggleLook(val track: Color, val edge: Color?, val thumb: Color, val atEnd: Boolean)

/**
 * A toggle's look: on, `accent` with an `inkOnAccent` thumb at the end; off, the user's `borderStrong` track (2.1 to 1
 * on the dark island, kept: the `ink` thumb carries the state) with an `ink` thumb at the start; disabled, a `border`
 * track and an `inkSubtle` thumb. High Contrast draws the platform's black track with an outline.
 */
fun toggleLook(on: Boolean, enabled: Boolean, mode: KitMode, colors: KitColors): ToggleLook {
  val hc = mode == KitMode.HighContrast
  return when {
    !enabled -> ToggleLook(toggleDisabledTrack(mode, colors), if (hc) colors.inkSubtle else null, colors.inkSubtle, on)
    on -> ToggleLook(colors.accent, null, colors.inkOnAccent, true)
    else -> ToggleLook(toggleOffTrack(mode, colors), if (hc) colors.accent else null, colors.ink, false)
  }
}

/**
 * A toggle, said as [said] with role Switch and its state; Space (and Enter) on key up toggles it; focus ring 2 out. One that
 * is not [enabled] can say why ([whyOff]): then it keeps its Tab stop, and the reason is its tooltip and stands behind its name.
 */
@Composable
fun KitToggle(
  on: Boolean, onChange: (Boolean) -> Unit, said: String, modifier: Modifier = Modifier, enabled: Boolean = true, state: RowShownState = rememberRowShown(),
  whyOff: String? = null,
) {
  val shown = state.partShown()
  val look = toggleLook(on, enabled, Kit.mode, Kit.colors)
  val shape = RoundedCornerShape((TOGGLE_H / 2).dp)
  val why = whyOff?.takeIf { !enabled }
  var track = modifier.size(TOGGLE_W.dp, TOGGLE_H.dp).kitFocusRing(shown.ring, shape, FOCUS_OFFSET_TOGGLE).clip(shape).background(look.track, shape)
  if (look.edge != null) track = track.border(1.dp, look.edge, shape)
  // The tooltip of the pointer stays quiet while the keyboard's shows: one tooltip at a time.
  KitTooltip(why.orEmpty(), enabled = why != null && !shown.ring) {
    Box(
      track.kitPress(state, if (why == null) said else "$said. $why", Role.Switch, enabled, { onChange(!on) }, toggled = on, focusableWhenDisabled = why != null).padding(TOGGLE_PAD.dp),
      contentAlignment = if (look.atEnd) Alignment.CenterEnd else Alignment.CenterStart,
    ) { Box(Modifier.size(TOGGLE_THUMB.dp).clip(CircleShape).background(look.thumb, CircleShape)) }
    if (why != null && shown.ring) {
      val density = androidx.compose.ui.platform.LocalDensity.current
      val gap = with(density) { KitSpace.dp.s1_5.roundToPx() }
      val past = with(density) { KitSpace.dp.s1.roundToPx() }
      androidx.compose.ui.window.Popup(popupPositionProvider = androidx.compose.runtime.remember(gap, past) { aboveRight(gap, past) }) { KitTooltipBody(why) }
    }
  }
}
