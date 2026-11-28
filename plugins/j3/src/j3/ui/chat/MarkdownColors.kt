package j3.ui.chat

/** The colours of a block quote in a message, as `0xRRGGBB`: its text, and the bar at its left. */
data class QuoteColors(val text: Int, val bar: Int)

/**
 * [QuoteColors] of the theme: the dim text of the boards and the stronger line colour. The renderer's own are those
 * of a light page, which nearly vanish on the dark ground of a panel.
 */
fun quoteColors(dark: Boolean): QuoteColors =
  if (dark) QuoteColors(j3.ui.J3Palette.soft.dark, j3.ui.J3Palette.strongLine.dark) else QuoteColors(j3.ui.J3Palette.soft.light, j3.ui.J3Palette.strongLine.light)

/**
 * How well a colour is told from another, both as `0xRRGGBB`: the contrast ratio of the guidelines for readable
 * text, from 1 (the same) to 21 (black on white). Text wants 4.5 at least.
 */
fun contrast(a: Int, b: Int): Double {
  fun channel(value: Int): Double {
    val part = value / 255.0
    return if (part <= 0.03928) part / 12.92 else Math.pow((part + 0.055) / 1.055, 2.4)
  }
  fun luminance(rgb: Int) = 0.2126 * channel(rgb shr 16 and 0xFF) + 0.7152 * channel(rgb shr 8 and 0xFF) + 0.0722 * channel(rgb and 0xFF)
  val light = maxOf(luminance(a), luminance(b))
  val dark = minOf(luminance(a), luminance(b))
  return (light + 0.05) / (dark + 0.05)
}
