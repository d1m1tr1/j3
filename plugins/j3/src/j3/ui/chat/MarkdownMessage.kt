package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.markdown.extensions.markdownProcessor
import androidx.compose.ui.Alignment
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.ide.CopyPasteManager
import j3.diagram.diagramLanguage
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.LocalKit
import java.awt.datatransfer.StringSelection
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.markdown.bridge.ProvideMarkdownStyling
import org.jetbrains.jewel.intui.markdown.bridge.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.extensions.github.tables.create
import org.jetbrains.jewel.markdown.Markdown
import org.jetbrains.jewel.markdown.extensions.github.strikethrough.GitHubStrikethroughRendererExtension
import org.jetbrains.jewel.markdown.extensions.github.tables.GfmTableMetrics
import org.jetbrains.jewel.markdown.extensions.github.tables.GfmTableStyling
import org.jetbrains.jewel.markdown.extensions.github.tables.GitHubTableRendererExtension
import org.jetbrains.jewel.markdown.rendering.MarkdownBlockRenderer
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling
import org.jetbrains.jewel.markdown.rendering.create
import org.jetbrains.jewel.ui.component.Text

/**
 * Where the Markdown drawn inside stands: the [folder] of its thread or project, which a file link and a picture
 * must be in, the folder [base] a relative address is read from, the [project] whose remembered picture hosts
 * apply (null: none can be remembered), and how a file of the folder is opened.
 */
class MarkdownPlace(val folder: java.nio.file.Path, val base: java.nio.file.Path = folder, val project: String? = null, val open: (FileTarget) -> Unit)

/** The place of the Markdown drawn inside; null where there is none, and then no file link opens. */
val LocalMarkdownPlace = androidx.compose.runtime.compositionLocalOf<MarkdownPlace?> { null }

/** Puts the copied text on the system clipboard. */
fun copyToClipboard(text: String) {
  CopyPasteManager.getInstance().setContents(StringSelection(text))
}

/** The styling and the renderer of Markdown inside a card. */
internal class CardMarkdown(val styling: MarkdownStyling, val renderer: MarkdownBlockRenderer)

internal val LocalCardMarkdown = androidx.compose.runtime.compositionLocalOf<CardMarkdown?> { null }

/** The Markdown of a note: what the agent says between two steps. It is that of a card with lines further apart ([ChatLook.NOTE_LINE]). */
internal val LocalNoteMarkdown = androidx.compose.runtime.compositionLocalOf<CardMarkdown?> { null }

/** The headings of a card, as [headingLook] says them. */
@OptIn(ExperimentalJewelApi::class)
private fun cardHeadings(base: androidx.compose.ui.text.TextStyle): MarkdownStyling.Heading {
  val body = base.fontSize.value
  return headings(base) { level -> headingLook(level, inCard = true, body)!! }
}

/** Headings drawn as [look] says for each level, with no rule under any. */
@OptIn(ExperimentalJewelApi::class)
private fun headings(base: androidx.compose.ui.text.TextStyle, look: (Int) -> HeadingLook): MarkdownStyling.Heading {
  fun inlines(look: HeadingLook) = org.jetbrains.jewel.markdown.rendering.InlinesStyling.create(
    base.copy(fontSize = look.size.sp, lineHeight = (look.size * 1.25f).sp, fontWeight = if (look.bold) FontWeight.SemiBold else null),
  )
  fun padding(look: HeadingLook) = androidx.compose.foundation.layout.PaddingValues(top = look.above.dp, bottom = look.below.dp)
  val none = Color.Unspecified
  return MarkdownStyling.Heading(
    look(1).let { MarkdownStyling.Heading.H1(inlines(it), 0.dp, none, 0.dp, padding(it)) },
    look(2).let { MarkdownStyling.Heading.H2(inlines(it), 0.dp, none, 0.dp, padding(it)) },
    look(3).let { MarkdownStyling.Heading.H3(inlines(it), 0.dp, none, 0.dp, padding(it)) },
    look(4).let { MarkdownStyling.Heading.H4(inlines(it), 0.dp, none, 0.dp, padding(it)) },
    look(5).let { MarkdownStyling.Heading.H5(inlines(it), 0.dp, none, 0.dp, padding(it)) },
    look(6).let { MarkdownStyling.Heading.H6(inlines(it), 0.dp, none, 0.dp, padding(it)) },
  )
}

