package j3.ui.chat

import org.commonmark.node.Block
import org.commonmark.node.Code
import org.commonmark.node.CustomBlock
import org.commonmark.node.CustomNode
import org.commonmark.node.Delimited
import org.commonmark.node.HardLineBreak
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.Paragraph
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import org.commonmark.parser.block.AbstractBlockParser
import org.commonmark.parser.block.AbstractBlockParserFactory
import org.commonmark.parser.block.BlockContinue
import org.commonmark.parser.block.BlockStart
import org.commonmark.parser.block.MatchedBlockParser
import org.commonmark.parser.block.ParserState
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.WithInlineMarkdown
import org.jetbrains.jewel.markdown.WithTextContent
import org.jetbrains.jewel.markdown.extensions.MarkdownBlockProcessorExtension
import org.jetbrains.jewel.markdown.extensions.MarkdownDelimitedInlineProcessorExtension
import org.jetbrains.jewel.markdown.extensions.MarkdownProcessorExtension
import org.jetbrains.jewel.markdown.extensions.github.alerts.GitHubAlert
import org.jetbrains.jewel.markdown.processing.MarkdownProcessor
import org.jetbrains.jewel.markdown.processing.readInlineMarkdown
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Path

/*
 * What j3 reads in Markdown beyond the platform's parser, as GitHub draws it: alerts, footnotes, emoji shortcodes,
 * the few HTML tags GitHub keeps, and links that go somewhere j3 can follow. An agent's text is not trusted: nothing
 * here fetches, opens or runs anything, and a tag outside the kept few is shown as the text it is.
 */

/** The five alerts of GitHub (`> [!NOTE]` …), with the word their head says. */
enum class AlertKind(val title: String) { NOTE("Note"), TIP("Tip"), IMPORTANT("Important"), WARNING("Warning"), CAUTION("Caution") }

/** The colour of an alert's bar, icon and head, `0xRRGGBB`. The board's for Note and Warning in the dark. */
fun alertColor(kind: AlertKind, dark: Boolean): Int = when (kind) {
  AlertKind.NOTE -> if (dark) 0x6B9BFA else 0x2F5BD3
  AlertKind.TIP -> if (dark) 0x5FB865 else 0x2E7D32
  AlertKind.IMPORTANT -> if (dark) 0xB392F0 else 0x8250DF
  AlertKind.WARNING -> if (dark) 0xE0A84A else 0x9A6700
  AlertKind.CAUTION -> if (dark) 0xF0716B else 0xC62828
}

/** The line icon of an alert: the paths of a 16 px drawing, stroked 1.3 wide as j3's icons are. */
fun alertIcon(kind: AlertKind): List<String> = when (kind) {
  AlertKind.NOTE -> listOf("M13.5 8a5.5 5.5 0 1 1-11 0a5.5 5.5 0 1 1 11 0Z", "M8 7.2V11", "M8 5h.01")
  AlertKind.TIP -> listOf("M8 2a4 4 0 0 0-2.5 7.1c.6.5 1 1.2 1 1.9h3c0-.7.4-1.4 1-1.9A4 4 0 0 0 8 2Z", "M6.3 12.7h3.4", "M6.8 14.3h2.4")
  AlertKind.IMPORTANT -> listOf("M2.5 3h11v8H7l-3 2.5V11H2.5Z", "M8 5v3", "M8 9.7h.01")
  AlertKind.WARNING -> listOf("M8 2.5l6 10.5H2Z", "M8 6.5v3", "M8 11.5h.01")
  AlertKind.CAUTION -> listOf("M5.5 2h5L14 5.5v5L10.5 14h-5L2 10.5v-5Z", "M8 5v3.5", "M8 10.8h.01")
}

/** An alert as the renderer draws it: its kind and what it holds. */
class Alert(val kind: AlertKind, val blocks: List<MarkdownBlock>)

/** [block] as an alert; null for any other block. */
@OptIn(ExperimentalJewelApi::class)
fun alertOf(block: MarkdownBlock): Alert? = when (block) {
  is GitHubAlert.Note -> Alert(AlertKind.NOTE, block.content)
  is GitHubAlert.Tip -> Alert(AlertKind.TIP, block.content)
  is GitHubAlert.Important -> Alert(AlertKind.IMPORTANT, block.content)
  is GitHubAlert.Warning -> Alert(AlertKind.WARNING, block.content)
  is GitHubAlert.Caution -> Alert(AlertKind.CAUTION, block.content)
  else -> null
}

/** One footnote: the number its mentions show, and what it says. */
data class Footnote(val number: Int, val blocks: List<MarkdownBlock>)

/** The footnotes of a text, at its end, in the order of their numbers. */
data class FootnotesBlock(val entries: List<Footnote>) : MarkdownBlock.CustomBlock

/** A `<details>` of the text: its [summary] in words, whether it is [open] at first, and what it folds. */
data class DetailsBlock(val summary: String, val open: Boolean, val children: List<MarkdownBlock>) : MarkdownBlock.CustomBlock

/** The side a block of HTML stands to (`align`): only the three GitHub keeps. */
enum class HtmlAlign { LEFT, CENTER, RIGHT }

/** A block of HTML that holds blocks: a `<div>`, or a paragraph or heading set to a side with `align`. */
data class AlignedBlock(val align: HtmlAlign?, val children: List<MarkdownBlock>) : MarkdownBlock.CustomBlock

/** A cell of an HTML table: whether it is a head cell, its side, and its words. */
data class HtmlCell(val header: Boolean, val align: HtmlAlign?, val content: List<InlineMarkdown>)

/** A `<table>`: its rows, each as many cells wide as the widest. */
data class HtmlTableBlock(val rows: List<List<HtmlCell>>) : MarkdownBlock.CustomBlock

/** The most cells a table is filled up to, to make its rows as wide as the widest: past it, rows keep the cells they have. */
const val HTML_TABLE_CELLS_MAX = 10_000

/** The deepest HTML blocks go in one another; deeper tags are shown as text. */
const val HTML_DEPTH_MAX = 16

/** The inline tags that are kept, and the mention of a footnote, which is drawn as a raised number. */
enum class SpanKind { SUB, SUP, KBD, NOTE, FILE }

/**
 * A stretch of a line inside a kept inline tag, the number of a footnote's mention ([SpanKind.NOTE]), or a code
 * span that names a file, with the link to the file around it ([SpanKind.FILE]).
 */
@OptIn(ExperimentalJewelApi::class)
data class HtmlSpan(val kind: SpanKind, override val inlineContent: List<InlineMarkdown>) : InlineMarkdown.CustomDelimitedNode {
  override val openingDelimiter: String get() = ""
}

/** Where a link goes, by its address alone. */
enum class LinkKind { WEB, THREAD, FILE, NONE }

