package j3.ui.chat

/**
 * How a heading is drawn: its [size] in the unit of the text's, whether it is [bold], whether a [rule] is drawn
 * under it, and the room [above] and [below] it.
 */
data class HeadingLook(val size: Float, val bold: Boolean, val rule: Boolean, val above: Int, val below: Int)

/**
 * How a heading of [level] is drawn where the text is [body] large. In a card (the result of a check, a plan, a
 * question, a thought) every heading is one step above the text, bold, with no rule: a card is no page. Only a
 * message of the agent's has headings the size of a page, the first two with a rule under them.
 */
fun headingLook(level: Int, inCard: Boolean, body: Float): HeadingLook {
  if (inCard) return HeadingLook(body + 1f, bold = true, rule = false, above = 8, below = 2)
  val at = level.coerceIn(1, 6)
  val scale = when (at) {
    1 -> 2f
    2 -> 1.5f
    3 -> 1.25f
    4 -> 1f
    5 -> 0.875f
    else -> 0.85f
  }
  return HeadingLook(body * scale, bold = true, rule = at <= 2, above = 24, below = 16)
}
