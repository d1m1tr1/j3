package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.foundation.theme.LocalContentColor
import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.extensions.MarkdownBlockRendererExtension
import org.jetbrains.jewel.markdown.extensions.MarkdownDelimitedInlineRendererExtension
import org.jetbrains.jewel.markdown.extensions.MarkdownRendererExtension
import org.jetbrains.jewel.markdown.rendering.DefaultMarkdownBlockRenderer
import org.jetbrains.jewel.markdown.rendering.InlineMarkdownRenderer
import org.jetbrains.jewel.markdown.rendering.InlinesStyling
import org.jetbrains.jewel.markdown.rendering.MarkdownBlockRenderer
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling
import org.jetbrains.jewel.markdown.rendering.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.create
import org.jetbrains.jewel.ui.component.Text

/** The mark of a `<kbd>` stretch in a drawn text: the renderer frames it. */
internal const val KBD_TAG = "j3.kbd"

/** A line icon of j3: [paths] of a 16 px drawing, stroked 1.3 wide in [color], with round ends. */
@Composable
internal fun LineIcon(paths: List<String>, color: Color, modifier: Modifier = Modifier, size: Float = 16f) {
  val drawn = remember(paths) { paths.map { PathParser().parsePathString(it).toPath() } }
  Canvas(modifier.size(size.dp)) {
    scale(this.size.width / 16f, pivot = Offset.Zero) {
      for (path in drawn) drawPath(path, color, style = Stroke(width = 1.3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
  }
}

/** The link icon a heading shows under the pointer (board `Markdown`). */
internal val LINK_ICON = listOf("M7 9a3 3 0 0 0 4.2 0l2-2a3 3 0 0 0-4.2-4.2l-.7.7", "M9 7a3 3 0 0 0-4.2 0l-2 2a3 3 0 0 0 4.2 4.2l.7-.7")
private val CHEVRON_RIGHT = listOf("M6 4l4 4-4 4")
private val CHEVRON_DOWN = listOf("M4 6l4 4 4-4")

/** The ground of a ticked task box, the accent of the boards. */
private val TICKED = Color(0xFF3574F0)

/** Whether the text drawn is in a list item of a renderer with full rows. */
private val LocalInListItem = androidx.compose.runtime.compositionLocalOf { false }

/** Line height with the half-leading kept above and under a line: the platform's default trims it from the ends of a block. */
internal val FULL_LEADING = androidx.compose.ui.text.style.LineHeightStyle(
  androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center, androidx.compose.ui.text.style.LineHeightStyle.Trim.None,
)

/** [styling] with the inline code in the colour of a link. */
@OptIn(ExperimentalJewelApi::class)
internal fun codeInLink(styling: org.jetbrains.jewel.markdown.rendering.InlinesStyling): org.jetbrains.jewel.markdown.rendering.InlinesStyling =
  org.jetbrains.jewel.markdown.rendering.InlinesStyling(
    styling.textStyle, styling.inlineCode.copy(color = styling.link.color), styling.link, styling.linkDisabled, styling.linkFocused, styling.linkHovered,
    styling.linkPressed, styling.linkVisited, styling.emphasis, styling.strongEmphasis, styling.inlineHtml,
  )

/** [styling] with the half-leading kept: see [FULL_LEADING]. */
@OptIn(ExperimentalJewelApi::class)
private fun withFullLeading(styling: MarkdownStyling.Paragraph): MarkdownStyling.Paragraph {
  val old = styling.inlinesStyling
  return MarkdownStyling.Paragraph(
    org.jetbrains.jewel.markdown.rendering.InlinesStyling(
      old.textStyle.copy(lineHeightStyle = FULL_LEADING), old.inlineCode, old.link, old.linkDisabled, old.linkFocused, old.linkHovered, old.linkPressed,
      old.linkVisited, old.emphasis, old.strongEmphasis, old.inlineHtml,
    ),
  )
}

/**
 * The renderer of Markdown in j3, in a message, a card, a plan and a page. It is the platform's renderer with four
 * changes. A heading has a link icon. A task list has real boxes. A fenced block is j3's own code block.
 * `<kbd>` has a frame round it.
 * With [codeGround], inline code of a paragraph has a rounded ground: 4 round and 3 wider than its letters.
 * With [fullRows], the text of a list item keeps the half-leading above and under its lines.
 * Then the rows of a list stand one line height and the styled gap apart, as on the board.
 * The platform trims that leading from a block of text.
 */
@OptIn(ExperimentalJewelApi::class)
internal open class J3BlockRenderer(
  rootStyling: MarkdownStyling,
  rendererExtensions: List<MarkdownRendererExtension>,
  inlineRenderer: InlineMarkdownRenderer = InlineMarkdownRenderer.create(rendererExtensions),
  private val codeGround: Color? = null,
  private val fullRows: Boolean = false,
) : DefaultMarkdownBlockRenderer(rootStyling, rendererExtensions, inlineRenderer) {

  @Composable
  override fun RenderListItem(block: MarkdownBlock.ListItem, enabled: Boolean, onUrlClick: (String) -> Unit, modifier: Modifier) {
    androidx.compose.runtime.CompositionLocalProvider(LocalInListItem provides fullRows) { super.RenderListItem(block, enabled, onUrlClick, modifier) }
  }

  @Composable
  override fun RenderParagraph(block: MarkdownBlock.Paragraph, styling: MarkdownStyling.Paragraph, enabled: Boolean, onUrlClick: (String) -> Unit, modifier: Modifier) {
    var layout by remember(block) { mutableStateOf<TextLayoutResult?>(null) }
    val frame = j3.ui.shadeColor(j3.ui.J3Palette.strongLine)
    val inItem = LocalInListItem.current
    RenderParagraph(
      block = block, styling = if (inItem) remember(styling) { withFullLeading(styling) } else styling, enabled = enabled, onUrlClick = onUrlClick, onTextLayout = { layout = it },
      modifier = modifier.drawBehind {
        val drawn = layout ?: return@drawBehind
        val text = drawn.layoutInput.text
        val ground = codeGround
        val codes = if (ground == null) emptyList() else codeRanges(text, ground)
        val keys = text.getStringAnnotations(KBD_TAG, 0, text.length).map { it.start until it.end }
        if (codes.isEmpty() && keys.isEmpty()) return@drawBehind
        val lines = (0 until drawn.lineCount).map { drawn.getLineStart(it) until drawn.getLineEnd(it, visibleEnd = true) }
        fun pieces(ranges: List<IntRange>, draw: (Float, Float, Float, Float) -> Unit) {
          for (range in ranges) for (piece in linePieces(range, lines)) {
            val line = drawn.getLineForOffset(piece.first)
            val left = drawn.getHorizontalPosition(piece.first, usePrimaryDirection = true)
            val right = if (piece.last + 1 >= lines[line].last + 1) drawn.getLineRight(line) else drawn.getHorizontalPosition(piece.last + 1, usePrimaryDirection = true)
            draw(minOf(left, right), kotlin.math.abs(right - left), drawn.getLineTop(line), drawn.getLineBottom(line))
          }
        }
        val beside = 3.dp.toPx()
        if (ground != null) pieces(codes) { x, width, top, bottom ->
          drawRoundRect(ground, Offset(x - beside, top), Size(width + beside * 2, bottom - top), CornerRadius(4.dp.toPx()))
        }
        // A key as the board draws it: a frame 4 round, its lower edge 2 thick.
        pieces(keys) { x, width, top, bottom ->
          val one = 1.dp.toPx()
          val round = CornerRadius(4.dp.toPx())
          drawRoundRect(frame, Offset(x + one / 2, top + one / 2), Size(width - one, bottom - top - one * 1.5f), round, style = Stroke(one))
          drawRoundRect(frame, Offset(x + one / 2, top + one), Size(width - one, bottom - top - one * 1.5f), round, style = Stroke(one))
        }
      },
      overflow = TextOverflow.Clip, softWrap = true, maxLines = Int.MAX_VALUE,
    )
  }

  /** A heading, and at its right under the pointer the link icon, which copies the heading's address ([headingSlug]). */
  @Composable
  override fun RenderHeading(block: MarkdownBlock.Heading, styling: MarkdownStyling.Heading.HN, enabled: Boolean, onUrlClick: (String) -> Unit, modifier: Modifier) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Row(modifier.hoverable(hover), verticalAlignment = Alignment.CenterVertically) {
      super.RenderHeading(block, styling, enabled, onUrlClick, Modifier.weight(1f, fill = false))
      Spacer(Modifier.width(6.dp))
      val slug = remember(block) { headingSlug(inlineWords(block.inlineContent)) }
      Box(Modifier.padding(styling.padding).alpha(if (hovered) 1f else 0f).clickable(enabled = hovered) { copyToClipboard("#$slug") }) {
        LineIcon(LINK_ICON, j3.ui.shadeColor(j3.ui.J3Palette.dim))
      }
    }
  }

  @Composable
  override fun RenderUnorderedList(block: MarkdownBlock.ListBlock.UnorderedList, styling: MarkdownStyling.List.Unordered, enabled: Boolean, onUrlClick: (String) -> Unit, modifier: Modifier) {
    val tasks = remember(block) { block.children.map { taskItem(it) } }
    if (tasks.all { it == null }) return super.RenderUnorderedList(block, styling, enabled, onUrlClick, modifier)
    val spacing = if (block.isTight) styling.itemVerticalSpacingTight else styling.itemVerticalSpacing
    // A task's box stands where the bullet would; an item with no box keeps its bullet.
    Column(modifier.padding(styling.padding), verticalArrangement = Arrangement.spacedBy(spacing)) {
      for ((index, item) in block.children.withIndex()) {
        val task = tasks[index]
        Row {
          if (task != null) TaskBox(task.done, if (fullRows) 5.dp else 2.dp) else Text(
            styling.bullet.toString(), style = styling.bulletStyle, modifier = Modifier.widthIn(min = styling.markerMinWidth),
          )
          Spacer(Modifier.width(if (task != null) 6.dp else styling.bulletContentGap))
          RenderListItem(task?.item ?: item, enabled, onUrlClick, Modifier)
        }
      }
    }
  }

  @Composable
  override fun RenderOrderedList(block: MarkdownBlock.ListBlock.OrderedList, styling: MarkdownStyling.List.Ordered, enabled: Boolean, onUrlClick: (String) -> Unit, modifier: Modifier) {
    val tasks = remember(block) { block.children.map { taskItem(it) } }
    if (tasks.all { it == null }) return super.RenderOrderedList(block, styling, enabled, onUrlClick, modifier)
    val spacing = if (block.isTight) styling.itemVerticalSpacingTight else styling.itemVerticalSpacing
    // A numbered task keeps its number, and has its box after it.
    Column(modifier.padding(styling.padding), verticalArrangement = Arrangement.spacedBy(spacing)) {
      for ((index, item) in block.children.withIndex()) {
        val task = tasks[index]
        Row {
          Text("${block.startFrom + index}${block.delimiter}", style = styling.numberStyle, modifier = Modifier.widthIn(min = styling.numberMinWidth))
          Spacer(Modifier.width(styling.numberContentGap))
          if (task != null) {
            TaskBox(task.done, if (fullRows) 5.dp else 2.dp)
            Spacer(Modifier.width(6.dp))
          }
          RenderListItem(task?.item ?: item, enabled, onUrlClick, Modifier)
        }
      }
    }
  }

  /** A fenced block anywhere, in a list and a quote too, is j3's code block: highlighted, with its language and Copy. */
  @Composable
  override fun RenderFencedCodeBlock(block: MarkdownBlock.CodeBlock.FencedCodeBlock, styling: MarkdownStyling.Code.Fenced, enabled: Boolean, modifier: Modifier) {
    Box(modifier) { CodeBlock(MarkdownPart.Code(block.language.orEmpty().trim().substringBefore(' '), block.content.trimEnd('\n', '\r'))) }
  }

  override fun createCopy(rootStyling: MarkdownStyling?, rendererExtensions: List<MarkdownRendererExtension>?, inlineRenderer: InlineMarkdownRenderer?): MarkdownBlockRenderer =
    J3BlockRenderer(rootStyling ?: this.rootStyling, rendererExtensions ?: this.rendererExtensions, inlineRenderer ?: this.inlineRenderer, codeGround, fullRows)

  override operator fun plus(extension: MarkdownRendererExtension): MarkdownBlockRenderer =
    J3BlockRenderer(rootStyling, rendererExtensions + extension, inlineRenderer, codeGround, fullRows)
}

/** A read-only task box, 14 px, as board `Markdown` draws it: ticked, it is the accent with a white tick. */
@Composable
internal fun TaskBox(done: Boolean, top: androidx.compose.ui.unit.Dp = 2.dp) {
  val shape = RoundedCornerShape(3.dp)
  Box(
    Modifier.padding(top = top).size(14.dp).background(if (done) TICKED else Color.Transparent, shape)
      .border(1.dp, if (done) TICKED else j3.ui.shadeColor(j3.ui.J3Palette.strongLine), shape),
  ) {
    if (done) LineIcon(listOf("M4 7.3l2 2 4.2-4.4"), Color.White, size = 14f)
  }
}

/** An alert: a bar in its colour, its icon and word, and what it holds (board `Markdown`). */
@OptIn(ExperimentalJewelApi::class)
private object AlertRenderer : MarkdownBlockRendererExtension {
  override fun canRender(block: MarkdownBlock.CustomBlock): Boolean = alertOf(block) != null

  @Composable
  override fun RenderCustomBlock(
    block: MarkdownBlock.CustomBlock, blockRenderer: MarkdownBlockRenderer, inlineRenderer: InlineMarkdownRenderer, enabled: Boolean, modifier: Modifier, onUrlClick: (String) -> Unit,
  ) {
    val alert = alertOf(block) ?: return
    val color = Color(0xFF000000L or alertColor(alert.kind, JewelTheme.isDark).toLong())
    Column(
      modifier.fillMaxWidth().drawBehind { drawRect(color, Offset.Zero, Size(3.dp.toPx(), size.height)) }.padding(start = 15.dp, top = 4.dp, bottom = 4.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        LineIcon(alertIcon(alert.kind), color)
        Spacer(Modifier.width(8.dp))
        Text(alert.kind.title, color = color, fontWeight = FontWeight.SemiBold)
      }
      blockRenderer.RenderBlocks(alert.blocks, enabled, onUrlClick, Modifier)
    }
  }
}

/** A `<details>`: a frame 6 round, its summary with a chevron that folds and unfolds what it holds. */
@OptIn(ExperimentalJewelApi::class)
private object DetailsRenderer : MarkdownBlockRendererExtension {
  override fun canRender(block: MarkdownBlock.CustomBlock): Boolean = block is DetailsBlock

  @Composable
  override fun RenderCustomBlock(
    block: MarkdownBlock.CustomBlock, blockRenderer: MarkdownBlockRenderer, inlineRenderer: InlineMarkdownRenderer, enabled: Boolean, modifier: Modifier, onUrlClick: (String) -> Unit,
  ) {
    val details = block as DetailsBlock
    // Kept while the message grows: what it folds changes as it arrives, its summary does not.
    var open by remember(details.summary, details.open) { mutableStateOf(details.open) }
    val shape = RoundedCornerShape(6.dp)
    val dim = j3.ui.shadeColor(j3.ui.J3Palette.dim)
    Column(modifier.fillMaxWidth().border(1.dp, j3.ui.shadeColor(j3.ui.J3Palette.line), shape).padding(horizontal = 10.dp, vertical = 6.dp)) {
      Row(Modifier.clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
        LineIcon(if (open) CHEVRON_DOWN else CHEVRON_RIGHT, dim)
        Spacer(Modifier.width(4.dp))
        Text(details.summary)
      }
      if (open && details.children.isNotEmpty()) Box(Modifier.padding(top = 4.dp)) {
        CompositionLocalProvider(LocalContentColor provides dim) { blockRenderer.RenderBlocks(details.children, enabled, onUrlClick, Modifier) }
      }
    }
  }
}

/** A block of HTML set to a side: what it holds, one under another, each standing to that side. */
@OptIn(ExperimentalJewelApi::class)
private object AlignedRenderer : MarkdownBlockRendererExtension {
  override fun canRender(block: MarkdownBlock.CustomBlock): Boolean = block is AlignedBlock

  @Composable
  override fun RenderCustomBlock(
    block: MarkdownBlock.CustomBlock, blockRenderer: MarkdownBlockRenderer, inlineRenderer: InlineMarkdownRenderer, enabled: Boolean, modifier: Modifier, onUrlClick: (String) -> Unit,
  ) {
    val aligned = block as AlignedBlock
    val side = when (aligned.align) {
      HtmlAlign.CENTER -> Alignment.CenterHorizontally
      HtmlAlign.RIGHT -> Alignment.End
      else -> Alignment.Start
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = side, verticalArrangement = Arrangement.spacedBy(8.dp)) {
      for (child in aligned.children) blockRenderer.RenderBlock(child, enabled, onUrlClick, Modifier)
    }
  }
}

/** An HTML `<table>`: a frame 6 round, a line between rows and between cells, head cells bold on a faint ground. */
@OptIn(ExperimentalJewelApi::class)
private object HtmlTableRenderer : MarkdownBlockRendererExtension {
  override fun canRender(block: MarkdownBlock.CustomBlock): Boolean = block is HtmlTableBlock

  @Composable
  override fun RenderCustomBlock(
    block: MarkdownBlock.CustomBlock, blockRenderer: MarkdownBlockRenderer, inlineRenderer: InlineMarkdownRenderer, enabled: Boolean, modifier: Modifier, onUrlClick: (String) -> Unit,
  ) {
    val table = block as HtmlTableBlock
    val line = j3.ui.shadeColor(j3.ui.J3Palette.line)
    val shape = RoundedCornerShape(6.dp)
    val plain = InlinesStyling.create(JewelTheme.defaultTextStyle)
    // As many columns as the widest row: a shorter row keeps its cells in their columns and leaves the rest empty.
    val columns = table.rows.maxOfOrNull { it.size } ?: 0
    if (columns == 0) return
    // Lined up only while that stays small, as the table was made square: else each row draws the cells it has.
    val square = columns.toLong() * table.rows.size <= HTML_TABLE_CELLS_MAX
    Column(modifier.border(1.dp, line, shape).clip(shape)) {
      table.rows.forEachIndexed { index, row ->
        if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(line))
        Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
          for (column in 0 until if (square) columns else row.size) {
            if (column > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(line))
            val cell = row.getOrNull(column)
            if (cell == null) {
              Box(Modifier.weight(1f).fillMaxHeight())
              continue
            }
            val words = remember(cell, plain) { inlineRenderer.renderAsAnnotatedString(cell.content, plain, enabled, onUrlClick) }
            Text(
              words,
              // A head cell is bold, as the head row of a Markdown table is.
              fontWeight = if (cell.header) androidx.compose.ui.text.font.FontWeight.SemiBold else null,
              textAlign = when (cell.align) {
                HtmlAlign.CENTER -> androidx.compose.ui.text.style.TextAlign.Center
                HtmlAlign.RIGHT -> androidx.compose.ui.text.style.TextAlign.End
                else -> androidx.compose.ui.text.style.TextAlign.Start
              },
              modifier = Modifier.weight(1f).fillMaxHeight()
                .then(if (cell.header) Modifier.background(line.copy(alpha = 0.35f)) else Modifier)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            )
          }
        }
      }
    }
  }
}

