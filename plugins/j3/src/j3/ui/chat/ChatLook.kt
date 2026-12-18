package j3.ui.chat

import androidx.compose.ui.text.TextStyle
import j3.ui.kit.KitTextStyles

/** Width limits of the conversation, in dp. */
object ChatLook {
  const val COLUMN = 720
  const val BUBBLE_MAX = 520
}

/** The widest the user's bubble is in a [column] of that width: 80 percent of it, and at most [ChatLook.BUBBLE_MAX]. */
fun bubbleMaxWidth(column: Int): Int = minOf(ChatLook.BUBBLE_MAX, column * 80 / 100)

/** Notes between steps and the text in a card use body type. An answer reads at the same size as the user's message. */
internal fun KitTextStyles.markdownText(inCard: Boolean): TextStyle = if (inCard) body else chat
