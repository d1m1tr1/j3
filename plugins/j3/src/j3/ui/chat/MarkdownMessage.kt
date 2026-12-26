package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.text.TextStyle
import j3.ui.kit.KitValues
import org.jetbrains.jewel.markdown.rendering.InlinesStyling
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
class MarkdownPlace(
  val folder: java.nio.file.Path,
  val base: java.nio.file.Path = folder,
  val project: String? = null,
  private val reveal: ((java.nio.file.Path) -> Unit)? = null,
  val open: (FileTarget) -> Unit,
) {
  internal fun externalPath(url: String): java.nio.file.Path? =
    if (reveal == null) null else localRevealPath(url)?.takeUnless { it.startsWith(folder.normalize()) }

  fun follow(url: String) {
    val target = fileTarget(url, folder, base)
    if (target != null) open(target)
    else if (reveal != null) externalPath(url)?.let(reveal)
  }
}

/** The place of the Markdown drawn inside; null where there is none, and then no file link opens. */
val LocalMarkdownPlace = androidx.compose.runtime.compositionLocalOf<MarkdownPlace?> { null }

/** Puts the copied text on the system clipboard. */
fun copyToClipboard(text: String) {
  CopyPasteManager.getInstance().setContents(StringSelection(text))
}

/** The styling and the renderer of Markdown inside a card. */
internal class CardMarkdown(val styling: MarkdownStyling, val renderer: MarkdownBlockRenderer)

internal val LocalCardMarkdown = androidx.compose.runtime.compositionLocalOf<CardMarkdown?> { null }

private val LocalNoteMarkdown = androidx.compose.runtime.compositionLocalOf<CardMarkdown?> { null }

/** All Markdown contexts share the editor face and the same code size, including links and headings. */
@OptIn(ExperimentalJewelApi::class)
private fun KitValues.inlines(style: TextStyle): InlinesStyling = InlinesStyling.create(
  textStyle = style,
  inlineCode = text.code.toSpanStyle().copy(background = colors.surfaceControl),
  strongEmphasis = SpanStyle(fontWeight = text.chatStrong.fontWeight),
  link = SpanStyle(color = colors.link),
)