/** A scheme in front of an address: `https:`, `javascript:`. One letter is a drive of Windows, not a scheme. */
private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]+:")

/**
 * Where a link to [destination] goes: the web (`http`, `https`), a thread of j3, or a file (a path, `file:`). Any
 * other address (`javascript:`, `mailto:`, `#heading`, `//host`) goes nowhere and is drawn as plain text.
 */
fun linkKind(destination: String): LinkKind {
  val address = destination.trim()
  return when {
    address.isEmpty() || address.startsWith("#") || address.startsWith("//") -> LinkKind.NONE
    opensInBrowser(address) -> LinkKind.WEB
    j3.ui.threadOfLink(address) != null -> LinkKind.THREAD
    address.startsWith("file:", ignoreCase = true) -> LinkKind.FILE
    SCHEME.containsMatchIn(address) -> LinkKind.NONE
    else -> LinkKind.FILE
  }
}

/** A file a link opens: its [path] from the top of the folder, with `/`, and its [line] when the link names one. */
data class FileTarget(val path: String, val line: Int?)

private val LINE_FRAGMENT = Regex("^L(\\d{1,7})(?:-L?\\d{1,7})?$")

/**
 * The file of [folder] that a link to [url] opens, at its line for `#L12` (and `#L12-L20`). A relative address is
 * read from [base], the folder of the text. Null for an address that is no file, or one outside [folder]: the disk
 * is not asked, the tab that opens it asks.
 */
fun fileTarget(url: String, folder: Path, base: Path = folder): FileTarget? {
  if (linkKind(url) != LinkKind.FILE) return null
  val address = url.trim()
  val fragment = address.substringAfter('#', "")
  val line = LINE_FRAGMENT.matchEntire(fragment)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
  val bare = address.substringBefore('#').substringBefore('?')
  val path = try {
    if (bare.startsWith("file:", ignoreCase = true)) Path.of(URI(bare)).normalize()
    else {
      val decoded = URLDecoder.decode(bare.replace("+", "%2B"), Charsets.UTF_8)
      if (decoded.isEmpty() || decoded.contains('\u0000')) return null
      val given = Path.of(decoded)
      (if (given.isAbsolute) given else base.resolve(given)).normalize()
    }
  }
  catch (e: Exception) {
    return null
  }
  val top = folder.normalize()
  if (!path.startsWith(top) || path == top) return null
  return FileTarget(top.relativize(path).joinToString("/"), line)
}

/** Only an absolute local path or file URI can ask to show a file outside the project. */
internal fun localRevealPath(url: String, windows: Boolean = j3.agents.ON_WINDOWS): Path? {
  if (windows) drivePath(url)?.let { return runCatching { Path.of(it).normalize() }.getOrNull()?.takeIf { path -> path.isAbsolute && path.parent != null } }
  val address = when {
    url.startsWith("file:/", ignoreCase = true) -> url
    url.startsWith("/") && !url.startsWith("//") -> "file:$url"
    else -> return null
  }
  val uri = runCatching { URI(address.substringBefore('#')) }.getOrNull() ?: return null
  if (uri.rawAuthority != null || uri.rawQuery != null) return null
  val decoded = uri.path ?: return null
  if (decoded.startsWith("//") || '\\' in decoded || decoded.any { it.isISOControl() }) return null
  return runCatching { Path.of(uri).normalize() }.getOrNull()?.takeIf { it.isAbsolute && it.parent != null }
}

private val DRIVE_PATH = Regex("^[A-Za-z]:/[^:]+$")

/** The file on a drive of Windows that a link to [url] names as `C:/…` or `C:\…`, with `/`. Null for any other address. */
internal fun drivePath(url: String): String? {
  val decoded = runCatching { URLDecoder.decode(url.trim().substringBefore('#').replace("+", "%2B"), Charsets.UTF_8) }.getOrNull() ?: return null
  if (decoded.any { it.isISOControl() || it in "?*<>|\"" }) return null
  return decoded.replace('\\', '/').takeIf(DRIVE_PATH::matches)
}

private const val CODE_LINK_MAX = 300
private val CODE_LINK_LINE = Regex(":(\\d{1,7})(?::\\d{1,7})?$")
private val CODE_LINK_HOST = Regex("(?i)[a-z0-9-]+(\\.[a-z0-9-]+)*\\.(com|org|net|io|dev|ai|app|co|edu|gov)")
private val CODE_LINK_NAME = Regex(".+\\.[A-Za-z][A-Za-z0-9]{0,9}$")

/**
 * The address of the file that the words of a code span name, as [fileTarget] reads it; null when they name none.
 * A file here is a path with a folder and a name that has an ending: `docs/plans/work.md`, `src/A.kt:12`. A line
 * after the name is the line to open at. A name alone, a folder, a branch, a command, a pattern, a call, a package
 * with a scope and a web address are no file. The disk is not asked: the tab that opens the file asks.
 */
fun codeFileLink(code: String): String? {
  val words = code.trim().removePrefix("./")
  if (words.isEmpty() || words.length > CODE_LINK_MAX || words.startsWith("~") || words.startsWith("-") || words.startsWith("@")) return null
  if ("//" in words || words.any { it in "*?<>|\"'`$\\\n\t[]{}()" }) return null
  val line = CODE_LINK_LINE.find(words)
  val path = if (line == null) words else words.substring(0, line.range.first)
  val slash = path.indexOf('/')
  // A space before the first folder is a command with a path after it.
  if (slash < 0 || ' ' in path.substring(0, slash) || ':' in path) return null
  // `example.com/a.html` is a web address with no scheme.
  if (CODE_LINK_HOST.matches(path.substring(0, slash))) return null
  if (!CODE_LINK_NAME.matches(path.substringAfterLast('/'))) return null
  val address = path.replace("%", "%25").replace(" ", "%20").replace("#", "%23")
  return if (line == null) address else "$address#L${line.groupValues[1]}"
}

/** A code span that names a file ([codeFileLink]) and stands in no link becomes a link to that file, with the span in it. */
private fun codeLinks(root: Node) {
  // A list, not a call for each level: see [codes].
  val pending = ArrayList<Node>().apply { add(root) }
  while (pending.isNotEmpty()) {
    for (child in children(pending.removeAt(pending.size - 1))) {
      if (child is Link) continue
      if (child is Code) {
        val address = codeFileLink(child.literal.orEmpty()) ?: continue
        // The span is what draws it in the colour of a link: the platform draws a code span in a link as any code.
        val span = SpanNode(SpanKind.FILE)
        child.insertBefore(span)
        span.appendChild(Link(address, null).apply { appendChild(child) })
      }
      else if (child.firstChild != null) pending += child
    }
  }
}