/** The footnotes at the end: a rule, then each with its raised number, in the dim text, 12 high. */
@OptIn(ExperimentalJewelApi::class)
private object FootnotesRenderer : MarkdownBlockRendererExtension {
  override fun canRender(block: MarkdownBlock.CustomBlock): Boolean = block is FootnotesBlock

  @Composable
  override fun RenderCustomBlock(
    block: MarkdownBlock.CustomBlock, blockRenderer: MarkdownBlockRenderer, inlineRenderer: InlineMarkdownRenderer, enabled: Boolean, modifier: Modifier, onUrlClick: (String) -> Unit,
  ) {
    val notes = block as FootnotesBlock
    val dim = j3.ui.shadeColor(j3.ui.J3Palette.dim)
    val rule = j3.ui.shadeColor(j3.ui.J3Palette.line)
    val styling = InlinesStyling.create(JewelTheme.defaultTextStyle.copy(fontSize = 12.sp, color = dim))
    Column(
      modifier.fillMaxWidth().drawBehind { drawRect(rule, Offset.Zero, Size(size.width, 1.dp.toPx())) }.padding(top = 6.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      for (note in notes.entries) {
        val first = note.blocks.firstOrNull() as? MarkdownBlock.Paragraph
        val words = remember(note, styling) {
          buildAnnotatedString {
            withStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em)) { append(note.number.toString()) }
            append(" ")
            if (first != null) append(inlineRenderer.renderAsAnnotatedString(first.inlineContent, styling, enabled, onUrlClick))
          }
        }
        Text(words, color = dim, fontSize = 12.sp)
        val rest = if (first != null) note.blocks.drop(1) else note.blocks
        if (rest.isNotEmpty()) CompositionLocalProvider(LocalContentColor provides dim) { blockRenderer.RenderBlocks(rest, enabled, onUrlClick, Modifier.padding(start = 10.dp)) }
      }
    }
  }
}

