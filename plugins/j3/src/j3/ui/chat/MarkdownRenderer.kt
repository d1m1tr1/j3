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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.window.Popup
import com.intellij.openapi.util.SystemInfoRt
import j3.ui.kit.TOOLTIP_DELAY_MS
import j3.ui.kit.TOOLTIP_OFFSET
import j3.ui.kit.TipPlace
import j3.ui.kit.kitPopupFrame
import kotlinx.coroutines.delay
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.kitColor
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
internal fun LineIcon(paths: List<String>, color: Color, modifier: Modifier = Modifier, size: Float = KitSizes.ICON.toFloat()) {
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

/** A superscript or subscript keeps the same proportion to its surrounding text at every zoom. */
private const val SCRIPT_SCALE = 0.75f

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

/** Handles modified clicks, middle clicks, right-click menus and two-line tooltips on web links in a thread (#129). */
internal class ThreadLinkHandler(
  val onOpen: (url: String, button: j3.ui.web.LinkButton, modifier: Boolean, tooltipSawLocal: Boolean?) -> Unit,
  val onMenu: (url: String) -> Unit,
  val tooltip: (url: String) -> j3.ui.web.LinkTooltip?,
  val resolveLocal: suspend (url: String) -> Boolean? = { null },
)

internal val LocalThreadLinkHandler = androidx.compose.runtime.compositionLocalOf<ThreadLinkHandler?> { null }

/**
 * Returns the web link URL strictly under [position]. Checks character boxes on both sides of the caret offset
 * (on the same visual line) so trailing halves, final glyphs, wrapped lines and RTL runs all hit accurately while
 * blank space outside the glyphs still returns null.
 */
internal fun webLinkAt(layout: TextLayoutResult?, position: Offset): String? {
  if (layout == null) return null
  if (position.x < 0f || position.y < 0f || position.x > layout.size.width || position.y > layout.size.height) return null
  val line = layout.getLineForVerticalPosition(position.y)
  if (position.y < layout.getLineTop(line) || position.y > layout.getLineBottom(line)) return null
  if (position.x < layout.getLineLeft(line) || position.x > layout.getLineRight(line)) return null
  val text = layout.layoutInput.text
  if (text.isEmpty()) return null
  fun boxContains(index: Int): Boolean {
    if (index !in 0 until text.length || layout.getLineForOffset(index) != line) return false
    val box = layout.getBoundingBox(index)
    val minX = minOf(box.left, box.right)
    val maxX = maxOf(box.left, box.right)
    val minY = minOf(box.top, box.bottom)
    val maxY = maxOf(box.top, box.bottom)
    return position.x in minX..maxX && position.y in minY..maxY
  }
  fun linkAt(index: Int): String? {
    val link = text.getLinkAnnotations(index, index + 1).firstOrNull { index in it.start until it.end }?.item as? LinkAnnotation.Clickable ?: return null
    return link.tag.takeIf { opensInBrowser(it) }
  }
  val offset = layout.getOffsetForPosition(position)
  for (candidate in intArrayOf(offset, offset - 1)) {
    if (boxContains(candidate)) return linkAt(candidate)
  }
  // Bidi run boundaries can jump across an RTL run: inspect link glyph boxes on this visual line only.
  val lineStart = layout.getLineStart(line)
  val lineEnd = layout.getLineEnd(line, visibleEnd = true)
  for (ann in text.getLinkAnnotations(lineStart, lineEnd)) {
    val clickable = ann.item as? LinkAnnotation.Clickable ?: continue
    if (!opensInBrowser(clickable.tag)) continue
    val from = maxOf(ann.start, lineStart)
    val until = minOf(ann.end, lineEnd)
    for (i in from until until) {
      if (boxContains(i)) return clickable.tag
    }
  }
  return null
}

private const val LINK_TOOLTIP_MAX_W = 360

@Composable
internal fun LinkTooltipCard(tip: j3.ui.web.LinkTooltip) {
  Column(
    Modifier.widthIn(max = LINK_TOOLTIP_MAX_W.dp).kitPopupFrame().padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1),
    verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5),
  ) {
    androidx.compose.foundation.text.BasicText(tip.address, style = Kit.type.secondary.copy(color = Kit.colors.ink), softWrap = true)
    if (tip.ways.isNotEmpty()) {
      androidx.compose.foundation.text.BasicText(tip.ways, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted), softWrap = true)
    }
  }
}

