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

/** The inline tags that are kept, and the mention of a footnote, which is drawn as a raised number. */
enum class SpanKind { SUB, SUP, KBD, NOTE }

/** A stretch of a line inside a kept inline tag, or the number of a footnote's mention ([SpanKind.NOTE]). */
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
    override fun canProcess(block: CustomBlock): Boolean = block is DetailsNode || block is FootnotesNode

    override fun processMarkdownBlock(block: CustomBlock, processor: MarkdownProcessor): MarkdownBlock.CustomBlock? = when (block) {
      is DetailsNode -> DetailsBlock(block.summary, block.open, processor.processChildren(block))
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
private class DetailsNode(val summary: String, val open: Boolean) : CustomBlock()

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
  footnotes(document)
  emoji(document)
  links(document)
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

/** [literal] without its tags and comments. */
private fun withoutTags(literal: String): String {
  val out = StringBuilder()
  var at = 0
  for (range in tagRanges(literal)) {
    out.append(literal, at, range.first)
    at = range.last + 1
  }
  return out.append(literal.substring(at)).toString()
}
private val TAG_PARTS = Regex("^<(/?)([a-zA-Z][a-zA-Z0-9-]*)([^>]*?)(/?)>$")
private val ATTRIBUTE = Regex("([a-zA-Z_:][-a-zA-Z0-9_:.]*)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+)))?")
private val DETAILS_OPEN = Regex("^\\s*<details(\\s[^>]*)?>", RegexOption.IGNORE_CASE)
private val DETAILS_CLOSE = Regex("</details\\s*>", RegexOption.IGNORE_CASE)
private val SUMMARY = Regex("^\\s*<summary(\\s[^>]*)?>([\\s\\S]*?)</summary\\s*>", RegexOption.IGNORE_CASE)

private val ENTITY = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});")
private val NAMED_ENTITIES = mapOf("lt" to "<", "gt" to ">", "amp" to "&", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0")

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
private fun inlineNodes(literal: String): List<Node> {
  val nodes = ArrayList<Node>()
  fun words(text: String) {
    text.split('\n').forEachIndexed { index, line ->
      if (index > 0) nodes += HardLineBreak()
      if (line.isNotEmpty()) nodes += Text(line)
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
  while (node != null) {
    val next = node.next
    if (node !is HtmlBlock) {
      if (node.firstChild is Block) htmlBlocks(node)
      node = next
      continue
    }
    val literal = node.literal.orEmpty()
    val opening = DETAILS_OPEN.find(literal)
    node = when {
      onlyComments(literal) -> next.also { node.unlink() }
      opening != null -> details(node, literal, opening).next
      else -> {
        paragraphOf(withoutComments(literal))?.let { node.insertBefore(it) }
        node.unlink()
        next
      }
    }
  }
}

/** The `<details>` that [start] opens: what follows it up to its `</details>` goes in, or to the end with none. */
private fun details(start: HtmlBlock, literal: String, opening: MatchResult): Node {
  val open = opening.groups[1]?.value.orEmpty().let { attributes -> Regex("(^|\\s)open(\\s|=|$)", RegexOption.IGNORE_CASE).containsMatchIn(attributes) }
  var rest = literal.substring(opening.range.last + 1)
  val summary = SUMMARY.find(rest)
  val words = summary?.groupValues?.get(2)?.let { decodeEntities(withoutTags(it)) }?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: "Details"
  if (summary != null) rest = rest.substring(summary.range.last + 1)
  val node = DetailsNode(words, open)
  start.insertBefore(node)
  start.unlink()
  val closedHere = DETAILS_CLOSE.find(rest)
  if (closedHere != null) {
    paragraphOf(rest.substring(0, closedHere.range.first))?.let { node.appendChild(it) }
    paragraphOf(rest.substring(closedHere.range.last + 1))?.let { node.insertAfter(it) }
    htmlBlocks(node)
    return node
  }
  paragraphOf(rest)?.let { node.appendChild(it) }
  // What follows goes in, up to the `</details>` that closes this one: one inside it closes its own.
  var depth = 0
  var sibling = node.next
  while (sibling != null) {
    val after = sibling.next
    if (sibling is HtmlBlock) {
      val text = sibling.literal.orEmpty()
      if (DETAILS_OPEN.containsMatchIn(text) && !DETAILS_CLOSE.containsMatchIn(text)) depth++
      else if (DETAILS_CLOSE.containsMatchIn(text) && !DETAILS_OPEN.containsMatchIn(text)) {
        if (depth == 0) {
          val close = DETAILS_CLOSE.find(text)!!
          paragraphOf(text.substring(0, close.range.first))?.let { node.appendChild(it) }
          val tail = text.substring(close.range.last + 1)
          if (tail.isBlank()) sibling.unlink() else sibling.literal = tail
          break
        }
        depth--
      }
    }
    node.appendChild(sibling)
    sibling = after
  }
  htmlBlocks(node)
  return node
}

/**
 * The inline HTML under [parent]: `br`, `img`, `sub`, `sup` and `kbd` are kept, a comment goes, any other tag is
 * text. The tags among one parent's children are paired in one pass: a close pairs with the nearest open of its name
 * that is still open, at most [SPAN_DEPTH_MAX] deep; a tag left without a partner is text.
 */
private fun inlineHtml(parent: Node) {
  val children = children(parent)
  if (children.none { it is HtmlInline }) {
    for (child in children) if (child.firstChild != null) inlineHtml(child)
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
    if (tag.name !in SPAN_TAGS) continue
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
      if (child.firstChild != null) inlineHtml(child)
      here.appendChild(child)
      continue
    }
    val literal = child.literal.orEmpty()
    val tag = tagOf(literal)
    when {
      literal.startsWith("<!--") -> {}
      tag != null && tag.name in SPAN_TAGS && partner.containsKey(child) ->
        if (!tag.closing) SpanNode(SPAN_TAGS.getValue(tag.name)).also { here.appendChild(it); into += it } else into.removeAt(into.size - 1)
      tag != null && !tag.closing && tag.name == "br" -> here.appendChild(HardLineBreak())
      tag != null && !tag.closing && tag.name == "img" && !tag.attributes["src"].isNullOrBlank() ->
        here.appendChild(Image(tag.attributes["src"]!!.trim(), null).apply { tag.attributes["alt"]?.takeIf { it.isNotEmpty() }?.let { appendChild(Text(it)) } })
      else -> here.appendChild(Text(literal))
    }
  }
}

/** The deepest kept inline tags go in one another; deeper ones are shown as text. */
const val SPAN_DEPTH_MAX = 16

private val SPAN_TAGS = mapOf("sub" to SpanKind.SUB, "sup" to SpanKind.SUP, "kbd" to SpanKind.KBD)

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
