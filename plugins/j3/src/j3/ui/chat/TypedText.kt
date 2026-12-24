package j3.ui.chat

/**
 * Whether what stands in the message box is all the user's own writing: typed, pasted, or a suggestion they took. Only such a text
 * may go into a request of j3's for the next message (#91). A message that came back for an edit holds its review comments, and a
 * prompt, a mention or a draft that was put in is not known to be typed either. It counts by what the box saw the user do, so a way
 * that nobody thought of is not the user's.
 */
internal class TypedText {
  /** The text as the user's last change left it. */
  private var known = ""
  private var foreign = false

  /** The user changed the text from [before] to [after]. */
  fun changed(before: String, after: String) {
    // An empty box holds nothing of anybody's.
    foreign = before.isNotEmpty() && (foreign || before != known)
    known = after
  }

  /** The user took the suggestion [text], in place of all that stood there. */
  fun took(text: String) {
    foreign = false
    known = text
  }

  /** [text], which the box holds, when all of it is the user's; else null. */
  fun of(text: String): String? = text.takeIf { !foreign && it == known }
}
