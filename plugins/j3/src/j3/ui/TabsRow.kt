package j3.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.ui.awt.RelativePoint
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import androidx.compose.ui.unit.sp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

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
  val dark = JewelTheme.isDark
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
        val tab = tabLook(selected = on, enabled = word.enabled, dark = dark)
        val line = tab.line
        val ring = argb(if (dark) J3Palette.link.dark else J3Palette.link.light)
        val body = @Composable {
          Row(
            Modifier
              // The keyboard reached the row: a thin ring a little away from the picked word. A click leaves none.
              .then(if (tabRing(focused, byPointer) && index == picked.coerceAtLeast(0)) Modifier.drawBehind {
                val away = TAB_RING.offset.dp.toPx()
                drawRoundRect(
                  ring, topLeft = Offset(-away, -away), size = Size(size.width + 2 * away, size.height + 2 * away),
                  cornerRadius = androidx.compose.ui.geometry.CornerRadius(TAB_RING.corner.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(TAB_RING.width.dp.toPx()),
                )
              } else Modifier)
              .drawBehind {
                if (line != null) {
                  val tall = look.line.dp.toPx()
                  drawRect(argb(line), topLeft = Offset(0f, size.height - tall), size = Size(size.width, tall))
                }
              }
              // The row is the one stop of the Tab key, not each word of it.
              .focusProperties { canFocus = false }
              .selectable(selected = on, enabled = word.enabled, role = Role.Tab, interactionSource = remember { MutableInteractionSource() }, indication = null) { if (!on) onPick(index) }
              .semantics { contentDescription = tabName(word) }
              .padding(top = look.padY.dp, bottom = (look.padY + look.line).dp),
            horizontalArrangement = Arrangement.spacedBy(look.countGap.dp),
          ) {
            Text(word.label, color = argb(tab.text), fontSize = look.textSize.sp, lineHeight = 18.sp, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
            word.countShown()?.let { Text(it, color = argb(tab.count), fontSize = look.countSize.sp, lineHeight = 18.sp, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline()) }
          }
        }
        val tip = word.tip
        if (tip != null) Tooltip(tooltip = { Text(tip) }) { body() } else body()
      }
  }
  if (!oneLine) {
    said(0)
    FlowRow(modifier.selectableGroup().then(held), horizontalArrangement = Arrangement.spacedBy(look.gap.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { tabs(words.indices.toList()) }
  } else {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val base = JewelTheme.defaultTextStyle
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
      val density = androidx.compose.ui.platform.LocalDensity.current
      // The same styles the row draws with, so no word is wrapped or cut.
      val widths = remember(words, density, base) {
        words.map { word ->
          val label = measurer.measure(word.label, base.copy(fontSize = look.textSize.sp, lineHeight = 18.sp), maxLines = 1, softWrap = false).size.width
          val count = word.countShown()?.let { measurer.measure(it, base.copy(fontSize = look.countSize.sp, lineHeight = 18.sp), maxLines = 1, softWrap = false).size.width + with(density) { look.countGap.dp.roundToPx() } } ?: 0
          label + count
        }
      }
      val gap = with(density) { look.gap.dp.roundToPx() }
      val bounded = constraints.hasBoundedWidth
      // Without a bound every tab is drawn and no button is needed.
      val shown = if (bounded) tabsThatFit(widths, gap, constraints.maxWidth, with(density) { MORE_WIDTH.dp.roundToPx() }, picked) else words.indices.toList()
      val hidden = words.indices.filter { it !in shown }
      said(hidden.size)
      val needed = shown.sumOf { widths[it] } + gap * (shown.size - 1).coerceAtLeast(0)
      val slot = if (hidden.isEmpty()) 0 else with(density) { MORE_WIDTH.dp.roundToPx() }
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

/** The width of the `•••` button of a row that keeps to one line. */
private const val MORE_WIDTH = 24

/**
 * The `•••` button, [MORE_WIDTH] wide: a press, Enter or Space opens a menu of the tabs [hidden] (their place with their word)
 * under it, and a pick asks for that tab. It has a ring when the keyboard reached it.
 */
@Composable
private fun MoreTabs(hidden: List<Pair<Int, TabWord>>, onPick: (Int) -> Unit) {
  val look = TABS_LOOK
  val dark = JewelTheme.isDark
  val ink = argb(tabLook(selected = false, enabled = true, dark = dark).text)
  val ring = argb(if (dark) J3Palette.link.dark else J3Palette.link.light)
  val host = LocalHostPanel.current
  var bounds by remember { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
  val source = remember { MutableInteractionSource() }
  val focused by source.collectIsFocusedAsState()
  var byPointer by remember { androidx.compose.runtime.mutableStateOf(false) }
  androidx.compose.runtime.LaunchedEffect(focused) { if (!focused) byPointer = false }
  Tooltip(tooltip = { Text("More tabs") }) {
    Box(
      Modifier.width(MORE_WIDTH.dp)
        .onGloballyPositioned { bounds = it.boundsInRoot() }
        .pointerInput(Unit) {
          awaitPointerEventScope {
            while (true) {
              val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
              if (event.type == androidx.compose.ui.input.pointer.PointerEventType.Press) byPointer = true
            }
          }
        }
        .onPreviewKeyEvent { byPointer = false; false }
        .drawBehind {
          if (tabRing(focused, byPointer)) {
            val away = TAB_RING.offset.dp.toPx()
            drawRoundRect(
              ring, topLeft = Offset(-away, -away), size = Size(size.width + 2 * away, size.height + 2 * away),
              cornerRadius = androidx.compose.ui.geometry.CornerRadius(TAB_RING.corner.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(TAB_RING.width.dp.toPx()),
            )
          }
        }
        .semantics { contentDescription = "More tabs" }
        .clickable(role = Role.Button, interactionSource = source, indication = null) {
          val anchor = host()?.takeIf { it.isShowing } ?: return@clickable
          val at = bounds?.let { com.intellij.ui.scale.JBUIScale.sysScale(anchor).let { scale -> java.awt.Point(hostCoordinate(it.left, scale), hostCoordinate(it.bottom, scale)) } } ?: java.awt.Point(0, 0)
          val group = DefaultActionGroup()
          for ((place, word) in hidden) group.add(object : DumbAwareToggleAction(word.label + (word.countShown()?.let { " $it" } ?: "")) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
              super.update(e)
              e.presentation.isEnabled = word.enabled
            }
            override fun isSelected(e: AnActionEvent) = false
            override fun setSelected(e: AnActionEvent, state: Boolean) = onPick(place)
          })
          selectPopup(null, group, com.intellij.ide.DataManager.getInstance().getDataContext(anchor), showDisabled = true).show(RelativePoint(anchor, at))
        }
        .padding(top = look.padY.dp, bottom = (look.padY + look.line).dp),
      contentAlignment = Alignment.Center,
    ) {
      Text("•••", color = ink, fontSize = look.textSize.sp, lineHeight = 18.sp, maxLines = 1, softWrap = false)
    }
  }
}
