package j3.ui.chat

/**
 * How a heading is drawn: its [size] in the unit of the text's, whether it is [bold], whether a [rule] is drawn
 * under it, and the room [above] and [below] it.
 */
data class HeadingLook(val size: Float, val bold: Boolean, val rule: Boolean, val above: Int, val below: Int)

/**
 * How a heading of [level] is drawn in a card (the result of a check, a plan, a question, a thought) where the text
 * is [body] large: every heading is one step above the text, bold, with no rule, whatever its level. A card is no
 * page. Not [inCard], in a message of the agent's own, the headings of board `Markdown`: 22 and 17, then 15, then
 * the size of the text, bold, with no rule.
 */
fun headingLook(level: Int, inCard: Boolean, body: Float): HeadingLook? = when {
  inCard -> HeadingLook(body + 1f, bold = true, rule = false, above = 8, below = 2)
  level == 1 -> HeadingLook(22f, bold = true, rule = false, above = 0, below = 0)
  level == 2 -> HeadingLook(17f, bold = true, rule = false, above = 4, below = 0)
  level == 3 -> HeadingLook(15f, bold = true, rule = false, above = 4, below = 0)
  else -> HeadingLook(body, bold = true, rule = false, above = 2, below = 0)
}
