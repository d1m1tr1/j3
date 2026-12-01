package j3.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString

/**
 * The ground behind inline code on a page, the board's `#2B2D30` in the dark. Opaque: the letters lay it behind
 * themselves and the rounded shape is drawn under that, and two layers of a colour one can see through would show.
 */
fun inlineCodeGround(dark: Boolean): Color = if (dark) Color(0xFF2B2D30) else Color(0xFFEBECF0)

/** Where inline code is in [text]: the stretches whose ground is [ground], in order. An empty one is none. */
fun codeRanges(text: AnnotatedString, ground: Color): List<IntRange> =
  text.spanStyles.filter { it.item.background == ground && it.start < it.end }.map { it.start until it.end }.sortedBy { it.first }

/** [range] cut at the ends of [lines]: one piece for each line it is on. */
fun linePieces(range: IntRange, lines: List<IntRange>): List<IntRange> = lines.mapNotNull { line ->
  val from = maxOf(range.first, line.first)
  val to = minOf(range.last, line.last)
  if (from <= to) from..to else null
}
