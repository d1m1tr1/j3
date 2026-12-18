package j3.ui.chat

import j3.ui.kit.KitSpace

/**
 * How a heading is drawn: its [size] in the unit of the text's, whether it is [bold], whether a [rule] is drawn
 * under it, and the room [above] and [below] it.
 */
data class HeadingLook(val size: Float, val bold: Boolean, val rule: Boolean, val above: Int, val below: Int)

/** Cards go one step above body. All chat headings stay at the reading size, with larger gaps for levels 1–3. */
fun headingLook(level: Int, inCard: Boolean, body: Float): HeadingLook = HeadingLook(
  size = if (inCard) body + 1f else body,
  bold = true,
  rule = false,
  above = if (inCard || level <= 3) KitSpace.s2 else KitSpace.s0_5,
  below = if (inCard) KitSpace.s0_5 else 0,
)
