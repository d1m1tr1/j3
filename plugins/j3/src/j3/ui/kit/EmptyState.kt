package j3.ui.kit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import j3.ui.chat.LineIcon

/** An empty state's own sizes: its widest, and its icon. */
const val EMPTY_MAX_W = 320
const val EMPTY_ICON = 32

/**
 * An empty state, centred and 320 wide at most: a 32 [icon] in `inkMuted`, the [title] in `bodyStrong`, one
 * [sentence] in `body` `inkMuted`, and at most one default [button].
 */
@Composable
fun EmptyState(icon: List<String>, title: String, sentence: String, modifier: Modifier = Modifier, button: String? = null, onButton: () -> Unit = {}) {
  val colors = Kit.colors
  Column(modifier.widthIn(max = EMPTY_MAX_W.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
    LineIcon(icon, colors.inkMuted, size = EMPTY_ICON.toFloat())
    BasicText(title, style = Kit.type.bodyStrong.copy(color = colors.ink, textAlign = TextAlign.Center))
    BasicText(sentence, style = Kit.type.body.copy(color = colors.inkMuted, textAlign = TextAlign.Center))
    if (button != null) KitButton(button, onButton)
  }
}