/**
 * Sets up markdown drawing for everything inside: the platform's renderer with tables, strikethrough and bare links.
 * Images are not loaded and embedded HTML is not interpreted: drawing a message never fetches or runs anything.
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
fun ProvideChatMarkdown(content: @Composable () -> Unit) {
  val dark = JewelTheme.isDark
  val base = JewelTheme.defaultTextStyle
  // The body of an agent message: the IDE's text style, scaled so the IDE zoom still applies.
  val body = base.copy(fontSize = base.fontSize * (ChatLook.BODY_SP / 13f), lineHeight = base.fontSize * (ChatLook.BODY_SP / 13f) * ChatLook.BODY_LINE)
  val ground = inlineCodeGround(dark)
  // The body of a note: the text style itself at [ChatLook.NOTE_SP], so that the zoom applies here too.
  val note = base.copy(fontSize = base.fontSize * (ChatLook.NOTE_SP / 13f), lineHeight = base.fontSize * (ChatLook.NOTE_SP / 13f) * ChatLook.NOTE_LINE)
  fun styling(inCard: Boolean, card: androidx.compose.ui.text.TextStyle = base): MarkdownStyling {
    val quote = quoteColors(dark)
    val bar = Color(0xFF000000L or quote.bar.toLong())
    val text = if (inCard) card else body
    // Inline code of a message: 13 sp, on the rounded ground that [J3BlockRenderer] draws.
    val inlines = org.jetbrains.jewel.markdown.rendering.InlinesStyling.create(text).let { plain ->
      if (inCard) plain else org.jetbrains.jewel.markdown.rendering.InlinesStyling.create(text, inlineCode = plain.inlineCode.copy(fontSize = ChatLook.CODE_SP.sp, background = ground))
    }
    val gap = PLAN_ROW_GAP.dp
    // A quote and a rule in j3's own colours: the renderer's are those of a light page. The bar is 3 wide, the text
    // stands 10 from it, and nothing is drawn behind a quote. A quote in a quote has one more bar and the same text.
    return MarkdownStyling.create(
      baseTextStyle = text,
      inlinesStyling = inlines,
      // A message has the headings of board `Markdown`: see [headingLook].
      heading = if (inCard) cardHeadings(card) else headings(base) { level -> headingLook(level, inCard = false, body.fontSize.value)!! },
      blockQuote = MarkdownStyling.BlockQuote(
        padding = androidx.compose.foundation.layout.PaddingValues(start = 13.dp), lineWidth = 3.dp,
        lineColor = bar, pathEffect = null,
        strokeCap = androidx.compose.ui.graphics.StrokeCap.Butt, textColor = Color(0xFF000000L or quote.text.toLong()),
      ),
      thematicBreak = MarkdownStyling.ThematicBreak(androidx.compose.foundation.layout.PaddingValues(), 1.dp, bar),
      // An indented block of a message has code text of 13 sp; the rest of its style stays.
      code = MarkdownStyling.Code.create().let { code ->
        if (inCard) code else {
          val old = code.indented
          MarkdownStyling.Code(
            MarkdownStyling.Code.Indented.create(
              textStyle = old.editorTextStyle.copy(fontSize = codeSp(agentMessage = true).sp), padding = old.padding, shape = old.shape,
              background = old.background, borderWidth = old.borderWidth, borderColor = old.borderColor, fillWidth = old.fillWidth,
              scrollsHorizontally = old.scrollsHorizontally,
            ),
            code.fenced,
          )
        }
      },
      // Rows of a list in a message stand 6 apart; a card keeps the platform's spacing.
      list = if (inCard) MarkdownStyling.List.create(card) else MarkdownStyling.List(
        MarkdownStyling.List.Ordered.create(numberStyle = body.copy(lineHeightStyle = FULL_LEADING), itemVerticalSpacing = gap, itemVerticalSpacingTight = gap),
        MarkdownStyling.List.Unordered.create(bulletStyle = body.copy(fontWeight = FontWeight.Black, lineHeightStyle = FULL_LEADING), itemVerticalSpacing = gap, itemVerticalSpacingTight = gap),
      ),
    )
  }
  fun renderer(styling: MarkdownStyling, codeGround: Color? = null, fullRows: Boolean = false): MarkdownBlockRenderer {
    val extensions = chatRendererExtensions(GitHubTableRendererExtension(j3TableStyling(), styling))
    return J3BlockRenderer(styling, extensions, org.jetbrains.jewel.markdown.rendering.InlineMarkdownRenderer.create(extensions), codeGround, fullRows)
  }
  val styling = remember(JewelTheme.instanceUuid, dark, base) { styling(inCard = false) }
  val processor = remember { chatMarkdownProcessor() }
  val renderer = remember(styling) { renderer(styling, ground, fullRows = true) }
  // The same for a card, but for its headings: see [headingLook].
  val card = remember(JewelTheme.instanceUuid, dark, base) { styling(inCard = true).let { CardMarkdown(it, renderer(it)) } }
  val small = remember(JewelTheme.instanceUuid, dark, base) { styling(inCard = true, note).let { CardMarkdown(it, renderer(it)) } }
  androidx.compose.runtime.CompositionLocalProvider(LocalCardMarkdown provides card, LocalNoteMarkdown provides small) {
    ProvideMarkdownStyling(markdownStyling = styling, markdownProcessor = processor, markdownBlockRenderer = renderer, content = content)
  }
}

/**
 * Inside [ProvideChatMarkdown]: what is drawn in [content] is a page, the preview of a file. Its headings are as
 * [look] says for each level; everything else is drawn as in a card.
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
fun PageMarkdown(look: (Int) -> HeadingLook, content: @Composable () -> Unit) {
  val card = LocalCardMarkdown.current
  val base = JewelTheme.defaultTextStyle
  if (card == null) {
    content()
    return
  }
  val ground = inlineCodeGround(JewelTheme.isDark)
  val page = remember(card, base, ground) {
    // Inline code as the board draws it: 12, on a ground that [PageBlockRenderer] rounds.
    val inlines = org.jetbrains.jewel.markdown.rendering.InlinesStyling.create(base).let { plain ->
      org.jetbrains.jewel.markdown.rendering.InlinesStyling.create(base, inlineCode = plain.inlineCode.copy(fontSize = 12.sp, background = ground))
    }
    val styling = MarkdownStyling.create(
      paragraph = MarkdownStyling.Paragraph.create(inlines),
      heading = headings(base, look), blockQuote = card.styling.blockQuote, thematicBreak = card.styling.thematicBreak,
    )
    val extensions = chatRendererExtensions(GitHubTableRendererExtension(j3TableStyling(), styling))
    CardMarkdown(styling, J3BlockRenderer(styling, extensions, org.jetbrains.jewel.markdown.rendering.InlineMarkdownRenderer.create(extensions), ground))
  }
  androidx.compose.runtime.CompositionLocalProvider(LocalCardMarkdown provides page, content = content)
}

/**
 * An agent's message. It is parsed off the UI thread; until the first parse is in, the text is shown as it is, so a
 * message is never blank. Top-level code blocks are drawn by j3, everything else by the markdown renderer. Must be
 * inside [ProvideChatMarkdown]. In a [card], which is everywhere but in a message of the agent's own, a heading is
 * one step above the text: see [headingLook]. A [note] is drawn as in a card, with lines further apart. [onLink], when
 * given, is all that a click on a link does.
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
fun MarkdownMessage(markdown: String, modifier: Modifier = Modifier, card: Boolean = true, note: Boolean = false, onLink: ((String) -> Unit)? = null) {
  val inCard = if (note) LocalNoteMarkdown.current ?: LocalCardMarkdown.current else LocalCardMarkdown.current.takeIf { card }
  if (inCard != null) {
    ProvideMarkdownStyling(markdownStyling = inCard.styling, markdownProcessor = JewelTheme.markdownProcessor, markdownBlockRenderer = inCard.renderer) {
      MarkdownBody(markdown, modifier, onLink)
    }
  }
  else {
    androidx.compose.runtime.CompositionLocalProvider(LocalCodeSp provides codeSp(agentMessage = true)) { MarkdownBody(markdown, modifier, onLink) }
  }
}

@OptIn(ExperimentalJewelApi::class)
@Composable
private fun MarkdownBody(markdown: String, modifier: Modifier, onLink: ((String) -> Unit)? = null) {
  // The boxes of task lists as marks: see [taskMarks]. What is copied from a message is the text as the agent wrote it.
  val text = remember(markdown) { taskMarks(markdown) }
  val processor = JewelTheme.markdownProcessor
  var parts by remember { mutableStateOf(ParsedMessages.get(text)) }
  LaunchedEffect(text) {
    // While a message is arriving the last parse stays on screen until the next one is ready.
    // Text the parser cannot take is kept as unreadable, so it is neither read nor logged again; never an earlier version in its place.
    parts = ParsedMessages.get(text) ?: withContext(Dispatchers.Default) { readMarkdown(text, processor) }.also { ParsedMessages.put(text, it) }
  }
  val place = LocalMarkdownPlace.current
  val preview = j3.ui.web.LocalPreview.current
  val shown = parts
  if (shown == null) {
    Text(text, modifier)
    return
  }
  Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
    for (part in shown) {
      when (part) {
        // A link is followed only when it is clicked: a web link in the browser, a thread link to its thread in this j3, nothing else.
        is MarkdownPart.Blocks -> Markdown(part.blocks, text, onUrlClick = { url ->
          // A caller with a rule of its own for links: the notes of a release open only https.
          if (onLink != null) onLink(url)
          else when (val act = j3.ui.linkAct(url)) {
            is j3.ui.LinkAct.Browse -> if (preview == null) BrowserUtil.browse(act.url) else preview.link(act.url)
            is j3.ui.LinkAct.Thread -> j3.ui.ThreadLinks.open(act.id)
            // A file of the thread's folder opens in its tab, at its line; anything else, nothing.
            j3.ui.LinkAct.Nothing -> place?.let { here -> fileTarget(url, here.folder, here.base)?.let(here.open) }
          }
        })
        is MarkdownPart.Code -> CodeBlock(part)
        is MarkdownPart.Unreadable -> {
          // The text as it was written, before anything was read in it.
          Text(markdown, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = LocalCodeSp.current.sp)
          Text(UNREADABLE_MARKDOWN, color = JewelTheme.globalColors.text.info, fontSize = 12.sp)
        }
      }
    }
  }
}

/**
 * A fenced block: its language at the left of its head, `Copy` at the right, and the code in the colours a file tab
 * gives that language. The text is drawn at once and plain; the colours are worked out off the UI thread and follow,
 * while the block arrives at most every [HIGHLIGHT_EVERY_MS]. A `diff` block has the theme's grounds behind the
 * lines it adds and removes.
 */
