package j3.ui.kit

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import j3.ui.TabKey
import j3.ui.TabsSeen
import j3.ui.tabMove
import j3.ui.tabsThatFit

/** A single strip with the current tab in view. The menu and the arrow keys use indexes in the complete list. */
@Composable
fun OverflowIslandTabs(
  tabs: List<IslandTab>, chosen: Int, onChoose: (Int) -> Unit, modifier: Modifier = Modifier, name: String = "",
) {
  if (tabs.isEmpty()) return
  val measure = rememberTextMeasurer()
  val density = LocalDensity.current
  val styles = Kit.type
  val widths = remember(tabs, measure, styles, density) {
    tabs.map { tab ->
      val count = tab.count?.let {
        measure.measure(it.toString(), styles.secondaryTnum).size.width + with(density) { KitSpace.dp.s1.roundToPx() }
      } ?: 0
      measure.measure(tab.label, styles.body).size.width + count
    }
  }
  val border = Kit.colors.border
  val strip = remember { FocusRequester() }
  BoxWithConstraints(
    modifier.fillMaxWidth().drawBehind {
      val stroke = KitSpace.stroke.toPx()
      val y = size.height - stroke / 2
      drawLine(border, Offset(0f, y), Offset(size.width, y), stroke)
    }.padding(horizontal = KitSpace.dp.s3),
  ) {
    val gap = with(density) { KitSpace.dp.s4.roundToPx() }
    val more = with(density) { IconButtonSize.Header.px.dp.roundToPx() }
    val shown = tabsThatFit(widths, gap, constraints.maxWidth, more, chosen)
    val hidden = tabs.indices.filterNot(shown::contains)
    if (name.isNotEmpty()) {
      DisposableEffect(name, tabs, chosen, hidden.size) {
        val words = tabs.mapIndexed { i, tab ->
          tab.label + (tab.count?.let { " $it" } ?: "") + if (i == chosen) " *" else ""
        } + listOfNotNull(" +${hidden.size}".takeIf { hidden.isNotEmpty() })
        TabsSeen.at[name] = words
        onDispose { TabsSeen.at.remove(name, words) }
      }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      val needed = shown.sumOf { widths[it] } + gap * (shown.size - 1)
      val clip = needed > this@BoxWithConstraints.constraints.maxWidth - if (hidden.isEmpty()) 0 else more
      Box(Modifier.weight(1f).then(if (clip) Modifier.clipToBounds() else Modifier)) {
        IslandTabs(
          shown.map(tabs::get), shown.indexOf(chosen), { onChoose(shown[it]) },
          Modifier.wrapContentWidth(Alignment.Start, unbounded = true).focusRequester(strip).onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isMetaPressed ||
                event.isShiftPressed || event.isAltPressed) return@onPreviewKeyEvent false
            val move = when (event.key) {
              Key.DirectionLeft, Key.DirectionUp -> TabKey.PREVIOUS
              Key.DirectionRight, Key.DirectionDown -> TabKey.NEXT
              Key.MoveHome -> TabKey.FIRST
              Key.MoveEnd -> TabKey.LAST
              else -> return@onPreviewKeyEvent false
            }
            val next = tabMove(chosen, tabs.map { true }, move)
            if (next != chosen) onChoose(next)
            true
          },
        )
      }
      if (hidden.isNotEmpty()) {
        var open by remember { mutableStateOf(false) }
        Box {
          IconButton(GalleryIcons.more, "More tabs", { open = true })
          if (open) {
            val close: () -> Unit = {
              open = false
              strip.requestFocus()
            }
            Popup(alignment = Alignment.TopEnd, offset = androidx.compose.ui.unit.IntOffset(0, more),
                  onDismissRequest = close, properties = PopupProperties(focusable = true)) {
              val items = hidden.map { index ->
                val tab = tabs[index]
                MenuItem(tab.label + (tab.count?.let { " $it" } ?: "")) { onChoose(index) }
              }
              KitMenu(listOf(items), close)
            }
          }
        }
      }
    }
  }
}
