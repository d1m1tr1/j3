package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selectableGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val tabNavigation = setOf(Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown, Key.MoveHome, Key.MoveEnd)

/** The island tabs' own height. */
const val ISLAND_TABS_H = 32

/** One island tab: its [label] and a [count] after it (null: none). */
data class IslandTab(val label: String, val count: Int? = null)

/** What an island tab says: "Changed, 190, selected". */
fun islandTabSaid(tab: IslandTab, chosen: Boolean): String = listOfNotNull(tab.label, tab.count?.toString(), if (chosen) "selected" else null).joinToString(", ")

/**
 * Island tabs (Changes, Artifacts): 32 high, gap `s4`; the chosen one `ink` over a 2 px `accentText` underline, the
 * others `inkMuted`; a count after the name in `inkMuted`. One Tab stop: Left and Right choose, Home and End too.
 */
@Composable
fun IslandTabs(tabs: List<IslandTab>, chosen: Int, onChoose: (Int) -> Unit, modifier: Modifier = Modifier) {
  val colors = Kit.colors
  var focused by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
  val current by androidx.compose.runtime.rememberUpdatedState(chosen)
  val strip = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
  var keyboard by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
  val ring = j3.ui.LocalShown.current?.focused ?: (focused && keyboard)
  Row(
    // Observe navigation before the overflow handler consumes it. Tab can arrive on key release.
    Modifier.onPreviewKeyEvent { event ->
      if (event.key == Key.Tab || (event.type == KeyEventType.KeyDown && !event.isCtrlPressed && !event.isMetaPressed &&
          !event.isAltPressed && !event.isShiftPressed && event.key in tabNavigation)) keyboard = true
      false
    }.then(modifier).height(ISLAND_TABS_H.dp)
      .pointerInput(Unit) {
        awaitPointerEventScope {
          while (true) {
            if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) keyboard = false
          }
        }
      }
      .focusRequester(strip).onFocusChanged {
        focused = it.isFocused
        if (!focused) keyboard = false
      }
      .onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isMetaPressed ||
            event.isAltPressed || event.isShiftPressed) return@onKeyEvent false
        val next = segmentedMove(current, tabs.map { true }, event.key) ?: return@onKeyEvent false
        if (next >= 0 && next != current) onChoose(next)
        true
      }
      .focusable().semantics { selectableGroup() },
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4),
  ) {
    tabs.forEachIndexed { index, tab ->
      val look = kitTabLook(index == chosen, colors)
      // As wide as the words: the underline fills the tab's own width.
      Column(
        Modifier.width(androidx.compose.foundation.layout.IntrinsicSize.Max).focusProperties { canFocus = false }.clickable(indication = null, interactionSource = null, onClick = { onChoose(index); strip.requestFocus() })
          .clearAndSetSemantics {
            contentDescription = islandTabSaid(tab, index == chosen)
            selected = index == chosen
            role = Role.Tab
          },
      ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
          Row(
            Modifier.kitFocusRing(ring && index == chosen, RoundedCornerShape(KitRadius.dp.control), FOCUS_OFFSET_BUTTON),
            horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically,
          ) {
            BasicText(tab.label, style = Kit.type.body.copy(color = look.ink), maxLines = 1)
            if (tab.count != null) BasicText(tab.count.toString(), style = Kit.type.secondaryTnum.copy(color = colors.inkMuted), maxLines = 1)
          }
        }
        Box(Modifier.fillMaxWidth().height(TAB_UNDERLINE.dp).background(look.underline ?: Color.Transparent))
      }
    }
  }
}
