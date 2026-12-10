package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import j3.ui.J3Palette
import j3.ui.ThemeKeys
import j3.ui.shadeColor
import j3.ui.themeColor
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/**
 * What the line of the background work says. [command] and [since] are null for more than one command: the line then
 * has no command and no time. [since] is the start of the command, in epoch milliseconds.
 */
data class LineWords(val words: String, val command: String?, val since: Long?)

/** The line for the commands that run now ([backgroundRunning]). Null for none: there is no line then. */
fun backgroundLine(running: List<BackgroundRow>): LineWords? = when (running.size) {
  0 -> null
  1 -> LineWords("Running", running[0].command, running[0].startedAt)
  else -> LineWords("Running ${running.size} commands", null, null)
}

/** What a screen reader says when the line appears. It does not have the time: the time changes each second. */
fun backgroundSpoken(line: LineWords): String = if (line.command == null) line.words else "${line.words}, ${line.command}"

/** The name of the button `Details` for a screen reader. */
const val DETAILS_NAME = "Details of the background work"

/** The name of the button `Stop` for a screen reader, for [count] commands. */
fun stopName(count: Int): String = if (count == 1) "Stop the background command" else "Stop the background commands"

/** The least width of the row, in dp, at which the line shows the command. */
const val COMMAND_MIN_DP = 360

/** Whether a row that is [rowDp] wide shows the command. In a narrower row the word, the time and the buttons stay. */
fun commandShown(rowDp: Int): Boolean = rowDp >= COMMAND_MIN_DP

/** How the button `Stop` is drawn: its [text], whether a press does something, and the [tip] that says why not. */
data class StopLook(val text: String, val enabled: Boolean, val tip: String?)

/**
 * A button that is a word, as the line and the dialog of the background work have them: 13 sp, a ground under the
 * pointer, a ring with the keyboard focus. The Tab key reaches it. Enter and Space press it. [name] is what a screen
 * reader says. A button that is not [enabled] keeps the focus and its [tip], and a press does nothing.
 */
@Composable
internal fun WordButton(text: String, name: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, tip: String? = null) {
  val source = remember { MutableInteractionSource() }
  val focused by source.collectIsFocusedAsState()
  val hovered by source.collectIsHoveredAsState()
  val focus = remember { FocusRequester() }
  val keys = remember { CopyKeys() }
  val press by rememberUpdatedState { if (enabled) onClick() }
  val shape = RoundedCornerShape(6.dp)
  val ink = if (enabled) JewelTheme.globalColors.text.normal else shadeColor(J3Palette.disabledText)
  val button: @Composable () -> Unit = {
    Text(
      text, color = ink, fontSize = 13.sp, maxLines = 1, softWrap = false,
      modifier = modifier.clip(shape)
        .then(if (hovered && enabled) Modifier.background(themeColor(ThemeKeys.HOVER, J3Palette.hover)) else Modifier)
        .then(if (focused) Modifier.border(1.dp, JewelTheme.globalColors.outlines.focused, shape) else Modifier)
        .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
        .hoverable(source)
        .onKeyEvent { event ->
          val key = copyKeyName(event.key)
          if (keys.key(event.type == KeyEventType.KeyDown, key)) press()
          key != null
        }
        .focusRequester(focus)
        .onFocusChanged { if (!it.isFocused) keys.letGo() }
        .focusable(interactionSource = source)
        // After the focus: this clears only the text below it, and the node keeps what the focus says of itself.
        .clearAndSetSemantics {
          role = Role.Button
          contentDescription = name
          if (!enabled) disabled()
          onClick { press(); true }
        }
        .pointerInput(Unit) { detectTapGestures(onTap = { focus.requestFocus(); press() }) }
        .padding(horizontal = 6.dp, vertical = 2.dp),
    )
  }
  if (tip == null) button() else Tooltip(tooltip = { Text(tip) }) { button() }
}

/**
 * The line of the background work, between the conversation and the message box, as the board `Background` draws
 * it: `[terminal] Running · <command> · 12m 04s`, and at the right `Details` and `Stop`. The time counts each second
 * while the row is drawn. The picture, the word and the command are one live region: a screen reader says
 * [backgroundSpoken] when the line appears, and says nothing for the time. In a row narrower than [COMMAND_MIN_DP]
 * the command is left out. [detailsFocus] is the focus of `Details`: the dialog gives the focus back to it.
 */
@Composable
internal fun BackgroundLineRow(line: LineWords, stop: StopLook, stopCount: Int, onDetails: () -> Unit, onStop: () -> Unit, detailsFocus: FocusRequester) {
  val dim = JewelTheme.globalColors.text.info
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  LaunchedEffect(line.since) {
    while (line.since != null) {
      now = System.currentTimeMillis()
      delay(1_000)
    }
  }
  DisableSelection {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      val command = line.command?.takeIf { commandShown(maxWidth.value.toInt()) }
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        // The words and the time take what the buttons leave. The command shrinks first.
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
          Row(
            Modifier.weight(1f, fill = false).clearAndSetSemantics {
              liveRegion = LiveRegionMode.Polite
              contentDescription = backgroundSpoken(line)
            },
            horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically,
          ) {
            Canvas(Modifier.size(14.dp)) { terminalGlyph(dim) }
            Text(line.words, color = dim, fontSize = 13.sp, maxLines = 1, softWrap = false)
            if (command != null) {
              Text("·", color = dim, fontSize = 13.sp, maxLines = 1, softWrap = false)
              Text(command, color = dim, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
          }
          line.since?.let { since ->
            Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
              Text("·", color = dim, fontSize = 13.sp, maxLines = 1, softWrap = false)
              Text(turnTime((now - since) / 1000), color = dim, fontSize = 13.sp, maxLines = 1, softWrap = false)
            }
          }
        }
        WordButton("Details", DETAILS_NAME, onDetails, Modifier.focusRequester(detailsFocus))
        WordButton(stop.text, stopName(stopCount), onStop, enabled = stop.enabled, tip = stop.tip)
      }
    }
  }
}