/** The kept inline tags: `<sub>` and `<sup>` lowered and raised, `<kbd>` in monospace (framed by [J3BlockRenderer]), a note's number raised in the colour of a link. */
@OptIn(ExperimentalJewelApi::class)
private object SpanRenderer : MarkdownDelimitedInlineRendererExtension {
  override fun canRender(node: InlineMarkdown.CustomDelimitedNode): Boolean = node is HtmlSpan

  override fun render(
    node: InlineMarkdown.CustomDelimitedNode, inlineRenderer: InlineMarkdownRenderer, inlinesStyling: InlinesStyling, enabled: Boolean, onUrlClicked: ((String) -> Unit)?,
  ): AnnotatedString {
    val span = node as HtmlSpan
    // A file's name in a code span that opens the file: the span in the colour of a link, on its ground.
    if (span.kind == SpanKind.FILE) return inlineRenderer.renderAsAnnotatedString(span.inlineContent, codeInLink(inlinesStyling), enabled, onUrlClicked)
    val inner = inlineRenderer.renderAsAnnotatedString(span.inlineContent, inlinesStyling, enabled, onUrlClicked)
    return buildAnnotatedString {
      when (span.kind) {
        SpanKind.SUB -> withStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.75.em)) { append(inner) }
        SpanKind.SUP -> withStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em)) { append(inner) }
        SpanKind.NOTE -> withStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em, color = inlinesStyling.link.color)) { append(inner) }
        SpanKind.KBD -> {
          // Room in the frame at each side, and a hair between two keys.
          val start = length
          withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp)) { append(" "); append(inner); append(" ") }
          addStringAnnotation(KBD_TAG, "", start, length)
          append(" ")
        }
      }
    }
  }
}

/** j3's renderers of what [GfmExtras] reads. */
@OptIn(ExperimentalJewelApi::class)
internal object GfmRenderers : MarkdownRendererExtension {
  val blocks: List<MarkdownRendererExtension> = listOf(
    object : MarkdownRendererExtension { override val blockRenderer: MarkdownBlockRendererExtension = AlertRenderer },
    object : MarkdownRendererExtension { override val blockRenderer: MarkdownBlockRendererExtension = AlignedRenderer },
    object : MarkdownRendererExtension { override val blockRenderer: MarkdownBlockRendererExtension = HtmlTableRenderer },
    object : MarkdownRendererExtension { override val blockRenderer: MarkdownBlockRendererExtension = DetailsRenderer },
    object : MarkdownRendererExtension { override val blockRenderer: MarkdownBlockRendererExtension = FootnotesRenderer },
    PictureRenderer,
  )
  override val delimitedInlineRenderer: MarkdownDelimitedInlineRendererExtension = SpanRenderer
}
