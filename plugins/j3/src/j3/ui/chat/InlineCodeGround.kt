package j3.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.withStyle

/**
 * The ground behind inline code on a page, the board's `#2B2D30` in the dark. Opaque: the letters lay it behind
 * themselves and the rounded shape is drawn under that, and two layers of a colour one can see through would show.
 */
fun inlineCodeGround(dark: Boolean): Color = j3.ui.kit.kitColor(j3.ui.kit.KitColor.SurfaceControl.of(dark))

/** Where inline code is in [text]: the stretches whose ground is [ground], in order. An empty one is none. */
fun codeRanges(text: AnnotatedString, ground: Color): List<IntRange> =
  text.spanStyles.filter { it.item.background == ground && it.start < it.end }.map { it.start until it.end }.sortedBy { it.first }

/** [range] cut at the ends of [lines]: one piece for each line it is on. */
fun linePieces(range: IntRange, lines: List<IntRange>): List<IntRange> = lines.mapNotNull { line ->
  val from = maxOf(range.first, line.first)
  val to = minOf(range.last, line.last)
  if (from <= to) from..to else null
}

/** The tag of the code of a line that is drawn as a chip ([chipped]). */
const val CHIP_TAG = "j3.chip"

/** What the space on each side of a chip gets on top of its width, for the chip's frame and the gap beside it. */
val CHIP_ROOM = androidx.compose.ui.unit.TextUnit(4f, androidx.compose.ui.unit.TextUnitType.Sp)

/**
 * A line of j3's own words in which code (between backticks) is a chip, as the board `Rules` draws a rule: mono at
 * 12, tagged [CHIP_TAG] so that its frame is drawn behind it. A space beside a chip is wider by [CHIP_ROOM]. Bold
 * stays bold. Nothing of the text is changed but the backticks and the stars that are taken out.
 */
fun chipped(text: String): AnnotatedString = androidx.compose.ui.text.buildAnnotatedString {
  val spans = inlineSpans(text)
  val room = androidx.compose.ui.text.SpanStyle(letterSpacing = CHIP_ROOM)
  for ((at, span) in spans.withIndex()) when (span.style) {
    InlineStyle.PLAIN -> {
      val start = length
      append(span.text)
      if (spans.getOrNull(at - 1)?.style == InlineStyle.CODE && span.text.startsWith(' ')) addStyle(room, start, start + 1)
      if (spans.getOrNull(at + 1)?.style == InlineStyle.CODE && span.text.endsWith(' ')) addStyle(room, length - 1, length)
    }
    InlineStyle.BOLD -> withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)) { append(span.text) }
    InlineStyle.CODE -> {
      pushStringAnnotation(CHIP_TAG, span.text)
      withStyle(androidx.compose.ui.text.SpanStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp))) { append(span.text) }
      pop()
    }
  }
}

/** Where the chips of a [chipped] line are, in order. */
fun chipRanges(text: AnnotatedString): List<IntRange> = text.getStringAnnotations(CHIP_TAG, 0, text.length).filter { it.start < it.end }.map { it.start until it.end }