@Composable
internal fun CodeBlock(block: MarkdownPart.Code) {
  val language = diagramLanguage(block.language)
  if (language != null) {
    DiagramCard(block, diagramKey(language, block.code, JewelTheme.isDark))
    return
  }
  val label = remember(block.language, if (block.language.isBlank()) firstLineOf(block.code) else "") {
    blockLabel(block.language, block.code)
  }
  CodeCard(block, label, tools = { CopyButton({ block.code }) })
}

/** Keep the header and its keyboard focus when a diagram switches between the drawing and its source. */
@Composable
internal fun CodeCard(
  block: MarkdownPart.Code,
  label: String,
  tools: @Composable RowScope.() -> Unit,
  foot: (@Composable () -> Unit)? = null,
  body: @Composable () -> Unit = { CodeBody(block) },
) {
  val kit = LocalKit.current
  val shape = RoundedCornerShape(KitRadius.dp.popup)
  Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, kit.colors.border, shape)) {
    DisableSelection {
      Row(
        Modifier.fillMaxWidth().background(kit.colors.surfaceSunken)
          .padding(horizontal = KitSpace.dp.s2 + KitSpace.dp.s0_5, vertical = KitSpace.dp.s1),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        BasicText(label, Modifier.weight(1f), style = kit.text.secondary.copy(color = kit.colors.inkMuted),
                  maxLines = 1, overflow = TextOverflow.Ellipsis)
        tools()
      }
    }
    body()
    foot?.invoke()
  }
}

