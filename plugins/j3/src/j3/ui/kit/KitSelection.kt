package j3.ui.kit

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString

/** The selection of the [KitSelectionContainer] around the content; null outside of one. */
private val LocalSelection = compositionLocalOf<SelectionState?> { null }

/** The annotation that says which row a text is of. */
private const val ROW_OF_TEXT = "j3.row"

/**
 * A container whose texts can be selected, and whose rows can tell that their own text is ([rowSelected]). A selected
 * part of a text keeps the annotations of the text, so a row that draws its words with [rowText] finds its key in the
 * selection, also beside a row with the same words and after a scroll.
 */
@Composable
fun KitSelectionContainer(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  val selection = rememberSelectionState()
  CompositionLocalProvider(LocalSelection provides selection) { SelectionContainer(selection, modifier, content) }
}

/** [text] as a text of the row [key], for [rowSelected]. */
fun rowText(key: String, text: String): AnnotatedString = rowText(key, AnnotatedString(text))

/** [text] with its own styles as a text of the row [key]. */
fun rowText(key: String, text: AnnotatedString): AnnotatedString = buildAnnotatedString {
  pushStringAnnotation(ROW_OF_TEXT, key)
  append(text)
  pop()
}

/** Whether a part of a text of the row [key] ([rowText]) is selected. The caller recomposes only when the answer changes. */
@Composable
fun rowSelected(key: String): Boolean {
  val selection = LocalSelection.current ?: return false
  val selected by remember(selection, key) {
    derivedStateOf { selection.selectedTexts.any { part -> part.isNotEmpty() && part.getStringAnnotations(ROW_OF_TEXT, 0, part.length).any { it.item == key } } }
  }
  return selected
}