/** The folder a page of the Markdown file [file] stands in: the project of [projects] it is in, else its own folder. */
fun markdownFolder(file: Path, projects: List<String>): Path {
  val path = file.normalize()
  val inside = projects.mapNotNull { runCatching { Path.of(it).normalize() }.getOrNull() }.filter { path.startsWith(it) && path != it }
  return inside.maxByOrNull { it.nameCount } ?: path.parent ?: path
}

/** The address GitHub gives a heading that says [text]: small letters, words joined by `-`, signs left out. */
fun headingSlug(text: String): String = buildString {
  for (char in text.trim().lowercase()) when {
    char.isLetterOrDigit() || char == '_' || char == '-' -> append(char)
    char == ' ' -> append('-')
  }
}

/** The words of [nodes], without their marks. */
fun inlineWords(nodes: Iterable<InlineMarkdown>): String = buildString {
  for (node in nodes) when (node) {
    is WithTextContent -> append(node.content)
    is WithInlineMarkdown -> append(inlineWords(node.inlineContent))
    InlineMarkdown.HardLineBreak -> append('\n')
    InlineMarkdown.SoftLineBreak -> append(' ')
    else -> {}
  }
}

/** A task item: whether its box is ticked, and the item with its words after the box. */
class TaskItem(val done: Boolean, val item: MarkdownBlock.ListItem)

/** [item] as a task item, when its words start with the box [taskMarks] wrote for it; null for any other item. */
@OptIn(ExperimentalJewelApi::class)
fun taskItem(item: MarkdownBlock.ListItem): TaskItem? {
  val first = item.children.firstOrNull() as? MarkdownBlock.Paragraph ?: return null
  val text = first.inlineContent.firstOrNull() as? InlineMarkdown.Text ?: return null
  val done = when {
    text.content.startsWith("☑ ") -> true
    text.content.startsWith("☐ ") -> false
    else -> return null
  }
  val rest = text.content.substring(2)
  val words = (if (rest.isEmpty()) emptyList() else listOf(InlineMarkdown.Text(rest))) + first.inlineContent.drop(1)
  return TaskItem(done, MarkdownBlock.ListItem(listOf(MarkdownBlock.Paragraph(words)) + item.children.drop(1), item.level))
}

/**
 * What j3 adds to the parser: footnotes, alerts' neighbours (the platform's own extension reads the alerts), the
 * kept HTML tags, emoji and links. Done once the text is parsed, so it holds in a list, a quote and a table alike.
 */
@OptIn(ExperimentalJewelApi::class)
internal object GfmExtras : MarkdownProcessorExtension {
  override val parserExtension: Parser.ParserExtension = object : Parser.ParserExtension {
    override fun extend(parserBuilder: Parser.Builder) {
      parserBuilder.customBlockParserFactory(FootnoteStart)
      parserBuilder.postProcessor { document ->
        gfmPostProcess(document)
        document
      }
    }
  }

  override val blockProcessorExtension: MarkdownBlockProcessorExtension = object : MarkdownBlockProcessorExtension {
    override fun canProcess(block: CustomBlock): Boolean = block is DetailsNode || block is FootnotesNode || block is AlignNode || block is HtmlTableNode

    override fun processMarkdownBlock(block: CustomBlock, processor: MarkdownProcessor): MarkdownBlock.CustomBlock? = when (block) {
      is DetailsNode -> DetailsBlock(block.summary, block.open, processor.processChildren(block))
      is AlignNode -> AlignedBlock(block.align, processor.processChildren(block))
      is HtmlTableNode -> HtmlTableBlock(children(block).filterIsInstance<HtmlRowNode>().map { row ->
        children(row).filterIsInstance<HtmlCellNode>().map { HtmlCell(it.header, it.align, it.readInlineMarkdown(processor)) }
      })
      is FootnotesNode -> FootnotesBlock(generateSequence(block.firstChild) { it.next }.filterIsInstance<FootnoteNode>().map { Footnote(it.number, processor.processChildren(it)) }.toList())
      else -> null
    }
  }

  override val delimitedInlineProcessorExtension: MarkdownDelimitedInlineProcessorExtension = object : MarkdownDelimitedInlineProcessorExtension {
    override fun canProcess(delimited: Delimited): Boolean = delimited is SpanNode

    override fun processDelimitedInline(delimited: Delimited, markdownProcessor: MarkdownProcessor): InlineMarkdown.CustomDelimitedNode =
      HtmlSpan((delimited as SpanNode).kind, delimited.readInlineMarkdown(markdownProcessor))
  }
}

/** A footnote as it is parsed: `[^label]: words`, and the lines set in under it. */
private class FootnoteNode(val label: String) : CustomBlock() {
  var number = 0
}

/** The footnotes, gathered at the end of the text. */
private class FootnotesNode : CustomBlock()

/** A `<details>`, with what it folds as its children. */
private class DetailsNode(var summary: String, val open: Boolean) : CustomBlock() {
  /** Whether a `<summary>` named it: a second one is text of its body. */
  var named = false
}

/** A `<div>`, or a paragraph or heading set to a side, with what it holds as its children. */
private class AlignNode(val align: HtmlAlign?) : CustomBlock()

/** A place held in the text while HTML blocks are open; never left in it. */
private class Anchor : CustomBlock()

/** A `<table>`, its rows and their cells. */
private class HtmlTableNode : CustomBlock()
private class HtmlRowNode : CustomBlock()
private class HtmlCellNode(val header: Boolean, val align: HtmlAlign?) : CustomBlock()

/** A `<code>` while its words are gathered: it becomes code, its words without their marks. */
private class CodeHolder : CustomNode()

/** A `<picture>` while it is read: its sources and its `<img>`. Never left in the text. */
private class PictureHolder : CustomBlock() {
  var dark: String? = null
  var light: String? = null
  var image: HtmlImage? = null
}

/** A picture written as `<img>`: its size and side as GitHub keeps them, and the source for the dark theme of a `<picture>`. */
internal class HtmlImage(destination: String, val width: Int?, val height: Int?, val dark: String?, val align: HtmlAlign?) : Image(destination, null)

/** A kept inline tag, or a footnote's mention, with what it holds as its children. */
private class SpanNode(val kind: SpanKind) : CustomNode(), Delimited {
  override fun getOpeningDelimiter(): String = ""
  override fun getClosingDelimiter(): String = ""
}

private val FOOTNOTE_START = Regex("^\\[\\^([^\\]\\s]{1,64})]:[ \\t]?")

