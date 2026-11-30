package j3.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.extensions.MarkdownRendererExtension
import org.jetbrains.jewel.markdown.rendering.DefaultMarkdownBlockRenderer
import org.jetbrains.jewel.markdown.rendering.InlineMarkdownRenderer
import org.jetbrains.jewel.markdown.rendering.MarkdownBlockRenderer
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling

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

/**
 * The renderer of a page: as the platform's, and behind inline code of a paragraph, of a list and of a table a
 * ground with rounded corners, 4 round and 3 wider than the letters at each side.
 */
@OptIn(ExperimentalJewelApi::class)
internal class PageBlockRenderer(
  rootStyling: MarkdownStyling, rendererExtensions: List<MarkdownRendererExtension>, inlineRenderer: InlineMarkdownRenderer, private val ground: Color,
) : DefaultMarkdownBlockRenderer(rootStyling, rendererExtensions, inlineRenderer) {

  @Composable
  override fun RenderParagraph(block: MarkdownBlock.Paragraph, styling: MarkdownStyling.Paragraph, enabled: Boolean, onUrlClick: (String) -> Unit, modifier: Modifier) {
    var layout by remember(block) { mutableStateOf<TextLayoutResult?>(null) }
    RenderParagraph(
      block = block, styling = styling, enabled = enabled, onUrlClick = onUrlClick, onTextLayout = { layout = it },
      modifier = modifier.drawBehind {
        val drawn = layout ?: return@drawBehind
        val ranges = codeRanges(drawn.layoutInput.text, ground)
        if (ranges.isEmpty()) return@drawBehind
        val lines = (0 until drawn.lineCount).map { drawn.getLineStart(it) until drawn.getLineEnd(it, visibleEnd = true) }
        val beside = 3.dp.toPx()
        val round = CornerRadius(4.dp.toPx())
        for (range in ranges) for (piece in linePieces(range, lines)) {
          val line = drawn.getLineForOffset(piece.first)
          val left = drawn.getHorizontalPosition(piece.first, usePrimaryDirection = true)
          val right = if (piece.last + 1 >= lines[line].last + 1) drawn.getLineRight(line) else drawn.getHorizontalPosition(piece.last + 1, usePrimaryDirection = true)
          val top = drawn.getLineTop(line)
          val bottom = drawn.getLineBottom(line)
          drawRoundRect(ground, Offset(minOf(left, right) - beside, top), Size(kotlin.math.abs(right - left) + beside * 2, bottom - top), round)
        }
      },
      overflow = TextOverflow.Clip, softWrap = true, maxLines = Int.MAX_VALUE,
    )
  }

  override fun createCopy(rootStyling: MarkdownStyling?, rendererExtensions: List<MarkdownRendererExtension>?, inlineRenderer: InlineMarkdownRenderer?): MarkdownBlockRenderer =
    PageBlockRenderer(rootStyling ?: this.rootStyling, rendererExtensions ?: this.rendererExtensions, inlineRenderer ?: this.inlineRenderer, ground)

  override operator fun plus(extension: MarkdownRendererExtension): MarkdownBlockRenderer =
    PageBlockRenderer(rootStyling, rendererExtensions + extension, inlineRenderer, ground)
}
