package j3.ui.kit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import j3.ui.LocalShown

/** How a pressable part is shown: under the pointer, pressed, with the focus ring (focus by key, not by pointer). */
data class PartShown(val hovered: Boolean, val pressed: Boolean, val ring: Boolean)

/** What [state] shows now, with [LocalShown] forcing hover and focus for pictures. */
@Composable
fun RowShownState.partShown(): PartShown {
  val hovered by source.collectIsHoveredAsState()
  val pressed by source.collectIsPressedAsState()
  val forced = LocalShown.current
  return PartShown(hovered = forced?.hovered ?: hovered, pressed = pressed, ring = forced?.focused ?: (focused && !byPointer))
}

/**
 * The behaviour of every pressable part of the kit (buttons, toggle, menu trigger): a Tab stop whose ring shows only
 * after a key, Enter and Space act on key up (as the row does: [rowActs]), the pointer is followed, and the part is
 * said as [said] with its [role] (and [toggled] for a switch). A part that is not [enabled] takes no focus and no
 * click, and is said as disabled. With [focusableWhenDisabled] such a part keeps its Tab stop and the pointer is
 * followed (its tooltip says why it is off), it has no click action, and no press, Enter or Space reaches it or the
 * part it stands on (#79, from #74 Task 10).
 */
@Composable
fun Modifier.kitPress(
  state: RowShownState, said: String?, role: Role, enabled: Boolean, onClick: () -> Unit, toggled: Boolean? = null,
  focusableWhenDisabled: Boolean = false,
): Modifier {
  val act by rememberUpdatedState(onClick)
  val described = semantics(mergeDescendants = true) {
    said?.let { contentDescription = it }
    this.role = role
    toggled?.let { toggleableState = ToggleableState(it) }
    if (!enabled) disabled()
  }
  if (!enabled && !focusableWhenDisabled) return described
  // Each Enter or Space that is down, and whether its first press came while the part was on: a key held down, whose
  // repeats come after the part turned on, still does not act. Let go of with the focus.
  val keysDown = androidx.compose.runtime.remember { HashMap<androidx.compose.ui.input.key.Key, Boolean>() }
  // What each such press does is what it did when it began: a Stop whose work was replaced before the release stops the
  // old work, which is gone, and not the new.
  val pressed = androidx.compose.runtime.remember { HashMap<androidx.compose.ui.input.key.Key, () -> Unit>() }
  // The same chain on and off: the focus stays when the part turns off (a Stop that turns Stopping…).
  if (focusableWhenDisabled) return semantics(mergeDescendants = true) {
    said?.let { contentDescription = it }
    this.role = role
    if (enabled) onClick { act(); true } else disabled()
  }
    .onFocusChanged {
      state.focused = it.isFocused
      state.inside = it.hasFocus
      if (!it.hasFocus) state.byPointer = false
      if (!it.isFocused) {
        keysDown.clear()
        pressed.clear()
      }
    }
    // A press ends here: it reaches the part only while it is on, and never the part it stands on. Only the primary
    // button presses, and only a press and a release that both happened while the part is on, inside it.
    .pointerInput(enabled) {
      awaitPointerEventScope {
        var down = false
        var does = act
        while (true) {
          val event = awaitPointerEvent()
          if (event.type == PointerEventType.Press) {
            state.byPointer = true
            does = act
            down = enabled && event.buttons.isPrimaryPressed && event.changes.none { it.isConsumed }
          }
          val inside = event.changes.all { it.position.x in 0f..size.width.toFloat() && it.position.y in 0f..size.height.toFloat() }
          if (event.type == PointerEventType.Release && down && enabled && inside && event.changes.none { it.isConsumed }) does()
          if (event.type == PointerEventType.Release || event.type == PointerEventType.Exit) down = false
          if (event.type == PointerEventType.Press || event.type == PointerEventType.Release) event.changes.forEach { it.consume() }
        }
      }
    }
    .hoverable(state.source)
    .onPreviewKeyEvent { event ->
      state.byPointer = false
      if (!state.focused) return@onPreviewKeyEvent false
      // While off, Enter and Space are taken and do nothing. A key pressed while off does not act when it is let go
      // after the part turned on.
      if (isRowPress(event.key) && event.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && event.key !in keysDown) {
        keysDown[event.key] = enabled
        pressed[event.key] = act
      }
      if (enabled && keysDown[event.key] == true && rowActs(event.key, event.type, state.focused)) (pressed[event.key] ?: act)()
      if (event.type == androidx.compose.ui.input.key.KeyEventType.KeyUp && isRowPress(event.key)) {
        keysDown.remove(event.key)
        pressed.remove(event.key)
      }
      isRowPress(event.key)
    }
    .focusable(interactionSource = state.source)
  return described
    .onFocusChanged {
      state.focused = it.isFocused
      state.inside = it.hasFocus
      if (!it.hasFocus) state.byPointer = false
    }
    .pointerInput(Unit) {
      awaitPointerEventScope {
        while (true) {
          val event = awaitPointerEvent(PointerEventPass.Initial)
          if (event.type == PointerEventType.Press) state.byPointer = true
        }
      }
    }
    .hoverable(state.source)
    .onPreviewKeyEvent { event ->
      state.byPointer = false
      if (!state.focused) return@onPreviewKeyEvent false
      if (rowActs(event.key, event.type, state.focused)) act()
      isRowPress(event.key)
    }
    .clickable(interactionSource = state.source, indication = null, role = role, onClick = { act() })
}
