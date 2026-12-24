package j3.ui.kit

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The state of a kit list across focus: the row that has the list's focus ([focused], -1 before the first), the
 * selected row of a list that selects ([selected]), and where it is scrolled. Kept by the panel, so Tab back into
 * the list returns to the last focused row.
 */
@Stable
class KitListState(focused: Int = -1, selected: Int? = null) {
  private var focusedAt: Int by mutableIntStateOf(focused)
  private var selectedAt: Int? by mutableStateOf(selected)

  /** The keys of the rows as the list was last drawn; null before, and in a list without keys. */
  internal var keysDrawn: List<Any>? = null

  /** The keys that the last change of the rows brought: the rows that fade in when the list settles. */
  internal var keysCame: Set<Any> = emptySet()

  /**
   * In a list with keys: the key of the [focused] row and of the [selected] one. Each is set with its index, by the
   * list or by its owner. When the items change, the focus and the selection follow these keys ([refocus]). Null in a
   * list without keys.
   */
  var focusedKey: Any? = null
    private set
  var selectedKey: Any? = null
    private set

  var focused: Int
    get() = focusedAt
    set(value) {
      focusedAt = value
      focusedKey = keysDrawn?.getOrNull(value)
    }

  var selected: Int?
    get() = selectedAt
    set(value) {
      selectedAt = value
      selectedKey = value?.let { keysDrawn?.getOrNull(it) }
    }

  val scroll: LazyListState = LazyListState()
}

/** How many moves a Tab may make inside a list before it gives up: past every row's actions. */
private const val MAX_TAB_STEPS = 64

/** Where the focus of a list is: in it at all, on the list itself, in the actions of the row the focus is on. */
private class FocusPlace {
  var inList = false
  var listSelf = false
  var currentActions = false
  var moving = false
  /** The key of a row press that went down in the list. */
  var pressed: Key? = null
}

/** The list's key for [event], or null when the list does not take it. Moves act on key down; Open on key up, as a row does. */
fun listKeyOf(key: Key, type: KeyEventType, shift: Boolean): ListKey? {
  val down = type == KeyEventType.KeyDown
  return when {
    key == Key.DirectionUp && down -> ListKey.Up
    key == Key.DirectionDown && down -> ListKey.Down
    key == Key.MoveHome && down -> ListKey.Home
    key == Key.MoveEnd && down -> ListKey.End
    key == Key.PageUp && down -> ListKey.PageUp
    key == Key.PageDown && down -> ListKey.PageDown
    key == Key.DirectionLeft && down -> ListKey.Left
    key == Key.DirectionRight && down -> ListKey.Right
    (key == Key.F10 && shift || key == Key.Menu) && down -> ListKey.Menu
    isRowPress(key) && type == KeyEventType.KeyUp -> ListKey.Open
    else -> null
  }
}

/** Whether [key] is one the list handles on its other half of the press (so it is not passed on either). */
private fun isListKey(key: Key): Boolean = key in setOf(
  Key.DirectionUp, Key.DirectionDown, Key.MoveHome, Key.MoveEnd, Key.PageUp, Key.PageDown, Key.DirectionLeft, Key.DirectionRight,
) || isRowPress(key)

/**
 * A kit list (spec 4.1, "Added in KitList"): one Tab stop that returns to its last focused row; Up and Down, Home
 * and End, PageUp and PageDown with no wrap (as the platform's lists); Enter and Space open, and in a [selectable]
 * list Space selects; Shift+F10 and the menu key open the row's menu ([onMenu]), and the focus stays on the list, so
 * it is back on the row when the menu closes; typing jumps to a row by its [label]. Left and Right go to [onKey]
 * first (a tree folds with them). In a list that selects, the selection is the focus: the selected row draws no ring
 * while the list has focus, and keeps its selection when the list loses it. Each [row] is drawn with what it shows
 * ([RowShown]); its pointer and its menu stay its own.
 */
