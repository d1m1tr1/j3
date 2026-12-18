package j3.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import j3.ui.kit.Kit
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.kitColor
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/** For a dev run: the selects that are open now, by their name, with the row that is chosen. */
internal object SelectsSeen {
  val open = java.util.concurrent.ConcurrentHashMap<String, Int>()
}

/** For a dev run: the name of the select that opens its list when it is first drawn; null for none. */
object SelectsDev {
  val open = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}

/**
 * j3's select for Compose parts, drawn from [selectLook] as [J3ComboBox] is for Swing parts: a field with the
 * [items]' label at [selected], a chevron at the end, and a rounded list under it at the field's width or wider.
 * Arrow keys, Home and End move, typing finds a row, Enter picks, Esc closes. [placeholder] stands in the field
 * when nothing is chosen. [name] is the tooltip-free name a dev run knows it by.
 */
@Composable
fun J3Select(
  items: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier,
  enabled: Boolean = true, placeholder: String? = null, name: String = "",
  /** A line is drawn before the row of this index: what follows it is of another kind. */
  lineBefore: Int = -1,
  /** What the field says in place of the chosen row's label; null for the label. */
  fieldText: String? = null,
  /** The field and its rows in the monospaced face: names of branches. */
  mono: Boolean = false,
) {
  // One choice, or none, is plain text: not a select, and not a disabled one ([choiceControl]).
  if (choiceControl(items.size, grows = true, fits = false) == Control.TEXT) {
    Text(items.firstOrNull() ?: placeholder.orEmpty(), style = if (mono) Kit.type.code else Kit.type.body,
         color = argb(selectLook(false, false, enabled, items.isEmpty(), JewelTheme.isDark).text), maxLines = 1,
         overflow = TextOverflow.Ellipsis, modifier = modifier)
    return
  }
  val dark = JewelTheme.isDark
  val interaction = remember { MutableInteractionSource() }
  val focused by interaction.collectIsFocusedAsState()
  var open by remember { mutableStateOf(false) }
  // A dev run asks a select by its name to open its list, as a click would.
  if (name.isNotEmpty()) androidx.compose.runtime.LaunchedEffect(name) { SelectsDev.open.collect { if (it == name && enabled) open = true } }
  var closedAt by remember { mutableLongStateOf(0L) }
  var fieldWidth by remember { mutableIntStateOf(0) }
  // The row the list opens at: where the key that opened it asks ([rowOnOpen], [rowOnTyped]). A click opens at the chosen row.
  var openAt by remember { mutableIntStateOf(-1) }
  // The letter that opened the list, and when: a letter typed soon after goes on with the same word ([typedWord]).
  var openTyped by remember { mutableStateOf("") }
  var openTypedAt by remember { mutableLongStateOf(0L) }
  val showsPlaceholder = selected !in items.indices
  val look = selectLook(focused = focused, open = open, enabled = enabled, placeholder = showsPlaceholder, dark = dark)
  fun close() {
    closedAt = System.currentTimeMillis()
    open = false
    SelectsSeen.open.remove(name)
  }
  fun toggle() {
    // A click on the field while the list is open first closes it as a click outside; it must not open it again.
    if (!enabled) return
    if (!open && System.currentTimeMillis() - closedAt > 250) open = true
  }
  // A select that is turned off while its list is open closes the list: nothing in it can be picked any more.
  if (open && !enabled) open = false
  if (open) androidx.compose.runtime.DisposableEffect(name) {
    SelectsSeen.open[name] = selected
    onDispose { SelectsSeen.open.remove(name) }
  }
  Box {
    Row(
      modifier
        .selectField(look)
        .onSizeChanged { fieldWidth = it.width }
        // Before the one focus target, which `clickable` makes: the keys of the focused field reach this handler.
        .onPreviewKeyEvent { event ->
          if (!enabled || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
          // Every key of a closed select opens the list; nothing is picked before Enter in the list.
          val key = when (event.key) {
            Key.Enter, Key.Spacebar -> ClosedKey.OPEN
            Key.DirectionDown -> ClosedKey.DOWN
            Key.DirectionUp -> ClosedKey.UP
            Key.MoveHome -> ClosedKey.HOME
            Key.MoveEnd -> ClosedKey.END
            else -> null
          }
          val typed = event.utf16CodePoint.takeIf { key == null && !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && Character.isLetterOrDigit(it) }
          when {
            key != null -> { if (!open) { openAt = rowOnOpen(selected, items.size, key); openTyped = "" }; toggle(); true }
            typed != null && !open -> {
              openAt = rowOnTyped(items, typed.toChar(), selected)
              openTyped = typed.toChar().toString()
              openTypedAt = System.currentTimeMillis()
              toggle()
              true
            }
            else -> false
          }
        }
        .clickable(enabled = enabled, interactionSource = interaction, indication = null) { openAt = -1; openTyped = ""; toggle() }
        .padding(start = look.padding.start.dp, end = look.padding.end.dp, top = look.padding.vertical.dp, bottom = look.padding.vertical.dp),
      // The value, and the chevron right after it: a select has no outline for the chevron to stand at the end of.
      horizontalArrangement = Arrangement.spacedBy(CHEVRON_GAP.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(fieldText ?: items.getOrNull(selected) ?: placeholder.orEmpty(), color = argb(look.text), maxLines = 1,
           style = if (mono) Kit.type.code else Kit.type.body,
           overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
      Chevron(argb(look.chevron))
    }
    if (open) SelectList(items, selected, look.list, fieldWidth, startAt = openAt.takeIf { it in items.indices } ?: selected, startTyped = openTyped, startTypedAt = openTypedAt, lineBefore = lineBefore, onPick = { index -> close(); if (index != selected) onSelect(index) }, onClose = { close() })
  }
}

/** Between the value of a select and its chevron, in px at 100 %. */
internal const val CHEVRON_GAP = KitSpace.s1

/** `0xRRGGBB` as an opaque colour. */
internal fun argb(rgb: Int): Color = kitColor(rgb)

/** The ground and the line of a select's field; with keyboard focus the 2 px accent ring in place of the line. */
internal fun Modifier.selectField(look: SelectLook): Modifier {
  val shape = RoundedCornerShape(look.radius.dp)
  val ring = look.ring
  val edge = ring ?: look.line
  return (look.ground?.let { background(argb(it), shape) } ?: this).let { if (edge != null) it.border(if (ring != null) look.ringWidth.dp else look.lineWidth.dp, argb(edge), shape) else it }
}

/**
 * A field as [J3Select] draws it, in a state that is given, not lived: for the states sheet, where nothing has the
 * keyboard and no list is open.
 */
@Composable
internal fun SelectFieldShown(text: String, look: SelectLook, modifier: Modifier = Modifier) {
  Row(
    modifier.selectField(look).padding(start = look.padding.start.dp, end = look.padding.end.dp, top = look.padding.vertical.dp, bottom = look.padding.vertical.dp),
    horizontalArrangement = Arrangement.spacedBy(CHEVRON_GAP.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text, style = Kit.type.body, color = argb(look.text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    Chevron(argb(look.chevron))
  }
}

/** The tick of the chosen row of a list: a 2.6 px stroke on a 24 px grid with round ends. */
@Composable
internal fun Tick(color: Color) {
  Canvas(Modifier.size(KitSizes.ICON.dp)) {
    val stroke = size.width * 2.6f / 24f
    val unit = size.width / 24f
    drawLine(color, Offset(5 * unit, 12.5f * unit), Offset(10 * unit, 17.5f * unit), stroke, StrokeCap.Round)
    drawLine(color, Offset(10 * unit, 17.5f * unit), Offset(19.5f * unit, 7 * unit), stroke, StrokeCap.Round)
  }
}

/** The chevron of a select: a 2.6 px stroke on a 24 px grid with round ends, as the board draws it. */
@Composable
internal fun Chevron(color: Color) {
  Canvas(Modifier.size(KitSizes.ICON.dp)) {
    val stroke = size.width * 2.6f / 24f
    val unit = size.width / 24f
    drawLine(color, Offset(6 * unit, 9 * unit), Offset(12 * unit, 15 * unit), stroke, StrokeCap.Round)
    drawLine(color, Offset(12 * unit, 15 * unit), Offset(18 * unit, 9 * unit), stroke, StrokeCap.Round)
  }
}

/** Under the field when the list fits there, above it otherwise; at the field's start, inside the window. */
private object UnderField : PopupPositionProvider {
  override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
    val (x, y) = j3.ui.chat.pickerPosition(anchorBounds.left, anchorBounds.top, anchorBounds.bottom, popupContentSize.width, popupContentSize.height, windowSize.width, windowSize.height)
    return IntOffset(x, y)
  }
}

/** The list of a select: rows with rounded corners in a rounded popup, the chosen row with a tick at its end ([listRowLook]). */
@Composable
internal fun SelectList(
  items: List<String>, selected: Int, list: SelectList, fieldWidth: Int, startAt: Int = selected,
  /** What was typed on the closed select to open this list, and when: the word goes on from it. */
  startTyped: String = "", startTypedAt: Long = 0L, lineBefore: Int = -1,
  onPick: (Int) -> Unit, onClose: () -> Unit,
) {
  var at by remember { mutableIntStateOf(startAt) }
  var typed by remember { mutableStateOf(startTyped) }
  var typedAt by remember { mutableLongStateOf(startTypedAt) }
  val focus = remember { FocusRequester() }
  val minWidth = with(LocalDensity.current) { fieldWidth.toDp() }
  Popup(
    popupPositionProvider = UnderField, onDismissRequest = onClose, properties = PopupProperties(focusable = true),
    onPreviewKeyEvent = { event ->
      if (event.type != KeyEventType.KeyDown) return@Popup event.key == Key.Escape
      when (event.key) {
        Key.Escape -> { onClose(); true }
        Key.DirectionUp -> { at = listMove(at, items.size, ListKey.UP); true }
        Key.DirectionDown -> { at = listMove(at, items.size, ListKey.DOWN); true }
        Key.MoveHome -> { at = listMove(at, items.size, ListKey.HOME); true }
        Key.MoveEnd -> { at = listMove(at, items.size, ListKey.END); true }
        Key.Enter -> { if (at in items.indices) onPick(at); true }
        else -> {
          val point = event.utf16CodePoint
          if (point <= ' '.code) return@Popup false
          val now = System.currentTimeMillis()
          // Letters typed close together make one word to find; a pause starts a new one.
          typed = typedWord(typed, typedAt, point.toChar(), now)
          typedAt = now
          // As on the closed select: the words of a row begin after its indent.
          typeToFind(items.map { it.trimStart() }, typed, if (typed.length > 1) at - 1 else at).takeIf { it >= 0 }?.let { at = it }
          true
        }
      }
    },
  ) {
    CloseWhenAppLeft(onClose)
    // The pointer moves the keys' row: one row is filled, never one for the keys and another for the pointer.
    SelectRows(items, selected, at, list, Modifier.widthIn(min = minWidth).focusRequester(focus).focusable(), lineBefore, onPick, onOver = { at = it })
    androidx.compose.runtime.LaunchedEffect(Unit) { focus.requestFocus() }
  }
}

/** The rows of a select's list in their rounded box: the row [at] and the one under the pointer filled, the chosen row with a tick at its end. */
@Composable
internal fun SelectRows(items: List<String>, selected: Int, at: Int, list: SelectList, modifier: Modifier = Modifier, lineBefore: Int = -1, onPick: (Int) -> Unit = {}, onOver: (Int) -> Unit = {}) {
  val shape = RoundedCornerShape(list.radius.dp)
  Column(
    // As wide as its longest row, and never narrower than the field ([popupWidth]).
    modifier.width(androidx.compose.foundation.layout.IntrinsicSize.Max).heightIn(max = (Kit.size.controlH * 10).dp).background(argb(list.ground), shape).border(KitSpace.stroke, argb(list.line), shape).padding(list.padding.dp)
      .verticalScroll(rememberScrollState()),
  ) {
    for ((index, label) in items.withIndex()) {
      // What follows is of another kind: a line, as a separator of a popup.
      if (index == lineBefore && index > 0) Box(Modifier.fillMaxWidth().padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1).height(KitSpace.stroke).background(argb(list.line)))
      // The row the keys moved to, and the chosen row when the list opens, are scrolled into sight.
      val sight = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
      if (index == at) androidx.compose.runtime.LaunchedEffect(at) { sight.bringIntoView() }
      val hover = remember { MutableInteractionSource() }
      val over by hover.collectIsHoveredAsState()
      if (over) androidx.compose.runtime.LaunchedEffect(index) { onOver(index) }
      val row = listRowLook(chosen = index == selected, under = index == at, list)
      // The chosen row has a tick at its end; only the row under the keys or the pointer is filled.
      Row(
        Modifier.fillMaxWidth()
          .then(row.ground?.let { Modifier.background(argb(it), RoundedCornerShape(list.rowRadius.dp)) } ?: Modifier)
          .bringIntoViewRequester(sight).hoverable(hover).clickable { onPick(index) }
          .semantics { this.selected = index == selected }.heightIn(min = Kit.size.row1.dp).padding(horizontal = KitSpace.dp.s2),
        horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s3), verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(label, style = Kit.type.body, color = argb(row.text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (index == selected) Tick(argb(row.text))
      }
    }
  }
}