/** Starts a footnote at a line `[^label]: …`, before the parser can take it for the definition of a link. */
private object FootnoteStart : AbstractBlockParserFactory() {
  override fun tryStart(state: ParserState, matchedBlockParser: MatchedBlockParser): BlockStart? {
    if (state.indent >= 4) return BlockStart.none()
    val line = state.line.content
    val from = state.nextNonSpaceIndex
    val found = FOOTNOTE_START.find(line.subSequence(from, line.length)) ?: return BlockStart.none()
    return BlockStart.of(FootnoteParser(found.groupValues[1])).atIndex(from + found.value.length)
  }
}

/** A footnote holds the lines set in four under it, and the empty lines between them. */
private class FootnoteParser(label: String) : AbstractBlockParser() {
  private val node = FootnoteNode(label)

  override fun getBlock(): Block = node
  override fun isContainer(): Boolean = true
  override fun canContain(childBlock: Block): Boolean = childBlock !is FootnoteNode

  override fun tryContinue(state: ParserState): BlockContinue? = when {
    state.isBlank -> if (node.firstChild == null) BlockContinue.none() else BlockContinue.atIndex(state.index)
    state.indent >= 4 -> BlockContinue.atColumn(state.column + 4)
    else -> BlockContinue.none()
  }
}

/** The children of [node], as they are now. */
private fun children(node: Node): List<Node> = generateSequence(node.firstChild) { it.next }.toList()

private fun gfmPostProcess(document: Node) {
  htmlBlocks(document)
  inlineHtml(document)
  // Once over the whole text, after every tag is read: each node is visited once.
  codes(document)
  footnotes(document)
  emoji(document)
  links(document)
  codeLinks(document)
}

// --- HTML ---------------------------------------------------------------------------------------------------------

/**
 * The tags and comments of [literal], in order: each a range of it. Read in one pass: a comment ends at the first
 * `-->` after it (one with no end runs to the end), a tag at the first `>` with no `<` before it.
 */
private fun tagRanges(literal: String): List<IntRange> {
  val ranges = ArrayList<IntRange>()
  var at = 0
  while (at < literal.length) {
    val open = literal.indexOf('<', at)
    if (open < 0) break
    if (literal.startsWith("<!--", open)) {
      val end = literal.indexOf("-->", open + 4)
      val last = if (end < 0) literal.length - 1 else end + 2
      ranges += open..last
      at = last + 1
      continue
    }
    var close = open + 1
    while (close < literal.length && literal[close] != '>' && literal[close] != '<') close++
    if (close < literal.length && literal[close] == '>') {
      ranges += open..close
      at = close + 1
    }
    else at = close
  }
  return ranges
}

private fun isComment(literal: String, range: IntRange): Boolean = literal.startsWith("<!--", range.first)

/** Whether [literal] holds only comments and space. */
private fun onlyComments(literal: String): Boolean {
  if (literal.isBlank()) return false
  var plain = 0
  var at = 0
  for (range in tagRanges(literal)) {
    if (!isComment(literal, range)) return false
    if (literal.substring(at, range.first).isNotBlank()) return false
    plain++
    at = range.last + 1
  }
  return plain > 0 && literal.substring(at).isBlank()
}

/** [literal] without its comments. */
private fun withoutComments(literal: String): String {
  val out = StringBuilder()
  var at = 0
  for (range in tagRanges(literal)) if (isComment(literal, range)) {
    out.append(literal, at, range.first)
    at = range.last + 1
  }
  return out.append(literal.substring(at)).toString()
}

private val TAG_PARTS = Regex("^<(/?)([a-zA-Z][a-zA-Z0-9-]*)([^>]*?)(/?)>$")
private val ATTRIBUTE = Regex("([a-zA-Z_:][-a-zA-Z0-9_:.]*)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+)))?")

private val ENTITY = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});")
private val NAMED_ENTITIES = mapOf(
  "lt" to "<", "gt" to ">", "amp" to "&", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0", "copy" to "©", "reg" to "®", "trade" to "™",
  "mdash" to "—", "ndash" to "–", "hellip" to "…", "middot" to "·", "bull" to "•", "laquo" to "«", "raquo" to "»", "times" to "×",
  "larr" to "←", "rarr" to "→", "uarr" to "↑", "darr" to "↓", "ensp" to "\u2002", "emsp" to "\u2003", "thinsp" to "\u2009",
)

/** [text] with its character references (`&lt;`, `&#39;`) read; one j3 does not know stays as written. */
private fun decodeEntities(text: String): String = ENTITY.replace(text) { found ->
  val name = found.groupValues[1]
  val code = when {
    name.startsWith("#x") || name.startsWith("#X") -> name.substring(2).toIntOrNull(16)
    name.startsWith("#") -> name.substring(1).toIntOrNull()
    else -> null
  }
  when {
    code != null -> code.takeIf { it in 1..0x10FFFF && it !in 0xD800..0xDFFF }?.let { String(Character.toChars(it)) } ?: found.value
    else -> NAMED_ENTITIES[name] ?: found.value
  }
}

/** A tag as written: its name in small letters, whether it closes, and its attributes. */
private class Tag(val name: String, val closing: Boolean, val attributes: Map<String, String>)

private fun tagOf(literal: String): Tag? {
  val parts = TAG_PARTS.matchEntire(literal.trim()) ?: return null
  val attributes = ATTRIBUTE.findAll(parts.groupValues[3]).associate { found ->
    found.groupValues[1].lowercase() to (found.groups[2]?.value ?: found.groups[3]?.value ?: found.groups[4]?.value ?: "").let(::decodeEntities)
  }
  return Tag(parts.groupValues[2].lowercase(), parts.groupValues[1] == "/", attributes)
}

/** [literal] as the inline nodes of a paragraph: its tags as inline HTML, its words as text, its line ends as breaks. */
private fun inlineNodes(literal: String, decode: Boolean = false): List<Node> {
  val nodes = ArrayList<Node>()
  fun words(text: String) {
    text.split('\n').forEachIndexed { index, line ->
      if (index > 0) nodes += HardLineBreak()
      if (line.isNotEmpty()) nodes += Text(if (decode) decodeEntities(line) else line)
    }
  }
  var at = 0
  for (range in tagRanges(literal)) {
    words(literal.substring(at, range.first))
    nodes += HtmlInline().apply { this.literal = literal.substring(range) }
    at = range.last + 1
  }
  words(literal.substring(at))
  return nodes
}

/** A paragraph that says [literal], or null when it says nothing. */
private fun paragraphOf(literal: String): Paragraph? {
  val text = literal.trim('\n', '\r')
  if (text.isBlank()) return null
  return Paragraph().apply { inlineNodes(text).forEach { appendChild(it) } }
}

