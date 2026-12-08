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

  /** The size of code, inline and in a block, in sp. */
  const val CODE_SP = 13

  /** The corner of the user's bubble, in dp. */
  const val BUBBLE_CORNER = 18

  /** The widest the user's bubble is, in dp. */
  const val BUBBLE_MAX = 520
}

/** The widest the user's bubble is in a [column] of that width: 80 percent of it, and at most [ChatLook.BUBBLE_MAX]. */
fun bubbleMaxWidth(column: Int): Int = minOf(ChatLook.BUBBLE_MAX, column * 80 / 100)