/**
 * The renderer of Markdown in j3, in a message, a card, a plan and a page. It is the platform's renderer with four
 * changes. A heading has a link icon. A task list has real boxes. A fenced block is j3's own code block.
 * `<kbd>` has a frame round it.
 * With [codeGround], inline code of a paragraph has a rounded ground: a control corner and a small inset on each side.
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
    val frame = Kit.colors.borderStrong
    val inItem = LocalInListItem.current
    val linkHandler = LocalThreadLinkHandler.current
    var hoveredUrl by remember(block) { mutableStateOf<String?>(null) }
    var hoverPos by remember(block) { mutableStateOf(Offset.Zero) }
    var showTip by remember(block) { mutableStateOf(false) }
    var tipVersion by remember(block) { mutableStateOf(0) }
    var tooltipShownLocal by remember(block) { mutableStateOf<Pair<String, Boolean>?>(null) }
    var heldEnterMod by remember(block) { mutableStateOf<Boolean?>(null) }
    var activeEnterMod by remember(block) { mutableStateOf<Boolean?>(null) }
    androidx.compose.runtime.LaunchedEffect(hoveredUrl, linkHandler) {
      showTip = false
      tooltipShownLocal = null
      val url = hoveredUrl
      if (url != null) {
        delay(TOOLTIP_DELAY_MS.toLong())
        showTip = true
        if (linkHandler != null) {
          val known = j3.ui.web.knownLocalPreview(url)
          if (known != null) tooltipShownLocal = url to known
          val resolved = linkHandler.resolveLocal(url)
          if (resolved != null) tooltipShownLocal = url to resolved
          tipVersion++
        }
      }
    }
    fun tooltipSaw(url: String): Boolean? = tooltipShownLocal?.takeIf { it.first == url }?.second
    val wrappedOnUrlClick: (String) -> Unit = { url ->
      val keyMod = activeEnterMod
      activeEnterMod = null
      if (linkHandler != null) {
        linkHandler.onOpen(url, j3.ui.web.LinkButton.PRIMARY, keyMod == true, tooltipSaw(url))
      }
      else {
        onUrlClick(url)
      }
    }
    val linkMod = if (linkHandler == null) Modifier else Modifier
      .onFocusChanged { if (!it.hasFocus) { heldEnterMod = null; activeEnterMod = null } }
      .pointerInput(linkHandler, block) {
        awaitPointerEventScope {
          while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pos = event.changes.firstOrNull()?.position
            when (event.type) {
              PointerEventType.Move, PointerEventType.Enter -> {
                if (pos != null) {
                  hoverPos = pos
                  hoveredUrl = webLinkAt(layout, pos)
                }
              }
              PointerEventType.Exit -> hoveredUrl = null
              PointerEventType.Press -> {
                // Any pointer press clears keyboard activation state so an unconsumed Cmd+Enter never leaks to a click.
                heldEnterMod = null
                activeEnterMod = null
                val url = pos?.let { webLinkAt(layout, it) } ?: continue
                val mod = if (SystemInfoRt.isMac) event.keyboardModifiers.isMetaPressed else event.keyboardModifiers.isCtrlPressed
                when {
                  event.buttons.isSecondaryPressed -> {
                    event.changes.forEach { it.consume() }
                    hoveredUrl = null
                    linkHandler.onMenu(url)
                  }
                  event.buttons.isTertiaryPressed -> {
                    event.changes.forEach { it.consume() }
                    linkHandler.onOpen(url, j3.ui.web.LinkButton.MIDDLE, false, tooltipSaw(url))
                  }
                  event.buttons.isPrimaryPressed && mod -> {
                    event.changes.forEach { it.consume() }
                    linkHandler.onOpen(url, j3.ui.web.LinkButton.PRIMARY, true, tooltipSaw(url))
                  }
                }
              }
              else -> {}
            }
          }
        }
      }
      .onPreviewKeyEvent { event ->
        // Keyboard Enter / Cmd+Enter binds its modifier directly to the synchronous key activation without any timer.
        if (event.key == Key.Enter || event.key == Key.NumPadEnter) {
          val mod = if (SystemInfoRt.isMac) event.isMetaPressed else event.isCtrlPressed
          when (event.type) {
            KeyEventType.KeyDown -> heldEnterMod = mod
            KeyEventType.KeyUp -> {
              activeEnterMod = mod || (heldEnterMod == true)
              heldEnterMod = null
            }
          }
        }
        false
      }
      .onKeyEvent { event ->
        // If no focused link consumed the Enter KeyUp, clear immediately before returning.
        if (event.type == KeyEventType.KeyUp && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
          activeEnterMod = null
        }
        false
      }
    Box {
      RenderParagraph(
        block = block, styling = if (inItem) remember(styling) { withFullLeading(styling) } else styling, enabled = enabled, onUrlClick = wrappedOnUrlClick, onTextLayout = { layout = it },
        modifier = modifier.then(linkMod).drawBehind {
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
          val beside = KitSpace.dp.s0_5.toPx()
          if (ground != null) pieces(codes) { x, width, top, bottom ->
            drawRoundRect(ground, Offset(x - beside, top), Size(width + beside * 2, bottom - top), CornerRadius(KitRadius.dp.control.toPx()))
          }
          // A key as the board draws it: a frame 4 round, its lower edge 2 thick.
          pieces(keys) { x, width, top, bottom ->
            val one = KitSpace.stroke.toPx()
            val round = CornerRadius(KitRadius.dp.control.toPx())
            drawRoundRect(frame, Offset(x + one / 2, top + one / 2), Size(width - one, bottom - top - one * 1.5f), round, style = Stroke(one))
            drawRoundRect(frame, Offset(x + one / 2, top + one), Size(width - one, bottom - top - one * 1.5f), round, style = Stroke(one))
          }
        },
        overflow = TextOverflow.Clip, softWrap = true, maxLines = Int.MAX_VALUE,
      )
      val tip = if (showTip) {
        @Suppress("UNUSED_EXPRESSION") tipVersion
        hoveredUrl?.let { linkHandler?.tooltip?.invoke(it) }
      } else null
      if (tip != null) {
        val density = LocalDensity.current
        val provider = remember(hoverPos, density) {
          with(density) { TipPlace(hoverPos.round(), TOOLTIP_OFFSET.dp.roundToPx(), KitSpace.dp.s1.roundToPx()) }
        }
        Popup(popupPositionProvider = provider) { LinkTooltipCard(tip) }
      }
    }
  }

  /** A heading, and at its right under the pointer the link icon, which copies the heading's address ([headingSlug]). */
  @Composable
  override fun RenderHeading(block: MarkdownBlock.Heading, styling: MarkdownStyling.Heading.HN, enabled: Boolean, onUrlClick: (String) -> Unit, modifier: Modifier) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Row(modifier.hoverable(hover), verticalAlignment = Alignment.CenterVertically) {
      super.RenderHeading(block, styling, enabled, onUrlClick, Modifier.weight(1f, fill = false))
      Spacer(Modifier.width(KitSpace.dp.s1_5))
      val slug = remember(block) { headingSlug(inlineWords(block.inlineContent)) }
      Box(Modifier.padding(styling.padding).alpha(if (hovered) 1f else 0f).clickable(enabled = hovered) { copyToClipboard("#$slug") }) {
        LineIcon(LINK_ICON, Kit.colors.inkMuted)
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
          if (task != null) TaskBox(task.done, taskTop(fullRows)) else Text(
            styling.bullet.toString(), style = styling.bulletStyle, modifier = Modifier.widthIn(min = styling.markerMinWidth),
          )
          Spacer(Modifier.width(if (task != null) KitSpace.dp.s1_5 else styling.bulletContentGap))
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
            TaskBox(task.done, taskTop(fullRows))
            Spacer(Modifier.width(KitSpace.dp.s1_5))
          }
          RenderListItem(task?.item ?: item, enabled, onUrlClick, Modifier)
        }
      }
    }
  }

  /** A fenced block anywhere, in a list and a quote too, is j3's code block: highlighted, with its language and Copy. */
  @Composable
  override fun RenderFencedCodeBlock(block: MarkdownBlock.CodeBlock.FencedCodeBlock, styling: MarkdownStyling.Code.Fenced, enabled: Boolean, modifier: Modifier) {
    Box(modifier) { CodeBlock(codePart(block)) }
  }

  override fun createCopy(rootStyling: MarkdownStyling?, rendererExtensions: List<MarkdownRendererExtension>?, inlineRenderer: InlineMarkdownRenderer?): MarkdownBlockRenderer =
    J3BlockRenderer(rootStyling ?: this.rootStyling, rendererExtensions ?: this.rendererExtensions, inlineRenderer ?: this.inlineRenderer, codeGround, fullRows)

  override operator fun plus(extension: MarkdownRendererExtension): MarkdownBlockRenderer =
    J3BlockRenderer(rootStyling, rendererExtensions + extension, inlineRenderer, codeGround, fullRows)
}