/** The blocks of HTML under [parent]: a `<details>` folds what follows it, a comment goes, anything else is text. */
private fun htmlBlocks(parent: Node) {
  var node = parent.firstChild
  // The HTML blocks still open: what follows goes in them, up to the block that closes them.
  var tree: HtmlTree? = null
  while (node != null) {
    val next = node.next
    val open = tree
    if (open != null) {
      if (node is HtmlBlock) {
        open.feed(node.literal.orEmpty(), node)
        node.unlink()
        if (open.closed) tree = null
      }
      else {
        if (node.firstChild is Block) htmlBlocks(node)
        if (!open.adopt(node)) tree = null
      }
      node = next
      continue
    }
    if (node !is HtmlBlock) {
      if (node.firstChild is Block) htmlBlocks(node)
      node = next
      continue
    }
    val literal = node.literal.orEmpty()
    node = when {
      onlyComments(literal) -> next.also { node.unlink() }
      opensKeptBlock(literal) -> {
        val made = HtmlTree()
        made.feed(literal, node)
        node.unlink()
        if (!made.closed) tree = made
        next
      }
      else -> {
        paragraphOf(withoutComments(literal))?.let { node.insertBefore(it) }
        node.unlink()
        next
      }
    }
  }
  // Blocks left open at the end close there.
  tree?.closeAll()
}

/**
 * The inline HTML under [parent]: `br`, `img`, `sub`, `sup` and `kbd` are kept, a comment goes, any other tag is
 * text. The tags among one parent's children are paired in one pass: a close pairs with the nearest open of its name
 * that is still open, at most [SPAN_DEPTH_MAX] deep; a tag left without a partner is text.
 */
private fun inlineHtml(root: Node) {
  // A list, not a call for each level: the depth of a message must not decide the depth of the stack.
  val pending = ArrayList<Node>().apply { add(root) }
  while (pending.isNotEmpty()) inlineHtmlOf(pending.removeAt(pending.size - 1), pending)
}

/** The step of [inlineHtml] for [parent]: the children that have children of their own are added to [pending]. */
private fun inlineHtmlOf(parent: Node, pending: MutableList<Node>) {
  val children = children(parent)
  if (children.none { it is HtmlInline }) {
    for (child in children) if (child.firstChild != null) pending += child
    return
  }
  // Which opening tag each closing one pairs with.
  val partner = HashMap<Node, Node>()
  val open = ArrayList<Pair<String, Node>>()
  // Tags opened past the deepest nesting, by name: each takes the next close of its name, which stays text with it.
  val past = HashMap<String, Int>()
  for (child in children) {
    if (child !is HtmlInline) continue
    val tag = tagOf(child.literal.orEmpty()) ?: continue
    if (tag.name !in PAIRED_TAGS) continue
    if (!tag.closing) {
      if (open.size < SPAN_DEPTH_MAX) open += tag.name to child else past.merge(tag.name, 1, Int::plus)
      continue
    }
    val skipped = past[tag.name] ?: 0
    if (skipped > 0) {
      past[tag.name] = skipped - 1
      continue
    }
    val at = open.indexOfLast { it.first == tag.name }
    if (at < 0) continue
    partner[open[at].second] = child
    partner[child] = open[at].second
    // The tags opened after it and not closed are left as text.
    while (open.size > at) open.removeAt(open.size - 1)
  }
  for (child in children) child.unlink()
  val into = ArrayList<Node>().apply { add(parent) }
  for (child in children) {
    val here = into.last()
    if (child !is HtmlInline) {
      if (child.firstChild != null) pending += child
      here.appendChild(child)
      continue
    }
    val literal = child.literal.orEmpty()
    val tag = tagOf(literal)
    when {
      literal.startsWith("<!--") -> {}
      tag != null && tag.name in PAIRED_TAGS && partner.containsKey(child) ->
        if (!tag.closing) pairedNode(tag).also { here.appendChild(it); into += it } else into.removeAt(into.size - 1)
      tag != null && !tag.closing && tag.name == "br" -> here.appendChild(HardLineBreak())
      tag != null && !tag.closing && tag.name == "img" && imageOf(tag) != null -> here.appendChild(imageOf(tag)!!)
      else -> here.appendChild(Text(literal))
    }
  }
}

/** The node a kept pair of tags makes: a span, bold, italics, a link, or code ([CodeHolder], made code by [codes]). */
private fun pairedNode(tag: Tag): Node = when (tag.name) {
  "b", "strong" -> org.commonmark.node.StrongEmphasis("**")
  "i", "em" -> org.commonmark.node.Emphasis("_")
  // A link with no address is its words: [links] takes it apart.
  "a" -> Link(tag.attributes["href"]?.trim().orEmpty(), null)
  "code" -> CodeHolder()
  else -> SpanNode(SPAN_TAGS.getValue(tag.name))
}

/** Each [CodeHolder] under [root] becomes code that says its words, without their marks. */
private fun codes(root: Node) {
  // A list, not a call for each level: the depth of a message must not decide the depth of the stack.
  val pending = ArrayList<Node>().apply { add(root) }
  while (pending.isNotEmpty()) {
    for (child in children(pending.removeAt(pending.size - 1))) {
      if (child is CodeHolder) {
        child.insertBefore(Code(wordsOf(child)))
        child.unlink()
      }
      else if (child.firstChild != null) pending += child
    }
  }
}

/** The words under [holder] in reading order, with a line end as a space. */
private fun wordsOf(holder: Node): String {
  val words = StringBuilder()
  val pending = ArrayList<Node>(children(holder).asReversed())
  while (pending.isNotEmpty()) {
    when (val inside = pending.removeAt(pending.size - 1)) {
      is Text -> words.append(inside.literal)
      is Code -> words.append(inside.literal)
      is HardLineBreak, is org.commonmark.node.SoftLineBreak -> words.append(' ')
      else -> pending.addAll(children(inside).asReversed())
    }
  }
  return words.toString()
}

/** The deepest kept inline tags go in one another; deeper ones are shown as text. */
const val SPAN_DEPTH_MAX = 16

private val SPAN_TAGS = mapOf("sub" to SpanKind.SUB, "sup" to SpanKind.SUP, "kbd" to SpanKind.KBD)

/** The inline tags kept in pairs: GitHub's spans, bold, italics, code and links. */
private val PAIRED_TAGS = SPAN_TAGS.keys + setOf("b", "strong", "i", "em", "code", "a")

// --- HTML blocks (M.5) ---------------------------------------------------------------------------------------------

/** The block tags GitHub keeps, read into blocks; `details` is read on its own. */
private val KEPT_BLOCKS = setOf(
  "div", "p", "h1", "h2", "h3", "h4", "h5", "h6", "hr", "pre", "blockquote", "ul", "ol", "li",
  "table", "thead", "tbody", "tfoot", "tr", "td", "th", "picture", "source", "details", "summary",
)

