package j3.ui.kit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import j3.ui.LocalShown

/**
 * What a row shows: hovered ([over]), the focus ring ([ring]: focus that came by key, not by pointer), focus anywhere
 * inside ([inside]). In a list, [listFocused] says that the list has the focus, on this row or another one, and
 * [actionsFocus] is set on the row the focus is on.
 */
data class RowShown(
  val over: Boolean, val ring: Boolean, val inside: Boolean, val listFocused: Boolean = false,
  /** In a list, on the row the focus is on: where Tab from the list goes, the row's actions. */
  val actionsFocus: androidx.compose.ui.focus.FocusRequester? = null,
  /** In a list, on the row the focus is on: told whether the row shows actions that [actionsFocus] can reach. */
  val actionsShown: ((Boolean) -> Unit)? = null,
  /** In a list, on every row: told when focus enters or leaves the row's actions. */
  val actionsFocused: ((Boolean) -> Unit)? = null,
)

/**
 * The state behind [kitRowBehaviour]: the pointer over the row, its own focus, focus inside it, and whether the last
 * focus came from a press of the pointer (then no ring is drawn until a key is used).
 */
@Stable
class RowShownState {
  val source: MutableInteractionSource = MutableInteractionSource()
  var focused: Boolean by mutableStateOf(false)
  var inside: Boolean by mutableStateOf(false)
  var byPointer: Boolean by mutableStateOf(false)
}

/** A [RowShownState] kept for the row. */
@Composable
fun rememberRowShown(): RowShownState = remember { RowShownState() }

/** What [state] shows now; [LocalShown] forces hover and focus for pictures. */
@Composable
fun RowShownState.shown(): RowShown {
  val hovered by source.collectIsHoveredAsState()
  val forced = LocalShown.current
  return RowShown(
    over = forced?.hovered ?: hovered,
    ring = forced?.focused ?: (focused && !byPointer),
    inside = inside || forced?.focused == true,
  )
}

/** The keys that act on a row: Enter, the Enter of the number pad, Space. */
fun isRowPress(key: Key): Boolean = key == Key.Enter || key == Key.NumPadEnter || key == Key.Spacebar

/**
 * Whether a key event acts on the row: a [isRowPress] key on its way up, while the row itself has focus ([focused]).
 * A key down never acts, and a button inside the row that has the focus keeps its own keys.
 */
fun rowActs(key: Key, type: KeyEventType, focused: Boolean): Boolean = focused && isRowPress(key) && type == KeyEventType.KeyUp

/**
 * The quiet row's tested behaviour (spec 4.1, 1 to 5): a press of the pointer focuses the row with no ring until a
 * key is used; Enter, numpad Enter and Space act on key up, only while the row itself has focus; the secondary button
 * opens [onMenu]; the pointer over the row is followed; the row is a button and says [said] as one sentence, with
 * [customActions] for what its hover actions do. [selected] is said as the row's state.
 */
@Composable
fun Modifier.kitRowBehaviour(
  shown: RowShownState, said: String, onMenu: (() -> Unit)?, onClick: (() -> Unit)?,
  customActions: List<CustomAccessibilityAction> = emptyList(), selected: Boolean? = null,
): Modifier {
  val menu by rememberUpdatedState(onMenu)
  var row = this
    .onFocusChanged {
      shown.focused = it.isFocused
      shown.inside = it.hasFocus
      if (!it.hasFocus) shown.byPointer = false
    }
    .pointerInput(Unit) {
      awaitPointerEventScope {
        while (true) {
          val event = awaitPointerEvent(PointerEventPass.Initial)
          if (event.type != PointerEventType.Press) continue
          shown.byPointer = true
          // The right button opens the row's menu.
          if (event.buttons.isSecondaryPressed) menu?.invoke()
        }
      }
    }
    .hoverable(shown.source)
  if (onClick != null) {
    row = row
      .onPreviewKeyEvent { event ->
        shown.byPointer = false
        // Only the row's own focus: a button inside the row that has the focus gets its keys.
        if (!shown.focused) return@onPreviewKeyEvent false
        if (rowActs(event.key, event.type, shown.focused)) onClick()
        isRowPress(event.key)
      }
      .clickable(interactionSource = shown.source, indication = null, role = Role.Button, onClick = onClick)
  }
  return row.semantics(mergeDescendants = true) {
    contentDescription = said
    if (customActions.isNotEmpty()) this.customActions = customActions
    if (selected != null) this.selected = selected
  }
}

/**
 * The behaviour of a row inside a [KitList]: the list holds the focus and the keys, so the row is no Tab stop of its
 * own. It follows the pointer, opens [onMenu] on the secondary button, acts on a click and says [said] as one
 * sentence with [customActions]; [selected] is said as its state.
 */
@Composable
fun Modifier.kitListRowBehaviour(
  shown: RowShownState, said: String, onMenu: (() -> Unit)?, onClick: (() -> Unit)?,
  customActions: List<CustomAccessibilityAction> = emptyList(), selected: Boolean? = null,
): Modifier {
  val menu by rememberUpdatedState(onMenu)
  var row = this
    .pointerInput(Unit) {
      awaitPointerEventScope {
        while (true) {
          val event = awaitPointerEvent(PointerEventPass.Initial)
          if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) menu?.invoke()
        }
      }
    }
    .hoverable(shown.source)
  if (onClick != null) {
    row = row
      .focusProperties { canFocus = false }
      .clickable(interactionSource = shown.source, indication = null, role = Role.Button, onClick = onClick)
  }
  return row.semantics(mergeDescendants = true) {
    contentDescription = said
    if (customActions.isNotEmpty()) this.customActions = customActions
    if (selected != null) this.selected = selected
  }
}
