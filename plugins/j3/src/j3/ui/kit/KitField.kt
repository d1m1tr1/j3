package j3.ui.kit

import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import j3.ui.chat.LineIcon

/** What a field says of its value: nothing, an error, or a warning, each with its [message]. */
sealed interface FieldState {
  data object Normal : FieldState
  data class Error(val message: String) : FieldState
  data class Warning(val message: String) : FieldState
}

/** A field's look: its edge colour and width (1 or 2), its words, its placeholder, and the colour of its message line (null: none). */
data class FieldLook(val edge: Color, val edgeWidth: Int, val text: Color, val placeholder: Color, val message: Color?)

/** The width of a field's strong edge: focus, error, warning. */
const val FIELD_STRONG_EDGE = 2

/**
 * A field's look (bundle.css, Kit.png): a 1 px `borderStrong` edge, `inkSubtle` under the pointer; focused, the 2 px
 * `focusRing` (the edge hidden under it); an error or a warning, a 2 px `danger` or `warning` edge whether focused or
 * not, and a message line in the same colour; disabled, a `border` edge and `inkSubtle` words. Placeholder
 * `inkSubtle`, words `ink`.
 */
fun fieldLook(state: FieldState, focused: Boolean, hovered: Boolean, enabled: Boolean, colors: KitColors): FieldLook {
  if (!enabled) return FieldLook(colors.border, 1, colors.inkSubtle, colors.inkSubtle, null)
  return when (state) {
    // High Contrast takes the platform's edges, focused and not; the message keeps the state's colour, which reads.
    is FieldState.Error -> FieldLook(
      (if (focused) colors.fieldErrorFocus else colors.fieldErrorInactive) ?: colors.danger, FIELD_STRONG_EDGE, colors.ink, colors.inkSubtle, colors.danger,
    )
    is FieldState.Warning -> FieldLook(
      (if (focused) colors.fieldWarningFocus else colors.fieldWarningInactive) ?: colors.warning, FIELD_STRONG_EDGE, colors.ink, colors.inkSubtle, colors.warning,
    )
    FieldState.Normal -> when {
      focused -> FieldLook(colors.focusRing, FIELD_STRONG_EDGE, colors.ink, colors.inkSubtle, null)
      hovered -> FieldLook(colors.inkSubtle, 1, colors.ink, colors.inkSubtle, null)
      else -> FieldLook(colors.borderStrong, 1, colors.ink, colors.inkSubtle, null)
    }
  }
}

/** The icons of a field's message line: an error's and a warning's (16, line icons). */
val ERROR_ICON = listOf("M8 1.5a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13", "M8 4.5v4.5", "M8 11.2v.1")
val WARNING_ICON = listOf("M8 1.8L14.6 13.5H1.4Z", "M8 6v3.6", "M8 11.4v.1")

/** The message line's icon for [state], or null. */
fun fieldMessageIcon(state: FieldState): List<String>? = when (state) {
  is FieldState.Error -> ERROR_ICON
  is FieldState.Warning -> WARNING_ICON
  FieldState.Normal -> null
}

/**
 * A text field: `controlH` high, corner `radius-control`, padding 0 × `s2`, a 16 [icon] in `inkMuted` and the words
 * `s1_5` after it, the [placeholder] in `inkSubtle`. Under it, for an error or a warning, a line of a 16 icon and the
 * message in `secondary`, in the edge's colour; the field says the message as its error. Built on Compose's basic
 * field: Jewel's draws its own outline.
 */
@Composable
fun KitField(
  value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "", icon: List<String>? = null,
  state: FieldState = FieldState.Normal, enabled: Boolean = true, said: String = placeholder,
) {
  var held by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
  // A value that comes from outside the field (not typed in it) puts the caret at its end.
  val shown = if (held.text == value) held else TextFieldValue(value, TextRange(value.length))
  KitFieldOf(shown, { next -> held = next; if (next.text != value) onValueChange(next.text) }, modifier, placeholder, icon, state, enabled, said)
}

/** [KitField] on a value with its caret and selection. */
@Composable
private fun KitFieldOf(
  value: TextFieldValue, onValueChange: (TextFieldValue) -> Unit, modifier: Modifier, placeholder: String, icon: List<String>?,
  state: FieldState, enabled: Boolean, said: String,
) {
  val colors = Kit.colors
  val source = remember { MutableInteractionSource() }
  val isFocused by source.collectIsFocusedAsState()
  val isHovered by source.collectIsHoveredAsState()
  // Pictures force the pointer and the focus ([j3.ui.LocalShown]).
  val forced = j3.ui.LocalShown.current
  val focused = forced?.focused ?: isFocused
  val hovered = forced?.hovered ?: isHovered
  val look = fieldLook(state, focused, hovered, enabled, colors)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val message = (state as? FieldState.Error)?.message ?: (state as? FieldState.Warning)?.message
  Column(modifier, verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1)) {
    BasicTextField(
      value, onValueChange,
      Modifier.height(Kit.size.controlH.dp).hoverable(source).semantics {
        contentDescription = said
        if (message != null) error(message)
      },
      enabled = enabled, singleLine = true, interactionSource = source,
      textStyle = Kit.type.body.copy(color = look.text), cursorBrush = SolidColor(colors.ink),
      decorationBox = { field ->
        Row(
          Modifier.fillMaxHeight().border(look.edgeWidth.dp, look.edge, shape).padding(horizontal = KitSpace.dp.s2),
          horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5), verticalAlignment = Alignment.CenterVertically,
        ) {
          if (icon != null) LineIcon(icon, colors.inkMuted, size = Kit.size.icon.toFloat())
          Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.text.isEmpty() && placeholder.isNotEmpty()) BasicText(placeholder, style = Kit.type.body.copy(color = look.placeholder), maxLines = 1)
            field()
          }
        }
      },
    )
    val messageIcon = fieldMessageIcon(state)
    if (message != null && look.message != null && messageIcon != null) {
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5), verticalAlignment = Alignment.CenterVertically) {
        LineIcon(messageIcon, look.message, size = Kit.size.icon.toFloat())
        BasicText(message, style = Kit.type.secondary.copy(color = look.message))
      }
    }
  }
}
