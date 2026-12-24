package j3.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace

/** The height of the field in a row (board `ThreadName`, N2). It grows with the type. */
private const val ROW_FIELD_HEIGHT = 20

/** What is typed or pasted over the length of a name is not taken; a paste of several lines is one line. */
private val nameInput = InputTransformation {
  val before = originalText
  val after = asCharSequence()
  if (after.contentEquals(before)) return@InputTransformation
  // What was picked, or the place of the caret, is what the new words stand in.
  var start = originalSelection.min
  var end = before.length - originalSelection.max
  if (after.length < start + end || !after.startsWith(before.subSequence(0, start)) || !after.endsWith(before.subSequence(before.length - end, before.length))) {
    // Another change, such as Backspace: what is new is between the parts that are alike.
    start = 0
    while (start < before.length && start < after.length && before[start] == after[start]) start++
    end = 0
    while (end < before.length - start && end < after.length - start && before[before.length - 1 - end] == after[after.length - 1 - end]) end++
  }
  val typed = after.subSequence(start, after.length - end).toString()
  val takes = nameTakes(after.length - typed.length, typed)
  if (takes != typed) {
    replace(start, after.length - end, takes)
    selection = TextRange(start + takes.length)
  }
}

/** The end of the edit of a name: it comes once, whatever comes first. */
private class NameEnd { var over = false }

/**
 * The field for the name of a thread, in the place of the title of its row. The words stand where the title stood, so its edge is a little
 * to the left of that. All of the name is picked. Enter gives it to [keep]; Esc and a click elsewhere [leave]. Its keys are its own: the
 * list around it hears none of them.
 */
@Composable
internal fun RowNameField(renaming: Renaming, keep: (String) -> Unit, leave: () -> Unit) {
  val colors = Kit.colors
  val style = Kit.type.body
  val state = remember(renaming) { TextFieldState(renaming.text, TextRange(0, renaming.text.length)) }
  val end = remember(renaming) { NameEnd() }
  val focus = remember { FocusRequester() }
  val focusManager = LocalFocusManager.current
  val onKeep by rememberUpdatedState(keep)
  val onLeave by rememberUpdatedState(leave)
  val had = remember(renaming) { booleanArrayOf(false) }
  /** [back]: the list has the focus again, on this row. */
  fun ends(back: Boolean, then: () -> Unit) {
    if (end.over) return
    end.over = true
    if (back) focusManager.moveFocus(FocusDirection.Exit)
    then()
  }
  LaunchedEffect(renaming) { focus.requestFocus() }
  // The row went, or was scrolled out of sight.
  DisposableEffect(renaming) { onDispose { ends(back = false) { onLeave() } } }
  val inset = KitSpace.dp.s1 + KitSpace.stroke
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val high = maxOf(ROW_FIELD_HEIGHT, Kit.px.body.line + KitSpace.s0_5)
  Box(
    Modifier.fillMaxWidth()
      // Higher than the line and begun before the title: nothing of the row moves for it.
      .layout { measurable, limits ->
        val out = inset.roundToPx()
        val height = high.dp.roundToPx()
        val field = measurable.measure(limits.copy(minWidth = limits.maxWidth + out, maxWidth = limits.maxWidth + out, minHeight = height, maxHeight = height))
        val line = minOf(height, limits.maxHeight)
        layout(limits.maxWidth, line) { field.place(-out, (line - height) / 2) }
      }
      .background(colors.surfaceIsland, shape).border(KitSpace.stroke, colors.focusRing, shape).padding(horizontal = inset)
      // What the field does not use is not for the list: a letter would jump, Enter would open.
      .onKeyEvent { true },
    contentAlignment = Alignment.CenterStart,
  ) {
    if (state.text.isEmpty()) BasicText(renaming.automatic, style = style.copy(color = colors.inkMuted), maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    CompositionLocalProvider(LocalTextSelectionColors provides TextSelectionColors(colors.focusRing, colors.selection)) {
      BasicTextField(
        state,
        Modifier.fillMaxWidth().focusRequester(focus)
          .onFocusChanged {
            if (it.isFocused) had[0] = true
            else if (had[0]) ends(back = false) { onLeave() }
          }
          .onPreviewKeyEvent { event ->
            val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
            if (!enter && event.key != Key.Escape) return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown) ends(back = true) { if (enter) onKeep(state.text.toString()) else onLeave() }
            true
          }
          .semantics { contentDescription = renameWord("rename.field.a11y") },
        inputTransformation = nameInput, lineLimits = TextFieldLineLimits.SingleLine, textStyle = style.copy(color = colors.ink), cursorBrush = SolidColor(colors.ink),
      )
    }
  }
}
