package j3.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import j3.ui.kit.GalleryIcons
import j3.ui.kit.IconButton
import j3.ui.kit.IconButtonSize
import j3.ui.kit.Kit
import j3.ui.kit.KitMenu
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitTooltip
import j3.ui.kit.MenuItem
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitTabLook

/** For a dev run: the rows of tabs that are drawn now, by their name, each word with ` *` after the picked one. */
internal object TabsSeen {
  val at = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
}

/**
 * j3's row of tabs for Compose parts, drawn from [TABS_LOOK] and [tabLook] as [J3Tabs] is for Swing parts: plain
 * words, a line under the one at [picked], a count dim beside its word; no ground and no outline. The row is one
 * stop of the Tab key, and the arrows, Home and End ask for the tab beside ([tabMove]); with [keys] false it takes
 * no keyboard at all, for a row whose keys are another part's (the palette's field). A row too long for its place
 * goes on in a second line. With [oneLine] the row keeps to one line instead.
 * The tabs that have no room ([tabsThatFit]) go under a `•••` button in its own slot at the right edge.
 * Its menu lists them in their order, with their counts. The picked tab always stays in the row. In a row too narrow
 * for the first tab, the picked tab and the button, the first tab goes into the menu too. A row too narrow for the
 * picked tab and the button is clipped at its right edge. It never wraps.
 * [name] is what a dev run knows the row by.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TabsRow(words: List<TabWord>, picked: Int, onPick: (Int) -> Unit, modifier: Modifier = Modifier, keys: Boolean = true, name: String = "", oneLine: Boolean = false) {
  val colors = Kit.colors
  val type = Kit.type
  val look = TABS_LOOK
  val source = remember { MutableInteractionSource() }
  val focused by source.collectIsFocusedAsState()
  // A press of the mouse gave the row the keyboard: no ring until a key is used or the row is left.
  var byPointer by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
  androidx.compose.runtime.LaunchedEffect(focused) { if (!focused) byPointer = false }
  // What a dev run reads: every tab, and ` +N` for N tabs under the button.
  @Composable fun said(hidden: Int) {
    if (name.isEmpty()) return
    val said = words.mapIndexed { index, word -> word.label + (word.countShown()?.let { " $it" } ?: "") + if (index == picked) " *" else "" } + listOfNotNull(if (hidden > 0) " +$hidden" else null)
    androidx.compose.runtime.DisposableEffect(name, said) {
      TabsSeen.at[name] = said
      onDispose { TabsSeen.at.remove(name) }
    }
  }
  val held = if (!keys) Modifier else Modifier
    .onPreviewKeyEvent { event ->
      // A key with a modifier is another key: it goes on to whoever takes it.
      if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isMetaPressed || event.isAltPressed || event.isShiftPressed) return@onPreviewKeyEvent false
      byPointer = false
      val key = when (event.key) {
        Key.DirectionLeft, Key.DirectionUp -> TabKey.PREVIOUS
        Key.DirectionRight, Key.DirectionDown -> TabKey.NEXT
        Key.MoveHome -> TabKey.FIRST
        Key.MoveEnd -> TabKey.LAST
        else -> return@onPreviewKeyEvent false
      }
      val next = tabMove(picked, words.map { it.enabled }, key)
      if (next >= 0 && next != picked) onPick(next)
      true
    }
    .pointerInput(Unit) {
      awaitPointerEventScope {
        while (true) {
          val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
          if (event.type == androidx.compose.ui.input.pointer.PointerEventType.Press) byPointer = true
        }
      }
    }
    .focusable(interactionSource = source)
  val tabs = @Composable { shown: List<Int> ->
      for (index in shown) {
        val word = words[index]
        val on = index == picked
        val tab = kitTabLook(on && word.enabled, colors)
        val labelInk = if (word.enabled) tab.ink else colors.inkSubtle
        val countInk = if (word.enabled) colors.inkMuted else colors.inkSubtle
        val body = @Composable {
          Row(
            Modifier
              .kitFocusRing(tabRing(focused, byPointer) && index == picked.coerceAtLeast(0), RoundedCornerShape(KitRadius.dp.control), TAB_RING.offset)
              .drawBehind {
                tab.underline?.let { color ->
                  val tall = look.line.dp.toPx()
                  drawRect(color, androidx.compose.ui.geometry.Offset(0f, size.height - tall), androidx.compose.ui.geometry.Size(size.width, tall))
                }
              }
              // The row is the one stop of the Tab key, not each word of it.
              .focusProperties { canFocus = false }
              .selectable(selected = on, enabled = word.enabled, role = Role.Tab, interactionSource = remember { MutableInteractionSource() }, indication = null) { if (!on) onPick(index) }
              .semantics { contentDescription = tabName(word) }
              .padding(top = look.padY.dp, bottom = (look.padY + look.line).dp),
            horizontalArrangement = Arrangement.spacedBy(look.countGap.dp),
          ) {
            BasicText(word.label, Modifier.alignByBaseline(), style = type.body.copy(color = labelInk), maxLines = 1, softWrap = false)
            word.countShown()?.let {
              BasicText(it, Modifier.alignByBaseline(), style = type.secondaryTnum.copy(color = countInk), maxLines = 1, softWrap = false)
            }
          }
        }
        val tip = word.tip
        if (tip != null) KitTooltip(tip, content = body) else body()
      }
  }
  if (!oneLine) {
    said(0)
    FlowRow(modifier.selectableGroup().then(held), horizontalArrangement = Arrangement.spacedBy(look.gap.dp), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5)) { tabs(words.indices.toList()) }
  } else {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
      val density = androidx.compose.ui.platform.LocalDensity.current
      // The same styles the row draws with, so no word is wrapped or cut.
      val widths = remember(words, density, type, measurer) {
        words.map { word ->
          val label = measurer.measure(word.label, type.body, maxLines = 1, softWrap = false).size.width
          val count = word.countShown()?.let { measurer.measure(it, type.secondaryTnum, maxLines = 1, softWrap = false).size.width + with(density) { look.countGap.dp.roundToPx() } } ?: 0
          label + count
        }
      }
      val gap = with(density) { look.gap.dp.roundToPx() }
      val bounded = constraints.hasBoundedWidth
      // Without a bound every tab is drawn and no button is needed.
      val shown = if (bounded) tabsThatFit(widths, gap, constraints.maxWidth, with(density) { IconButtonSize.Header.px.dp.roundToPx() }, picked) else words.indices.toList()
      val hidden = words.indices.filter { it !in shown }
      said(hidden.size)
      val needed = shown.sumOf { widths[it] } + gap * (shown.size - 1).coerceAtLeast(0)
      val slot = if (hidden.isEmpty()) 0 else with(density) { IconButtonSize.Header.px.dp.roundToPx() }
      // The ring of a tab stands outside it: only a row too wide for its place is clipped.
      val clip = bounded && needed > constraints.maxWidth - slot
      Row(if (bounded) Modifier.fillMaxWidth() else Modifier, verticalAlignment = Alignment.Top) {
        Box(Modifier.weight(1f, fill = bounded).then(if (clip) Modifier.clipToBounds() else Modifier)) {
          Row(
            Modifier.wrapContentWidth(Alignment.Start, unbounded = true).selectableGroup().then(held),
            horizontalArrangement = Arrangement.spacedBy(look.gap.dp),
          ) { tabs(shown) }
        }
        if (hidden.isNotEmpty()) MoreTabs(hidden.map { it to words[it] }, onPick)
      }
    }
  }
}

/** Hidden tabs keep their order, counts and enabled states in the menu. */
@Composable
private fun MoreTabs(hidden: List<Pair<Int, TabWord>>, onPick: (Int) -> Unit) {
  var open by remember { mutableStateOf(false) }
  val trigger = remember { FocusRequester() }
  val height = with(androidx.compose.ui.platform.LocalDensity.current) { IconButtonSize.Header.px.dp.roundToPx() }
  Box {
    IconButton(GalleryIcons.more, "More tabs", { open = true }, Modifier.focusRequester(trigger))
    if (open) {
      val close: () -> Unit = {
        open = false
        trigger.requestFocus()
      }
      Popup(alignment = Alignment.TopEnd, offset = IntOffset(0, height), onDismissRequest = close, properties = PopupProperties(focusable = true)) {
        val items = hidden.map { (index, word) ->
          val label = word.label + (word.countShown()?.let { " $it" } ?: "")
          MenuItem(label, enabled = word.enabled) { onPick(index) }
        }
        KitMenu(listOf(items), close)
      }
    }
  }
}