/** The tags of a table itself: in a cell they keep their meaning; any other block tag there is a line of the cell. */
private val TABLE_TAGS = setOf("table", "thead", "tbody", "tfoot", "tr", "td", "th")

/** The tags that never close. */
private val VOID_TAGS = setOf("hr", "br", "img", "source")

/** Whether the first tag of [literal] (its comments aside) is a block tag GitHub keeps: then the block is read as HTML. */
private fun opensKeptBlock(literal: String): Boolean {
  for (range in tagRanges(literal)) {
    if (isComment(literal, range)) continue
    val tag = tagOf(literal.substring(range)) ?: return false
    return tag.name in KEPT_BLOCKS
  }
  return false
}

private fun alignOf(tag: Tag): HtmlAlign? = when (tag.attributes["align"]?.trim()?.lowercase()) {
  "left" -> HtmlAlign.LEFT
  "center" -> HtmlAlign.CENTER
  "right" -> HtmlAlign.RIGHT
  else -> null
}

/** A size GitHub keeps on an `<img>`: whole pixels, 1 to 4000; anything else (`50%`, `auto`) none. */
private fun pixels(value: String?): Int? = value?.trim()?.removeSuffix("px")?.toIntOrNull()?.takeIf { it in 1..4000 }

/** The first address of a `srcset`. */
private fun firstSource(srcset: String?): String? = srcset?.trim()?.split(',')?.firstOrNull()?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }

/** An `<img>` tag as a picture node: its address, words, size and side. Null with no address. */
private fun imageOf(tag: Tag): HtmlImage? {
  val src = tag.attributes["src"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
  return HtmlImage(src, pixels(tag.attributes["width"]), pixels(tag.attributes["height"]), null, alignOf(tag))
    .apply { tag.attributes["alt"]?.takeIf { it.isNotEmpty() }?.let { appendChild(Text(it)) } }
}

/**
 * HTML blocks read as GitHub reads them: the kept block tags become blocks, inline tags and words become
 * paragraphs (their tags read after, by [inlineHtml]), any other tag is its text. One tree may run over several HTML
 * blocks of one parent: what stands between them (Markdown parted from the tags by a blank line) goes in the block
 * still open. Nothing deeper than [HTML_DEPTH_MAX]: a tag past it is text.
 */
private class HtmlTree {
  private class Open(val name: String, val node: Node, val wrapper: Node? = null)

  private val stack = ArrayList<Open>()
  private val inline = StringBuilder()
  /** Tags opened past the deepest nesting, by name: each takes the next close of its name, which is text with it. */
  private val past = HashMap<String, Int>()
  private var cursor: Node? = null
  /** Where what is made at the top goes while the tree is open between HTML blocks: the block it was read from is gone. */
  private var anchor: Node? = null
  /** The words of a `<pre>` while it is open, and the cell it stands in, if any: there it is code in the line. */
  private var pre: StringBuilder? = null
  private var preCell: Node? = null
  /** The words of a `<summary>` while it is open, and the `<details>` it names. */
  private var summary: StringBuilder? = null
  private var summaryOf: DetailsNode? = null

  /** Whether every block it opened is closed. */
  val closed: Boolean get() = stack.isEmpty() && pre == null && summary == null

  /** Reads [literal], the HTML block [at]: what it makes at the top goes before [at]. */
  fun feed(literal: String, at: Node) {
    anchor?.unlink()
    anchor = null
    cursor = at
    var from = 0
    for (range in tagRanges(literal)) {
      text(literal.substring(from, range.first))
      from = range.last + 1
      if (isComment(literal, range)) continue
      tag(literal.substring(range))
    }
    text(literal.substring(from))
    flush()
    if (!closed) cursor = Anchor().also { at.insertBefore(it); anchor = it }
  }

  /** Takes [node], a block of Markdown that stands inside the open blocks; false when none holds blocks (then all close). */
  fun adopt(node: Node): Boolean {
    // Markdown in a cell is the cell's words: a cell holds a line, not blocks.
    (stack.lastOrNull()?.node as? HtmlCellNode)?.let { cell ->
      wordsInto(cell, node)
      node.unlink()
      return true
    }
    // A summary parted by blank lines: what stands between is its words.
    summary?.let { words ->
      // One space before the block; its words as they read, already read once: `&` kept as it is when read again.
      words.append(' ')
      fun gather(from: Node) {
        for (inside in children(from)) when (inside) {
          is Text -> words.append(inside.literal.replace("&", "&amp;"))
          is Code -> words.append(inside.literal.replace("&", "&amp;"))
          is org.commonmark.node.SoftLineBreak, is HardLineBreak -> words.append(' ')
          else -> gather(inside)
        }
      }
      gather(node)
      node.unlink()
      return true
    }
    val holder = stack.lastOrNull { it.node is AlignNode || it.node is org.commonmark.node.BlockQuote || it.node is org.commonmark.node.ListItem || it.node is DetailsNode }
    if (holder == null) {
      closeAll()
      return false
    }
    // What is above it (a paragraph left open) closes first.
    while (stack.last() !== holder) finish(stack.removeAt(stack.size - 1))
    holder.node.appendChild(node)
    return true
  }

  fun closeAll() {
    pre?.let { closePre() }
    endSummary()
    flush()
    while (stack.isNotEmpty()) finish(stack.removeAt(stack.size - 1))
    anchor?.unlink()
    anchor = null
  }

  private fun text(words: String) {
    if (words.isEmpty()) return
    val code = pre
    val named = summary
    when {
      code != null -> code.append(words)
      named != null -> named.append(words)
      else -> inline.append(words)
    }
  }

  /** The `<summary>` read so far names its `<details>`: its words, read and on one line; `Details` when it says none. */
  private fun endSummary() {
    val words = summary ?: return
    summary = null
    decodeEntities(words.toString()).replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }?.let { summaryOf?.summary = it }
    summaryOf = null
  }

  /** A line break at the end of [cell], unless it has no words yet or ends with one. */
  private fun cellBreak(cell: Node) {
    val last = cell.lastChild ?: return
    if (last !is HardLineBreak) cell.appendChild(HardLineBreak())
  }

  /** The cell open nearest the top, and where it stands in the stack; null with none. */
  private fun openCell(): IndexedValue<Open>? = stack.withIndex().lastOrNull { it.value.node is HtmlCellNode }

  private fun tag(raw: String) {
    val tag = tagOf(raw)
    if (pre != null) {
      if (tag != null && tag.closing && tag.name == "pre") closePre()
      return
    }
    // In a summary only its words count; its close ends it, and so does the close of its details, which then closes.
    if (summary != null) {
      if (tag != null && tag.closing && tag.name == "details") endSummary()
      else {
        if (tag != null && tag.closing && tag.name == "summary") endSummary()
        return
      }
    }
    val top = stack.lastOrNull()?.node
    if (top is PictureHolder) {
      if (!picturePart(top, tag)) inline.append(raw)
      return
    }
    if (tag == null || tag.name !in KEPT_BLOCKS) {
      // An inline tag, kept or not: read with the words, after.
      inline.append(raw)
      return
    }
    if (tag.closing) close(tag, raw) else open(tag, raw)
  }

  /** Reads [tag] as a part of the picture; false for a tag that is no part of it, which is then text. */
  private fun picturePart(holder: PictureHolder, tag: Tag?): Boolean {
    when {
      tag == null -> return false
      tag.closing && tag.name == "picture" -> close(tag, "")
      !tag.closing && tag.name == "source" -> {
        val media = tag.attributes["media"].orEmpty().lowercase()
        val source = firstSource(tag.attributes["srcset"]) ?: return true
        when {
          "prefers-color-scheme" in media && "dark" in media -> if (holder.dark == null) holder.dark = source
          "prefers-color-scheme" in media && "light" in media -> if (holder.light == null) holder.light = source
        }
      }
      !tag.closing && tag.name == "img" -> if (holder.image == null) holder.image = imageOf(tag)
      else -> return false
    }
    return true
  }

  private fun put(node: Node) {
    val top = stack.lastOrNull()?.node
    if (top == null) cursor!!.insertBefore(node) else top.appendChild(node)
  }

  /** Whether [node] takes words, not blocks. */
  private fun takesWords(node: Node?): Boolean =
    node is Paragraph || node is org.commonmark.node.Heading || node is HtmlCellNode

  /** The words read so far, put where they belong: in the paragraph, heading or cell open, else in a paragraph of their own. */
  private fun flush() {
    if (inline.isEmpty()) return
    val words = inline.toString().replace(Regex("\\s+"), " ")
    inline.setLength(0)
    if (words.isBlank()) return
    val top = stack.lastOrNull()?.node
    if (takesWords(top)) {
      val text = if (top!!.firstChild == null) words.trimStart() else words
      inlineNodes(text.trimEnd().let { if (words.endsWith(" ") && it.isNotEmpty()) "$it " else it }, decode = true).forEach { top.appendChild(it) }
    }
    else put(Paragraph().apply { inlineNodes(words.trim(), decode = true).forEach { appendChild(it) } })
  }

  /** The words of the blocks [from] at the end of [cell], a line break before each block when the cell has words. */
  private fun wordsInto(cell: Node, from: Node) {
    when (from) {
      is Paragraph, is org.commonmark.node.Heading -> {
        cellBreak(cell)
        children(from).forEach { cell.appendChild(it) }
      }
      // Code in a cell is code in its line.
      is org.commonmark.node.FencedCodeBlock -> { cellBreak(cell); cell.appendChild(Code(from.literal.orEmpty().trimEnd('\n', '\r'))) }
      is org.commonmark.node.IndentedCodeBlock -> { cellBreak(cell); cell.appendChild(Code(from.literal.orEmpty().trimEnd('\n', '\r'))) }
      else -> children(from).forEach { wordsInto(cell, it) }
    }
  }

  private fun open(tag: Tag, raw: String) {
    // In a cell: code and pictures are kept in its line; any other block is a line of it; the table's own tags keep their meaning.
    val top0 = stack.lastOrNull()?.node
    if (top0 is HtmlCellNode && tag.name !in TABLE_TAGS) {
      flush()
      cellBreak(top0)
      when (tag.name) {
        "pre" -> { pre = StringBuilder(); preCell = top0 }
        "picture" -> PictureHolder().let { top0.appendChild(it); stack += Open("picture", it) }
      }
      return
    }
    if (stack.size >= HTML_DEPTH_MAX && tag.name !in VOID_TAGS) {
      past.merge(tag.name, 1, Int::plus)
      inline.append(raw)
      return
    }
    flush()
    // A block in a paragraph, heading or cell ends it, as a browser ends it; a new item ends the one before.
    if (tag.name !in setOf("td", "th") || stack.lastOrNull()?.node is HtmlCellNode) {
      while (takesWords(stack.lastOrNull()?.node)) finish(stack.removeAt(stack.size - 1))
    }
    val top = stack.lastOrNull()
    if (tag.name == "li" && top?.name == "li") finish(stack.removeAt(stack.size - 1))
    if (tag.name == "tr" && top?.name == "tr") finish(stack.removeAt(stack.size - 1))
    val align = alignOf(tag)
    fun push(node: Node, shown: Node = node) {
      put(shown)
      stack += Open(tag.name, node, shown.takeIf { it !== node })
    }
    when (tag.name) {
      "div" -> push(AlignNode(align))
      "p" -> Paragraph().let { if (align != null) push(it, AlignNode(align).apply { appendChild(it) }) else push(it) }
      "h1", "h2", "h3", "h4", "h5", "h6" -> org.commonmark.node.Heading().apply { level = tag.name[1] - '0' }
        .let { if (align != null) push(it, AlignNode(align).apply { appendChild(it) }) else push(it) }
      "hr" -> put(org.commonmark.node.ThematicBreak())
      "pre" -> pre = StringBuilder()
      "blockquote" -> push(org.commonmark.node.BlockQuote())
      "ul" -> push(org.commonmark.node.BulletList().apply { isTight = true; marker = "-" })
      "ol" -> push(org.commonmark.node.OrderedList().apply { isTight = true; markerStartNumber = tag.attributes["start"]?.trim()?.toIntOrNull()?.takeIf { it in 0..999_999_999 } ?: 1; markerDelimiter = "." })
      "li" -> {
        // An item outside a list is in a list of its own.
        if (stack.lastOrNull()?.node !is org.commonmark.node.ListBlock) push(org.commonmark.node.BulletList().apply { isTight = true; marker = "-" })
        push(org.commonmark.node.ListItem())
      }
      "table" -> push(HtmlTableNode())
      // A head or a body only groups rows: the rows go in the table; a cell of the head is a head cell.
      "thead", "tbody", "tfoot" -> if (stack.lastOrNull()?.node is HtmlTableNode) stack += Open(tag.name, stack.last().node) else past.merge(tag.name, 1, Int::plus)
      "tr" -> if (stack.lastOrNull()?.node is HtmlTableNode) push(HtmlRowNode()) else past.merge(tag.name, 1, Int::plus)
      "td", "th" -> if (stack.lastOrNull()?.node is HtmlRowNode) push(HtmlCellNode(tag.name == "th" || stack.any { it.name == "thead" }, align))
        else past.merge(tag.name, 1, Int::plus)
      "picture" -> push(PictureHolder())
      "details" -> push(DetailsNode("Details", "open" in tag.attributes))
      // A summary names the details it opens; one anywhere else is nothing.
      "summary" -> (stack.lastOrNull()?.node as? DetailsNode)?.let { details ->
        if (!details.named) {
          details.named = true
          summary = StringBuilder()
          summaryOf = details
        }
      }
      // A source outside a picture is nothing.
      "source" -> {}
    }
  }

  private fun close(tag: Tag, raw: String) {
    val skipped = past[tag.name] ?: 0
    if (skipped > 0) {
      past[tag.name] = skipped - 1
      if (raw.isNotEmpty()) inline.append(raw)
      return
    }
    val at = stack.indexOfLast { it.name == tag.name }
    // In a cell, a close of what was not opened in it ends a line of the cell, and closes nothing outside it.
    val cell = openCell()
    if (cell != null && tag.name !in TABLE_TAGS && at < cell.index) {
      flush()
      cellBreak(cell.value.node)
      return
    }
    // A close with nothing open of its name is nothing.
    if (at < 0) return
    flush()
    while (stack.size > at) finish(stack.removeAt(stack.size - 1))
  }

  private fun closePre() {
    val code = pre ?: return
    pre = null
    val text = decodeEntities(code.toString()).removePrefix("\r").removePrefix("\n").trimEnd('\n', '\r')
    val cell = preCell
    preCell = null
    if (cell != null) cell.appendChild(Code(text)) else put(org.commonmark.node.FencedCodeBlock().apply { literal = "$text\n"; info = "" })
  }

  /** What is done when [open] closes: a picture becomes its picture, a table is made whole, an empty one goes. */
  private fun finish(open: Open) {
    when (val node = open.node) {
      is PictureHolder -> {
        val image = node.image
        val light = node.light ?: image?.destination
        if (light != null || node.dark != null) {
          val made = HtmlImage(light ?: node.dark!!, image?.width, image?.height, node.dark, image?.align)
          image?.let { generateSequence(it.firstChild) { child -> child.next }.toList().forEach { child -> made.appendChild(child) } }
          // In a cell the picture is in its line; elsewhere a block of its own.
          node.insertBefore(if (node.parent is HtmlCellNode) made else Paragraph().apply { appendChild(made) })
        }
        // What else it said is text after the picture: in a cell, its words in the line.
        val inCell = node.parent is HtmlCellNode
        for (child in children(node)) if (inCell && child is Paragraph) children(child).forEach { node.insertBefore(it) } else node.insertBefore(child)
        node.unlink()
      }
      is HtmlTableNode -> if (open.name == "table") wholeTable(node)
      // A cell does not start or end with an empty line.
      is HtmlCellNode -> {
        while (node.lastChild is HardLineBreak) node.lastChild.unlink()
        while (node.firstChild is HardLineBreak) node.firstChild.unlink()
      }
      // An empty paragraph or heading goes, with the side it was set to: only that, never the block it stands in.
      is Paragraph, is org.commonmark.node.Heading -> if (node.firstChild == null) {
        node.unlink()
        open.wrapper?.unlink()
      }
      else -> {}
    }
  }
}