/** Centre a read-only task mark on the first line, including at larger Appearance sizes. */
@Composable
private fun taskTop(fullRows: Boolean): androidx.compose.ui.unit.Dp {
  val line = if (fullRows) Kit.px.chat.line else Kit.px.body.line
  return ((line - KitSizes.ICON) / 2f).coerceAtLeast(0f).dp
}

@Composable
internal fun TaskBox(done: Boolean, top: androidx.compose.ui.unit.Dp = taskTop(false)) {
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val colors = Kit.colors
  Box(
    Modifier.padding(top = top).size(KitSizes.ICON.dp).background(if (done) colors.accent else Color.Transparent, shape)
      .border(KitSpace.stroke, if (done) colors.accent else colors.borderStrong, shape),
  ) {
    if (done) LineIcon(listOf("M4 7.3l2 2 4.2-4.4"), colors.inkOnAccent)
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
    val color = kitColor(alertColor(alert.kind, JewelTheme.isDark))
    Column(
      modifier.fillMaxWidth().drawBehind { drawRect(color, Offset.Zero, Size(KitSpace.dp.s0_5.toPx(), size.height)) }.padding(start = KitSpace.dp.s4, top = KitSpace.dp.s1, bottom = KitSpace.dp.s1),
      verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        LineIcon(alertIcon(alert.kind), color)
        Spacer(Modifier.width(KitSpace.dp.s2))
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
    val shape = RoundedCornerShape(KitRadius.dp.card)
    val dim = Kit.colors.inkMuted
    Column(modifier.fillMaxWidth().border(KitSpace.stroke, Kit.colors.border, shape).padding(horizontal = KitSpace.dp.s2 + KitSpace.dp.s0_5, vertical = KitSpace.dp.s1_5)) {
      Row(Modifier.clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
        LineIcon(if (open) CHEVRON_DOWN else CHEVRON_RIGHT, dim)
        Spacer(Modifier.width(KitSpace.dp.s1))
        Text(details.summary, style = blockRenderer.rootStyling.paragraph.inlinesStyling.textStyle)
      }
      if (open && details.children.isNotEmpty()) Box(Modifier.padding(top = KitSpace.dp.s1)) {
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
    Column(modifier.fillMaxWidth(), horizontalAlignment = side, verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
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
    val line = Kit.colors.border
    val shape = RoundedCornerShape(KitRadius.dp.card)
    val plain = blockRenderer.rootStyling.paragraph.inlinesStyling
    // As many columns as the widest row: a shorter row keeps its cells in their columns and leaves the rest empty.
    val columns = table.rows.maxOfOrNull { it.size } ?: 0
    if (columns == 0) return
    // Lined up only while that stays small, as the table was made square: else each row draws the cells it has.
    val square = columns.toLong() * table.rows.size <= HTML_TABLE_CELLS_MAX
    Column(modifier.border(KitSpace.stroke, line, shape).clip(shape)) {
      table.rows.forEachIndexed { index, row ->
        if (index > 0) Box(Modifier.fillMaxWidth().height(KitSpace.stroke).background(line))
        Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
          for (column in 0 until if (square) columns else row.size) {
            if (column > 0) Box(Modifier.width(KitSpace.stroke).fillMaxHeight().background(line))
            val cell = row.getOrNull(column)
            if (cell == null) {
              Box(Modifier.weight(1f).fillMaxHeight())
              continue
            }
            val words = remember(cell, plain) { inlineRenderer.renderAsAnnotatedString(cell.content, plain, enabled, onUrlClick) }
            Text(
              words, style = plain.textStyle,
              // A head cell is bold, as the head row of a Markdown table is.
              fontWeight = if (cell.header) androidx.compose.ui.text.font.FontWeight.SemiBold else null,
              textAlign = when (cell.align) {
                HtmlAlign.CENTER -> androidx.compose.ui.text.style.TextAlign.Center
                HtmlAlign.RIGHT -> androidx.compose.ui.text.style.TextAlign.End
                else -> androidx.compose.ui.text.style.TextAlign.Start
              },
              modifier = Modifier.weight(1f).fillMaxHeight()
                .then(if (cell.header) Modifier.background(line.copy(alpha = 0.35f)) else Modifier)
                .padding(horizontal = KitSpace.dp.s2 + KitSpace.dp.s0_5, vertical = KitSpace.dp.s1),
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
    val dim = Kit.colors.inkMuted
    val rule = Kit.colors.border
    val styling = InlinesStyling.create(Kit.type.secondary.copy(color = dim), inlineCode = blockRenderer.rootStyling.paragraph.inlinesStyling.inlineCode)
    Column(
      modifier.fillMaxWidth().drawBehind { drawRect(rule, Offset.Zero, Size(size.width, KitSpace.stroke.toPx())) }.padding(top = KitSpace.dp.s1_5),
      verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1),
    ) {
      for (note in notes.entries) {
        val first = note.blocks.firstOrNull() as? MarkdownBlock.Paragraph
        val words = remember(note, styling) {
          buildAnnotatedString {
            withStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = SCRIPT_SCALE.em)) { append(note.number.toString()) }
            append(" ")
            if (first != null) append(inlineRenderer.renderAsAnnotatedString(first.inlineContent, styling, enabled, onUrlClick))
          }
        }
        Text(words, color = dim, style = Kit.type.secondary)
        val rest = if (first != null) note.blocks.drop(1) else note.blocks
        if (rest.isNotEmpty()) CompositionLocalProvider(LocalContentColor provides dim) { blockRenderer.RenderBlocks(rest, enabled, onUrlClick, Modifier.padding(start = KitSpace.dp.s2 + KitSpace.dp.s0_5)) }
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
        SpanKind.SUB -> withStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = SCRIPT_SCALE.em)) { append(inner) }
        SpanKind.SUP -> withStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = SCRIPT_SCALE.em)) { append(inner) }
        SpanKind.NOTE -> withStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = SCRIPT_SCALE.em, color = inlinesStyling.link.color)) { append(inner) }
        SpanKind.KBD -> {
          // Room in the frame at each side, and a hair between two keys.
          val start = length
          withStyle(SpanStyle(fontFamily = inlinesStyling.inlineCode.fontFamily, fontSize = inlinesStyling.inlineCode.fontSize)) { append(" "); append(inner); append(" ") }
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
