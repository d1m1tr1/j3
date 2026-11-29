package j3.ui.chat

/**
 * How a heading is drawn: its [size] in the unit of the text's, whether it is [bold], whether a [rule] is drawn
 * under it, and the room [above] and [below] it.
 */
data class HeadingLook(val size: Float, val bold: Boolean, val rule: Boolean, val above: Int, val below: Int)

/**
 * How a heading of [level] is drawn in a card (the result of a check, a plan, a question, a thought) where the text
 * is [body] large: every heading is one step above the text, bold, with no rule, whatever its level. A card is no
 * page. Null when not [inCard]: a message of the agent's own keeps the headings of the renderer, the size of a page.
 */
fun headingLook(level: Int, inCard: Boolean, body: Float): HeadingLook? =
  if (inCard) HeadingLook(body + 1f, bold = true, rule = false, above = 8, below = 2) else null