/** A file preview supplies its own heading sizes. In chat the kit sets both size and line height. */
@OptIn(ExperimentalJewelApi::class)
private fun KitValues.headings(base: TextStyle, page: Boolean = false, look: (Int) -> HeadingLook): MarkdownStyling.Heading {
  fun inlines(look: HeadingLook) = this.inlines(
    if (page) base.copy(fontSize = look.size.sp, lineHeight = (look.size * 1.25f).sp, fontWeight = if (look.bold) FontWeight.SemiBold else null)
    else base,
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
  val kit = LocalKit.current
  val ground = kit.colors.surfaceControl
  fun styling(inCard: Boolean): MarkdownStyling {
    val text = kit.text.markdownText(inCard)
    val heading = if (inCard) kit.text.heading else kit.text.chatStrong
    val gap = KitSpace.dp.s1_5
    return MarkdownStyling.create(
      baseTextStyle = text,
      inlinesStyling = kit.inlines(text),
      heading = kit.headings(heading) { level -> headingLook(level, inCard, text.fontSize.value) },
      blockQuote = MarkdownStyling.BlockQuote(
        padding = androidx.compose.foundation.layout.PaddingValues(start = KitSpace.dp.s3), lineWidth = KitSpace.dp.s0_5,
        lineColor = kit.colors.borderStrong, pathEffect = null,
        strokeCap = androidx.compose.ui.graphics.StrokeCap.Butt, textColor = kit.colors.inkMuted,
      ),
      thematicBreak = MarkdownStyling.ThematicBreak(androidx.compose.foundation.layout.PaddingValues(), KitSpace.stroke, kit.colors.borderStrong),
      code = MarkdownStyling.Code.create().let { code ->
        val old = code.indented
        MarkdownStyling.Code(
          MarkdownStyling.Code.Indented.create(
            textStyle = kit.text.code, padding = old.padding, shape = old.shape,
            background = kit.colors.surfaceSunken, borderWidth = old.borderWidth, borderColor = kit.colors.border, fillWidth = old.fillWidth,
            scrollsHorizontally = old.scrollsHorizontally,
          ),
          code.fenced,
        )
      },
      list = MarkdownStyling.List(
        MarkdownStyling.List.Ordered.create(numberStyle = text, itemVerticalSpacing = gap, itemVerticalSpacingTight = gap),
        MarkdownStyling.List.Unordered.create(bulletStyle = text.copy(fontWeight = FontWeight.Black), itemVerticalSpacing = gap, itemVerticalSpacingTight = gap),
      ),
    )
  }
  fun renderer(styling: MarkdownStyling, codeGround: Color? = null, fullRows: Boolean = false): MarkdownBlockRenderer {
    val extensions = chatRendererExtensions(GitHubTableRendererExtension(j3TableStyling(), styling))
    return J3BlockRenderer(styling, extensions, org.jetbrains.jewel.markdown.rendering.InlineMarkdownRenderer.create(extensions), codeGround, fullRows)
  }
  val styling = remember(JewelTheme.instanceUuid, kit) { styling(inCard = false) }
  val processor = remember { chatMarkdownProcessor() }
  val renderer = remember(styling) { renderer(styling, ground, fullRows = true) }
  // A note keeps the card style even inside a separately styled plan or file preview.
  val card = remember(JewelTheme.instanceUuid, kit) { styling(inCard = true).let { CardMarkdown(it, renderer(it)) } }

  androidx.compose.runtime.CompositionLocalProvider(LocalCardMarkdown provides card, LocalNoteMarkdown provides card) {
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
  val kit = LocalKit.current
  val base = kit.text.body
  if (card == null) {
    content()
    return
  }
  val ground = kit.colors.surfaceControl
  val page = remember(card, kit, ground) {
    val styling = MarkdownStyling.create(
      paragraph = MarkdownStyling.Paragraph.create(kit.inlines(base)),
      heading = kit.headings(base, page = true, look = look), blockQuote = card.styling.blockQuote, thematicBreak = card.styling.thematicBreak,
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
 * one step above the text: see [headingLook]. A [note] uses the body style of a card. [onLink], when
 * given, is all that a click on a link does.
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
fun MarkdownMessage(markdown: String, modifier: Modifier = Modifier, card: Boolean = true, note: Boolean = false, onLink: ((String) -> Unit)? = null) {
  val inCard = if (note) LocalNoteMarkdown.current ?: LocalCardMarkdown.current else LocalCardMarkdown.current.takeIf { card }
  if (inCard != null) {
    ProvideMarkdownStyling(markdownStyling = inCard.styling, markdownProcessor = JewelTheme.markdownProcessor, markdownBlockRenderer = inCard.renderer) {
      MarkdownBody(markdown, modifier, inCard.styling.paragraph.inlinesStyling.textStyle, onLink)
    }
  }
  else {
    MarkdownBody(markdown, modifier, LocalKit.current.text.chat, onLink)
  }
}

@OptIn(ExperimentalJewelApi::class)
@Composable
private fun MarkdownBody(markdown: String, modifier: Modifier, fallback: TextStyle, onLink: ((String) -> Unit)? = null) {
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
  val linkSetting = remember { runCatching { j3.settings.J3SettingsService.getInstance().values }.getOrNull() }?.collectAsState()?.value?.linkOpen ?: j3.settings.LinkOpen.SYSTEM
  val linkHandler = remember(preview, linkSetting, onLink) {
    if (onLink != null) null
    else ThreadLinkHandler(
      onOpen = { url, button, modifier, tooltipSawLocal ->
        when (val act = j3.ui.linkAct(url)) {
          is j3.ui.LinkAct.Browse -> {
            if (preview != null) preview.link(act.url, button, modifier, tooltipSawLocal)
            else if (j3.ui.web.decideLink(act.url, local = false, button, modifier, linkSetting, browser = false) == j3.ui.web.LinkTarget.SYSTEM) {
              BrowserUtil.browse(act.url)
            }
          }
          is j3.ui.LinkAct.Thread -> j3.ui.ThreadLinks.open(act.id)
          j3.ui.LinkAct.Nothing -> place?.follow(url)
        }
      },
      onMenu = { url ->
        val anchor = j3.ui.web.captureMenuAnchor()
        if (preview != null) preview.openMenu(url, linkSetting, anchor)
        else {
          val entries = j3.ui.web.linkMenuEntries(local = false, linkSetting, browser = false)
          j3.ui.web.showThreadLinkMenu(entries, anchor) { act ->
            when (act) {
              j3.ui.web.LinkMenuAct.SYSTEM, j3.ui.web.LinkMenuAct.J3 -> BrowserUtil.browse(url)
              j3.ui.web.LinkMenuAct.COPY -> copyToClipboard(url)
            }
          }
        }
      },
      tooltip = { url ->
        val enabled = preview != null && j3.ui.web.browserEnabled()
        val local = if (!enabled) false else j3.ui.web.knownLocalPreview(url)
        val agent = preview?.agentName() ?: "the agent"
        j3.ui.web.linkTooltip(url, local, linkSetting, enabled, agentName = agent)
      },
      resolveLocal = { url ->
        if (preview != null && j3.ui.web.browserEnabled()) j3.ui.web.resolveLocalPreviewForTooltip(url) else null
      },
    )
  }
  val shown = parts
  if (shown == null) {
    Text(text, modifier, style = fallback)
    return
  }
  androidx.compose.runtime.CompositionLocalProvider(LocalThreadLinkHandler provides linkHandler) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2 + KitSpace.dp.s0_5)) {
      for (part in shown) {
        when (part) {
          // Follow a link only when the user clicks it.
          is MarkdownPart.Blocks -> Markdown(part.blocks, text, onUrlClick = { url ->
            // A caller with a rule of its own for links: the notes of a release open only https.
            if (onLink != null) onLink(url)
            else when (val act = j3.ui.linkAct(url)) {
              is j3.ui.LinkAct.Browse -> if (preview == null) BrowserUtil.browse(act.url) else preview.link(act.url)
              is j3.ui.LinkAct.Thread -> j3.ui.ThreadLinks.open(act.id)
              j3.ui.LinkAct.Nothing -> place?.follow(url)
            }
          })
          is MarkdownPart.Code -> CodeBlock(part)
          is MarkdownPart.Unreadable -> {
            // The text as it was written, before anything was read in it.
            Text(markdown, style = LocalKit.current.text.code)
            Text(UNREADABLE_MARKDOWN, color = LocalKit.current.colors.inkMuted, style = LocalKit.current.text.secondary)
          }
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
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Column(Modifier.fillMaxWidth().clip(shape).border(KitSpace.stroke, kit.colors.border, shape)) {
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
  val kit = LocalKit.current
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
  val added = grounds.added?.let { Color(it) } ?: kit.colors.diffAdded
  val removed = grounds.removed?.let { Color(it) } ?: kit.colors.diffRemoved
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  Text(
    text, color = Color(grounds.text), style = kit.text.code, softWrap = false,
    onTextLayout = { if (sides.isNotEmpty()) layout = it },
    modifier = Modifier.fillMaxWidth().background(Color(grounds.ground)).horizontalScroll(rememberScrollState()).padding(vertical = KitSpace.dp.s2 + KitSpace.dp.s0_5)
      .drawBehind {
        // Each line of the code is one line of the layout: nothing wraps. The ground runs to the edge of the block.
        val lines = layout ?: return@drawBehind
        for (line in 0 until minOf(lines.lineCount, sides.size)) {
          val ground = when (sides[line]) {
            DiffSide.ADDED -> added
            DiffSide.REMOVED -> removed
            null -> continue
          } ?: continue
          val top = lines.getLineTop(line)
          drawRect(ground, Offset(-size.width, top), Size(size.width * 3, lines.getLineBottom(line) - top))
        }
      }
      .padding(horizontal = KitSpace.dp.s3),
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
  val kit = LocalKit.current
  val base = kit.text.body
  if (card == null) {
    content()
    return
  }
  val grey = kit.colors.inkMuted
  val plan = remember(card, base, soft, grey) {
    val ordered = card.styling.list.ordered
    val unordered = card.styling.list.unordered
    val styling = MarkdownStyling.create(
      paragraph = if (soft) MarkdownStyling.Paragraph.create(kit.inlines(base.copy(color = grey))) else card.styling.paragraph,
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
const val PLAN_ROW_GAP = KitSpace.s1_5