@Composable
fun KitList(
  count: Int, state: KitListState, modifier: Modifier = Modifier, selectable: Boolean = false, enabled: (Int) -> Boolean = { true },
  label: (Int) -> String, onOpen: (Int) -> Unit = {}, onMenu: ((Int) -> Unit)? = null, onKey: ((Int, ListKey) -> Boolean)? = null,
  /** The key of each row: with keys, the focus, the selection and the scroll stay on their items when items before them come or go. */
  key: ((Int) -> Any)? = null,
  /** The room between two rows, in px. */
  gap: Int = 0,
  /**
   * In a list with keys: while true, a change of the order slides the rows it moves to their places in
   * [KitMotion.SETTLE_MS], and a row that is new to its place fades in. False: they stand there at once. Null: the
   * list never settles.
   */
  settle: Boolean? = null,
  /** A row that has a text field: it is the list's focused row with no ring of its own, and a press on it leaves the focus where it is. */
  hasField: (Int) -> Boolean = { false },
  row: @Composable (index: Int, shown: RowShown) -> Unit,
) {
  if (key != null) followKeys(state, List(count) { key(it) }, selectable, enabled)
  val requester = remember { FocusRequester() }
  var listFocused by remember { mutableStateOf(false) }
  var listFocusedSelf by remember { mutableStateOf(false) }
  val actionsFocus = remember { FocusRequester() }
  var actionsHere by remember { mutableStateOf(false) }
  val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
  // Where the focus is, as the focus callbacks tell it at once (plain fields: a move of the focus is read back in
  // the same key event).
  val where = remember { FocusPlace() }
  var byPointer by remember { mutableStateOf(false) }
  var word by remember { mutableStateOf("") }
  var wordAt by remember { mutableLongStateOf(0L) }
  val open by rememberUpdatedState(onOpen)
  val menu by rememberUpdatedState(onMenu)
  val onListKey by rememberUpdatedState(onKey)
  val source = remember { MutableInteractionSource() }
  val isEnabled by rememberUpdatedState(enabled)
  val fieldIn by rememberUpdatedState(hasField)
  val rows by rememberUpdatedState(count)

  /** Focuses [index], and selects it in a list that selects: the selection is the focus. A disabled row is not taken. */
  fun focus(index: Int) {
    if (index !in 0 until rows || !isEnabled(index)) return
    state.focused = index
    if (selectable) state.selected = index
  }

  // Rows that went (a tree folded, a list got shorter): the focus goes to the nearest row that is left, the selection
  // that is gone is dropped.
  LaunchedEffect(count) {
    if (state.selected?.let { it >= count } == true) state.selected = null
    if (state.focused >= count) {
      state.focused = -1
      focus(listMove(-1, (0 until count).map(enabled), ListKey.End, 1))
    }
  }

  // The row whose text is edited is the one that the list's focus comes back to.
  val fieldRow = (0 until count).firstOrNull(hasField)
  val fieldKey = fieldRow?.let { key?.invoke(it) ?: it }
  LaunchedEffect(fieldKey) {
    if (fieldRow == null) return@LaunchedEffect
    focus(fieldRow)
    fun inSight() = state.scroll.layoutInfo.let { at -> at.visibleItemsInfo.any { (it.key == fieldKey || it.index == fieldKey) && it.offset + it.size > at.viewportStartOffset && it.offset < at.viewportEndOffset } }
    // A list keeps a row that has the focus, also far out of sight: nobody would see what is typed there, so the list takes the focus back.
    androidx.compose.runtime.snapshotFlow { inSight() }.let { seen ->
      seen.first { it }
      seen.first { !it }
    }
    if (where.inList && !where.listSelf) requester.requestFocus()
  }

  fun handle(event: KeyEvent): Boolean {
    byPointer = false
    // Tab from the list goes to the actions of the row the focus is on, before any other row's.
    if (event.key == Key.Tab && event.type == KeyEventType.KeyDown) {
      val forward = !event.isShiftPressed
      if (forward && where.listSelf && actionsHere) {
        actionsFocus.requestFocus()
        return true
      }
      // Tab and Shift+Tab stop only on the list itself and on the actions of the row the focus is on: the actions of
      // a row under the pointer are passed over, and past them the focus leaves the list.
      if (where.inList) {
        val direction = if (forward) androidx.compose.ui.focus.FocusDirection.Next else androidx.compose.ui.focus.FocusDirection.Previous
        where.moving = true
        try {
          for (step in 0 until MAX_TAB_STEPS) {
            if (!focusManager.moveFocus(direction)) break
            if (!where.inList || where.listSelf || where.currentActions) break
          }
        }
        finally {
          where.moving = false
        }
        return true
      }
    }
    // A press that began elsewhere (Enter in the field of a row, or in a menu that gave the focus back) opens nothing.
    if (isRowPress(event.key)) {
      if (event.type == KeyEventType.KeyDown) where.pressed = event.key
      else if (event.type == KeyEventType.KeyUp) {
        val began = where.pressed == event.key
        where.pressed = null
        if (!began) return true
      }
    }
    val listKey = listKeyOf(event.key, event.type, event.isShiftPressed)
    if (listKey == null) {
      if (event.type == KeyEventType.KeyDown && !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed) {
        val letter = event.utf16CodePoint.toChar()
        if (letter.isLetterOrDigit()) {
          val now = System.currentTimeMillis()
          val grown = typedWord(word, letter, wordAt, now)
          // The same letter again (`b`, `b`) goes on to the next row with it, as the platform's lists do.
          val repeat = grown.length > 1 && grown.all { it.equals(letter, ignoreCase = true) }
          val next = if (repeat) letter.toString() else grown
          val from = if (repeat || (grown.length == 1 && word.equals(grown, ignoreCase = true))) state.focused + 1 else state.focused
          // After a repeat the word is the one letter again, so a next letter makes a word with it (`b`, `b`, `r`: `br`).
          word = next
          wordAt = now
          typeJump((0 until count).map(label), next, maxOf(from, 0), isEnabled)?.let(::focus)
          return true
        }
      }
      // The other half of a press the list took is not passed on either.
      return isListKey(event.key)
    }
    val current = state.focused
    if (current in 0 until count && onListKey?.invoke(current, listKey) == true) return true
    when (listKey) {
      ListKey.Open -> if (current in 0 until count && enabled(current)) {
        if (selectable && event.key == Key.Spacebar) state.selected = current else open(current)
      }
      ListKey.Menu -> if (current in 0 until count) menu?.invoke(current)
      ListKey.Left, ListKey.Right -> {}
      else -> {
        val page = maxOf(1, state.scroll.layoutInfo.visibleItemsInfo.size - 1)
        focus(listMove(current, (0 until count).map(enabled), listKey, page))
      }
    }
    return true
  }

  // In a list with keys, a row that comes or goes above the focused one moves its index, not the focus: no scroll then.
  val focusedNow = state.focused
  LaunchedEffect(if (key != null) state.focusedKey else focusedNow) {
    val index = state.focused
    if (index !in 0 until count) return@LaunchedEffect
    val visible = state.scroll.layoutInfo.visibleItemsInfo
    val inSight = visible.any { it.index == index && it.offset >= 0 && it.offset + it.size <= state.scroll.layoutInfo.viewportEndOffset }
    if (!inSight) state.scroll.scrollToItem(index)
  }

  val list = modifier
    .focusRequester(requester)
    .onFocusChanged {
      listFocused = it.hasFocus
      listFocusedSelf = it.isFocused
      where.inList = it.hasFocus
      if (!it.isFocused) where.pressed = null
      where.listSelf = it.isFocused
      if (it.isFocused && state.focused !in 0 until count) {
        val kept = state.selected?.takeIf { selected -> selected in 0 until count && enabled(selected) }
        focus(kept ?: listMove(-1, (0 until count).map(enabled), ListKey.Home, 1))
      }
    }
    .onKeyEvent(::handle)
    .focusable(interactionSource = source)
    .semantics {
      collectionInfo = CollectionInfo(rowCount = count, columnCount = 1)
      // The row the list's focus is on, said as the list's state: the list keeps the keyboard focus itself.
      state.focused.takeIf { it in 0 until count }?.let { stateDescription = label(it) }
    }
  LazyColumn(list, state = state.scroll, verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(gap.dp)) {
    items(count, key = key) { index ->
      val focusedRow = listFocused && index == state.focused
      val selectedRow = selectable && state.selected == index
      val shown = RowShown(over = false, ring = focusedRow && !byPointer && !selectedRow && index != fieldRow, inside = focusedRow, listFocused = listFocused,
        actionsFocus = if (index == state.focused) actionsFocus else null,
        actionsShown = if (index == state.focused) { here -> actionsHere = here } else null,
        actionsFocused = { inside ->
          if (index == state.focused) where.currentActions = inside
          // Shift+Tab from past the list lands on the last row's actions: the list is one stop, and takes it.
          else if (inside && !where.moving) requester.requestFocus()
        })
      Box(
        (if (settle == null) Modifier else Modifier.settledPlace(settle, state.scroll, came = key != null && key(index) in state.keysCame))
          .pointerInput(index) {
            awaitPointerEventScope {
              while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type != PointerEventType.Press || fieldIn(index)) continue
                byPointer = true
                focus(index)
                requester.requestFocus()
              }
            }
          }
          .semantics {
            collectionItemInfo = CollectionItemInfo(rowIndex = index, rowSpan = 1, columnIndex = 0, columnSpan = 1)
            if (selectable) selected = selectedRow
          },
      ) { row(index, shown) }
    }
  }
}

