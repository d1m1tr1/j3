package j3.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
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
 * goes on in a second line. With [oneLine] the row keeps to one line instead: the tabs that have no room ([tabsThatFit])
 * go under a `•••` button whose menu lists them with their counts. The picked tab always stays in the row.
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
  val flow = @Composable { shown: List<Int>, flowModifier: Modifier ->
    FlowRow(flowModifier.selectableGroup().then(held), horizontalArrangement = Arrangement.spacedBy(look.gap.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
  }
  if (!oneLine) {
    said(0)
    flow(words.indices.toList(), modifier)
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
      val shown = tabsThatFit(widths, gap, constraints.maxWidth, with(density) { MORE_WIDTH.dp.roundToPx() }, picked)
      val hidden = words.indices.filter { it !in shown }
      said(hidden.size)
      flow(shown, Modifier)
      if (hidden.isNotEmpty()) MoreTabs(hidden.map { it to words[it] }, onPick, Modifier.align(Alignment.CenterEnd))
    }
  }
}

/** The width of the `•••` button of a row that keeps to one line. */
private const val MORE_WIDTH = 24

/** The `•••` button: a press opens a menu of the tabs [hidden] (their place with their word), and a pick asks for that tab. */
@Composable
private fun MoreTabs(hidden: List<Pair<Int, TabWord>>, onPick: (Int) -> Unit, modifier: Modifier) {
  val look = TABS_LOOK
  val dark = JewelTheme.isDark
  val ink = argb(tabLook(selected = false, enabled = true, dark = dark).text)
  Tooltip(tooltip = { Text("More tabs") }, modifier = modifier) {
    Box(
      Modifier.width(MORE_WIDTH.dp).padding(top = look.padY.dp, bottom = (look.padY + look.line).dp)
        .semantics { contentDescription = "More tabs" }
        .clickable(role = Role.Button, interactionSource = remember { MutableInteractionSource() }, indication = null) {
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
          val popup = selectPopup(null, group, DataContext.EMPTY_CONTEXT, showDisabled = true)
          java.awt.MouseInfo.getPointerInfo()?.location?.let { popup.show(RelativePoint(it)) }
        },
      contentAlignment = Alignment.Center,
    ) {
      Text("•••", color = ink, fontSize = look.textSize.sp, lineHeight = 18.sp, maxLines = 1, softWrap = false)
    }
  }
}