@Composable
private fun CodeBody(block: MarkdownPart.Code) {
  val codeSize = LocalCodeSp.current
  val code = block.code
  // A block with no word after its fence is told by the shebang of its first line, which may still be arriving.
  val fileName = remember(block.language, if (block.language.isBlank()) firstLineOf(code) else "") { blockFile(block.language, code) }
  val generation by CodeColors.generation.collectAsState()
  // Plain at first, also for a block whose colours are kept: its texts are made off the UI thread like any other's.
  var colored by remember(fileName, generation) { mutableStateOf<ColoredCode?>(null) }
  val latest = rememberUpdatedState(code)
  if (fileName != null) LaunchedEffect(fileName, generation) {
    var last: Long? = null
    // One text at a time, and always the newest: what arrived while colours were worked out is skipped.
    snapshotFlow { latest.value }.conflate().collect { text ->
      val known = CodeColors.cache.get(text, fileName, generation)
      if (known == null) delay(highlightWait(System.currentTimeMillis(), last))
      colored = withContext(Dispatchers.Default) {
        val spans = known ?: platformSpans(text, fileName).also { CodeColors.cache.put(text, fileName, generation, it) }
        val colors = Highlighted(text, spans, if (fileName == DIFF_FILE && highlightable(text)) diffSides(text) else emptyList())
        // The texts to draw are made here too: the UI thread only picks one, and adds the plain new end of a block that arrives.
        ColoredCode(colors, codeText(text, spans), codeText(text, settledSpans(colors)))
      }
      if (known == null) last = System.currentTimeMillis()
    }
  }
  val shown = colored
  val text = remember(code, shown) {
    when (drawnAs(code, shown?.colors)) {
      Drawn.SAME -> shown?.whole ?: AnnotatedString(code)
      Drawn.GROWN -> shown?.settled?.plus(AnnotatedString(code.substring(shown.colors.code.length))) ?: AnnotatedString(code)
      Drawn.PLAIN -> AnnotatedString(code)
    }
  }
  val sides = remember(code, shown) { diffSidesFor(code, shown?.colors) }
  // The ground and the plain text are the scheme's, as the token colours are: a dark theme may have a light scheme.
  val grounds = remember(generation) { codeGrounds() }
  val added = grounds.added?.let { Color(it) } ?: j3.ui.shadeColor(j3.ui.J3Palette.green).copy(alpha = 0.16f)
  val removed = grounds.removed?.let { Color(it) } ?: j3.ui.shadeColor(j3.ui.J3Palette.red).copy(alpha = 0.16f)
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  Text(
    text, color = Color(grounds.text), fontFamily = FontFamily.Monospace, fontSize = codeSize.sp, softWrap = false,
    onTextLayout = { if (sides.isNotEmpty()) layout = it },
    modifier = Modifier.fillMaxWidth().background(Color(grounds.ground)).horizontalScroll(rememberScrollState()).padding(vertical = 10.dp)
      .drawBehind {
        // Each line of the code is one line of the layout: nothing wraps. The ground runs to the edge of the block.
        val lines = layout ?: return@drawBehind
        for (line in 0 until minOf(lines.lineCount, sides.size)) {
          val ground = when (sides[line]) {
            DiffSide.ADDED -> added
            DiffSide.REMOVED -> removed
            null -> continue
          }
          val top = lines.getLineTop(line)
          drawRect(ground, Offset(-size.width, top), Size(size.width * 3 + 4000.dp.toPx(), lines.getLineBottom(line) - top))
        }
      }
      .padding(horizontal = 12.dp),
  )
}