/** Where a row of a list that settles was last placed ([y]), how far from its place it began to move ([from]), and how far it has come ([progress], 1 at its place). */
private class RowPlace(new: Boolean) {
  var y = Float.NaN
  var from by mutableFloatStateOf(0f)
  var progress by mutableFloatStateOf(if (new) 0f else 1f)
  /** The row came with the re-sort: it fades in. */
  val fades = new
  var job: Job? = null
}

/**
 * Slides a row from its last place to its new one in [KitMotion.SETTLE_MS] while its list [settle]s, and fades in a row
 * that [came] with the change. A row that a scroll brings into sight meanwhile is there at once. At all other times the row stands at its place at once, and nothing runs. The place is followed
 * always, so the first change has a place to start from (the library's own `animateItem` forgets it without a spec, and
 * then slides rows in from the edge). A place that a [scroll] changes is no settle.
 */
@Composable
private fun Modifier.settledPlace(settle: Boolean, scroll: LazyListState, came: Boolean): Modifier {
  val place = remember { RowPlace(new = settle && came) }
  val scope = rememberCoroutineScope()
  val settles by rememberUpdatedState(settle)
  fun move() {
    place.job?.cancel()
    place.job = scope.launch {
      animate(place.progress, 1f, animationSpec = tween(KitMotion.SETTLE_MS, easing = settleEasing)) { value, _ -> place.progress = value }
    }
  }
  LaunchedEffect(settle) {
    if (settle) { if (place.fades && place.progress < 1f) move() }
    else {
      place.job?.cancel()
      place.progress = 1f
    }
  }
  return this
    .onPlaced { at ->
      val y = at.positionInParent().y
      val old = place.y
      place.y = y
      if (!settles || old.isNaN() || old == y || scroll.isScrollInProgress) return@onPlaced
      // On from where it is drawn now, also when it is on its way.
      place.from = old - y + place.from * (1 - place.progress)
      place.progress = 0f
      move()
    }
    .graphicsLayer {
      val left = if (settle) 1 - place.progress else 0f
      translationY = place.from * left
      alpha = if (place.fades && place.from == 0f) 1 - left else 1f
    }
}