/** [table] made whole: rows only, each as many cells wide as the widest. A table with no row goes. */
private fun wholeTable(table: HtmlTableNode) {
  for (part in children(table)) if (part !is HtmlRowNode) part.unlink()
  val rows = children(table)
  if (rows.isEmpty()) {
    table.unlink()
    return
  }
  for (row in rows) for (cell in children(row)) if (cell !is HtmlCellNode) cell.unlink()
  val wide = rows.maxOf { children(it).size }
  // Made square only while that stays small: a wide row over many empty ones is no reason for millions of cells.
  if (wide.toLong() * rows.size > HTML_TABLE_CELLS_MAX) return
  for (row in rows) repeat(wide - children(row).size) { row.appendChild(HtmlCellNode(false, null)) }
}

// --- Footnotes ----------------------------------------------------------------------------------------------------

private val MENTION = Regex("\\[\\^([^\\]\\s]{1,64})]")

/** The footnotes: each mention of one that exists becomes its number, by first mention; they gather at the end. */
private fun footnotes(document: Node) {
  val notes = LinkedHashMap<String, FootnoteNode>()
  fun collect(node: Node) {
    for (child in children(node)) {
      if (child is FootnoteNode) notes.putIfAbsent(child.label, child) else if (child is Block) collect(child)
    }
  }
  collect(document)
  if (notes.isEmpty()) return
  val order = ArrayList<FootnoteNode>()
  fun mention(node: Node) {
    for (child in children(node)) {
      if (child is FootnoteNode) continue
      if (child is Text && child.parent !is Link) {
        val literal = child.literal
        var at = 0
        var changed = false
        for (found in MENTION.findAll(literal)) {
          val note = notes[found.groupValues[1]] ?: continue
          if (note.number == 0) {
            order += note
            note.number = order.size
          }
          if (found.range.first > at) child.insertBefore(Text(literal.substring(at, found.range.first)))
          child.insertBefore(SpanNode(SpanKind.NOTE).apply { appendChild(Text(note.number.toString())) })
          at = found.range.last + 1
          changed = true
        }
        if (changed) {
          if (at < literal.length) child.insertBefore(Text(literal.substring(at)))
          child.unlink()
        }
      }
      else if (child !is Code) mention(child)
    }
  }
  mention(document)
  // A note's own mentions count once the note is mentioned, in the order the notes got their numbers.
  var next = 0
  while (next < order.size) mention(order[next++])
  // Every footnote leaves its place, also one that is never mentioned, and one written twice.
  fun drop(node: Node) {
    for (child in children(node)) if (child is FootnoteNode) child.unlink() else if (child is Block) drop(child)
  }
  drop(document)
  if (order.isEmpty()) return
  val end = FootnotesNode()
  for (note in order) end.appendChild(note)
  document.appendChild(end)
}

// --- Emoji and links ----------------------------------------------------------------------------------------------

private val SHORTCODE = Regex(":([a-z0-9_+-]{1,40}):")

/** Shortcodes in the words of the text become their emoji; code is left as it is. */
private fun emoji(parent: Node) {
  for (child in children(parent)) {
    if (child is Text) {
      if (child.literal.indexOf(':') >= 0) child.literal = SHORTCODE.replace(child.literal) { found -> emojiFor(found.groupValues[1]) ?: found.value }
    }
    else if (child !is Code) emoji(child)
  }
}

/** A link that goes nowhere j3 can follow ([linkKind]) is drawn as its words. */
private fun links(parent: Node) {
  for (child in children(parent)) {
    links(child)
    if (child is Link && linkKind(child.destination.orEmpty()) == LinkKind.NONE) {
      for (inside in children(child)) child.insertBefore(inside)
      child.unlink()
    }
  }
}