/**
 * What was coloured last, with the texts to draw made off the UI thread: [whole] for the very text, [settled] for
 * when it has grown since.
 */
private class ColoredCode(val colors: Highlighted, val whole: AnnotatedString, val settled: AnnotatedString)

/** The code with its spans as the text to draw. */
private fun codeText(code: String, spans: List<Span>): AnnotatedString {
  if (spans.isEmpty()) return AnnotatedString(code)
  return buildAnnotatedString {
    append(code)
    for (span in spans) {
      if (span.end > code.length) break
      addStyle(
        SpanStyle(color = Color(span.color), fontWeight = if (span.bold) FontWeight.Bold else null, fontStyle = if (span.italic) FontStyle.Italic else null),
        span.start, span.end,
      )
    }
  }
}

/** A table as the boards draw it: the words of its head stand at the left, as the words of its rows do. */
@OptIn(ExperimentalJewelApi::class)
private fun j3TableStyling(): GfmTableStyling = GfmTableStyling.create(metrics = GfmTableMetrics.create(headerDefaultCellContentAlignment = Alignment.Start))

/**
 * What j3 adds to the renderer of markdown, in a message, a card and a page: [table], struck-through text, and
 * [GfmRenderers] (alerts, details, footnotes, the kept inline tags, HTML blocks and tables, and pictures through
 * [PictureRenderer]). The platform's own image extension is never given. A picture of the thread's folder is read
 * from the disk, through no link; a picture from the web is fetched only after the user presses Load under it, or
 * at once for a host the user said to always load from for that project (plan 2026-12-01, ruling 1). Nothing else
 * is fetched, and no other file is opened.
 */