/**
 * Keeps the focus and the selection of [state] on their items while the rows become [keys]. When the keys changed, it
 * moves the indexes to where those items are now, or the focus to the nearest enabled row when its item is gone
 * ([refocus]). In a list that selects, the selection is the focus: a selected row that went with the focus selects the
 * row the focus goes to. Another selection that is gone is dropped.
 */
private fun followKeys(state: KitListState, keys: List<Any>, selectable: Boolean, enabled: (Int) -> Boolean) {
  val before = state.keysDrawn
  if (before == keys) return
  val focusedKey = state.focusedKey
  val selectedKey = state.selectedKey
  val oldFocused = state.focused
  val oldSelected = state.selected
  state.keysDrawn = keys
  state.keysCame = if (before == null) emptySet() else keys.toSet() - before.toSet()
  val focused = if (oldFocused < 0 || before == null) oldFocused.takeIf { it < keys.size } ?: -1 else refocus(keys, focusedKey, oldFocused, enabled)
  state.focused = focused
  if (oldSelected != null) {
    val now = if (before == null) oldSelected.takeIf { it < keys.size } else selectedKey?.let { keys.indexOf(it) }?.takeIf { it >= 0 }
    state.selected = when {
      now != null -> now
      selectable && selectedKey == focusedKey && focused >= 0 -> focused
      else -> null
    }
  }
}
