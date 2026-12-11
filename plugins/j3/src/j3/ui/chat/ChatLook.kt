package j3.ui.chat

/** The sizes of the chat as the page of an answer: the column, the text, the code and the user's bubble. */
object ChatLook {
  /** The widest the chat column is, in dp. */
  const val COLUMN = 720

  /** The room between two blocks of the transcript, in dp. */
  const val BLOCK_GAP = 16

  /** The size of the text of an agent message, in sp. */
  const val BODY_SP = 15

  /** The line height of an agent message, as a multiple of the text size. */
  const val BODY_LINE = 1.7f

  /** The size of what the agent says between two steps, in sp: a note in the work log. */
  const val NOTE_SP = 13

  /** The line height of a note, as a multiple of the text size. */
  const val NOTE_LINE = 1.55f

  /** The size of code, inline and in a block, in sp. */
  const val CODE_SP = 13

  /** The corner of the user's bubble, in dp. */
  const val BUBBLE_CORNER = 18

  /** The widest the user's bubble is, in dp. */
  const val BUBBLE_MAX = 520
}

/** The widest the user's bubble is in a [column] of that width: 80 percent of it, and at most [ChatLook.BUBBLE_MAX]. */
fun bubbleMaxWidth(column: Int): Int = minOf(ChatLook.BUBBLE_MAX, column * 80 / 100)

/** The size of code in sp: [ChatLook.CODE_SP] in a message of the agent's own, the older 12 in a card, a plan and a page. */
fun codeSp(agentMessage: Boolean): Int = if (agentMessage) ChatLook.CODE_SP else 12

/** The size of the code blocks drawn inside, in sp. Only a message of the agent's own sets it to [ChatLook.CODE_SP]. */
internal val LocalCodeSp = androidx.compose.runtime.compositionLocalOf { codeSp(agentMessage = false) }