internal fun chatRendererExtensions(table: org.jetbrains.jewel.markdown.extensions.MarkdownRendererExtension): List<org.jetbrains.jewel.markdown.extensions.MarkdownRendererExtension> =
  listOf(table, GitHubStrikethroughRendererExtension) + GfmRenderers.blocks + GfmRenderers

/** Whether a click on a link to [url] opens the browser: only an address of the web. A file, and anything else, opens nothing. */
fun opensInBrowser(url: String): Boolean = url.startsWith("http://") || url.startsWith("https://")

/**
 * Inside [ProvideChatMarkdown]: the body of a plan card, as its board draws it. The rows of a list stand 6 apart;
 * with [soft], the text of a paragraph is the softer grey of the line that closes a plan. Everything else as in a card.
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
fun PlanMarkdown(soft: Boolean, content: @Composable () -> Unit) {
  val card = LocalCardMarkdown.current
  val base = JewelTheme.defaultTextStyle
  if (card == null) {
    content()
    return
  }
  val grey = j3.ui.shadeColor(j3.ui.J3Palette.soft)
  val plan = remember(card, base, soft, grey) {
    val ordered = card.styling.list.ordered
    val unordered = card.styling.list.unordered
    val styling = MarkdownStyling.create(
      paragraph = if (soft) MarkdownStyling.Paragraph.create(org.jetbrains.jewel.markdown.rendering.InlinesStyling.create(base.copy(color = grey))) else card.styling.paragraph,
      heading = card.styling.heading, blockQuote = card.styling.blockQuote, thematicBreak = card.styling.thematicBreak,
      list = MarkdownStyling.List(
        MarkdownStyling.List.Ordered(ordered.numberStyle, ordered.numberContentGap, ordered.numberMinWidth, ordered.numberTextAlign, PLAN_ROW_GAP.dp, PLAN_ROW_GAP.dp, ordered.padding, ordered.numberFormatStyles),
        MarkdownStyling.List.Unordered(unordered.bullet, unordered.bulletStyle, unordered.bulletContentGap, PLAN_ROW_GAP.dp, PLAN_ROW_GAP.dp, unordered.padding, unordered.markerMinWidth, unordered.bulletCharStyles),
      ),
    )
    CardMarkdown(styling, J3BlockRenderer(styling, chatRendererExtensions(GitHubTableRendererExtension(j3TableStyling(), styling))))
  }
  androidx.compose.runtime.CompositionLocalProvider(LocalCardMarkdown provides plan, content = content)
}

/** How far the rows of a list stand apart in a plan card. */
const val PLAN_ROW_GAP = 6
