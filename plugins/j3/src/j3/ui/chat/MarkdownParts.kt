package j3.ui.chat

import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.extensions.autolink.AutolinkProcessorExtension
import org.jetbrains.jewel.markdown.extensions.github.strikethrough.GitHubStrikethroughProcessorExtension
import org.jetbrains.jewel.markdown.extensions.github.tables.GitHubTableProcessorExtension
import org.jetbrains.jewel.markdown.processing.MarkdownProcessor

/** A stretch of an agent's message as the chat draws it. */
sealed interface MarkdownPart {
  /** Anything but a top-level fenced code block: drawn by the markdown renderer. */
  data class Blocks(val blocks: List<MarkdownBlock>) : MarkdownPart

  /** [arriving] stays true for a diagram without a closing fence, even after the message ends. */
  data class Code(val language: String, val code: String, val arriving: Boolean = false) : MarkdownPart

  /** Text the parser could not take ([readMarkdown]): shown as it is, in monospace, with [UNREADABLE_MARKDOWN] under it. [error] is the class of what it threw. */
  data class Unreadable(val error: String) : MarkdownPart
}

/** The line under text that could not be shown as Markdown. */
const val UNREADABLE_MARKDOWN: String = "This text could not be shown as Markdown."

private val MarkdownLog = com.intellij.openapi.diagnostic.logger<MarkdownPart>()

/** Writes each name once in a run: a failure of the same kind in another text, or in each version of one arriving, is not written again. */
class LoggedOnce(private val write: (String) -> Unit) {
  private val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

  fun log(name: String) {
    if (seen.add(name)) write(name)
  }
}

private val MarkdownFailures = LoggedOnce { MarkdownLog.warn("A text could not be shown as Markdown: $it") }

/** The deepest blocks and marks go in one another that the renderer is given: deeper text is shown as it is. */
const val MARKDOWN_DEPTH_MAX = 64

private const val PLATFORM_MARKDOWN = "org.jetbrains.jewel.markdown."

/**
 * What a block of the platform's own holds, its types being its own (a table: its head, rows and cells, and their
 * marks): read off its fields, as blocks, marks and the platform's pieces, in lists or alone. Nothing else is taken.
 */
private fun platformParts(node: Any, read: (java.lang.reflect.Field, Any) -> Any?): List<Any>? {
  if (!node.javaClass.name.startsWith(PLATFORM_MARKDOWN)) return emptyList()
  val out = ArrayList<Any>()
  fun take(value: Any?) {
    when (value) {
      null -> {}
      is MarkdownBlock, is org.jetbrains.jewel.markdown.InlineMarkdown -> out += value
      is List<*> -> value.forEach { item -> if (item != null && (item is MarkdownBlock || item is org.jetbrains.jewel.markdown.InlineMarkdown || item.javaClass.name.startsWith(PLATFORM_MARKDOWN))) out += item }
      else -> if (value.javaClass.name.startsWith(PLATFORM_MARKDOWN)) out += value
    }
  }
  var type: Class<*>? = node.javaClass
  while (type != null && type != Any::class.java) {
    for (field in type.declaredFields) {
      if (java.lang.reflect.Modifier.isStatic(field.modifiers)) continue
      // A field that cannot be read leaves the block unchecked: it is taken as too deep.
      take(try { read(field, node) } catch (_: Exception) { return null })
    }
    type = type.superclass
  }
  return out
}

/** Whether [parts] nest deeper than [max], blocks and marks together. Walked without recursion, and only as deep as needed. */
@OptIn(ExperimentalJewelApi::class)
internal fun nestsDeeper(
  parts: List<MarkdownPart>, max: Int = MARKDOWN_DEPTH_MAX,
  /** How a field of the platform's own pieces is read: for a test. */ read: (java.lang.reflect.Field, Any) -> Any? = { field, node -> field.isAccessible = true; field.get(node) },
): Boolean {
  val stack = ArrayDeque<Pair<Any, Int>>()
  for (part in parts) if (part is MarkdownPart.Blocks) part.blocks.forEach { stack.addLast(it to 1) }
  while (stack.isNotEmpty()) {
    val (node, depth) = stack.removeLast()
    if (depth > max) return true
    val inside: List<Any> = when (node) {
      is MarkdownBlock.BlockQuote -> node.children
      is MarkdownBlock.ListBlock -> node.children
      is MarkdownBlock.ListItem -> node.children
      is AlignedBlock -> node.children
      is DetailsBlock -> node.children
      is FootnotesBlock -> node.entries.flatMap { it.blocks }
      is HtmlTableBlock -> node.rows.flatMap { row -> row.flatMap { it.content } }
      is org.jetbrains.jewel.markdown.WithInlineMarkdown -> node.inlineContent
      is MarkdownBlock -> alertOf(node)?.blocks ?: platformParts(node, read) ?: return true
      // The platform's own pieces of a block (a table's head, rows and cells): walked into as well.
      else -> if (node.javaClass.name.startsWith(PLATFORM_MARKDOWN)) platformParts(node, read) ?: return true else emptyList()
    }
    for (child in inside) stack.addLast(child to depth + 1)
  }
  return false
}

/**
 * [text] read into its parts ([parseMessage] with [processor]), or, when the parser throws anything at all (nesting
 * too deep for its stack, a bug of its own), one [MarkdownPart.Unreadable]: the message stays, shown as it is. What
 * was thrown is [log]ged once, by its class alone: never a word of the text. A cancelled read is no failure.
 */
fun readMarkdown(
  text: String, processor: MarkdownProcessor? = null,
  log: (String) -> Unit = MarkdownFailures::log,
  parse: (String) -> List<MarkdownPart> = { parseMessage(it, processor!!) },
): List<MarkdownPart> = try {
  parse(text).let { parts ->
    // Read, but deeper than the renderer may go on the UI thread: shown as it is, before it is drawn.
    if (nestsDeeper(parts)) {
      log("TooDeep")
      listOf(MarkdownPart.Unreadable("TooDeep"))
    }
    else parts
  }
}
catch (e: kotlinx.coroutines.CancellationException) {
  throw e
}
catch (e: StackOverflowError) {
  log("StackOverflowError")
  listOf(MarkdownPart.Unreadable("StackOverflowError"))
}
catch (e: VirtualMachineError) {
  // Out of memory and the like are the machine's, not the text's: not hidden here.
  throw e
}
catch (e: Throwable) {
  val name = e.javaClass.simpleName.ifEmpty { "Throwable" }
  log(name)
  listOf(MarkdownPart.Unreadable(name))
}

/** What a picture is drawn as: the words that stand for it ([alt]), or its [address] when it has none that can be seen. */
fun pictureWords(alt: String, address: String): String =
  // Words that are not drawn whole, a character nobody sees among them, are no words: the address is said.
  alt.trim().takeIf { it.isNotEmpty() && showsWhole(it) } ?: address.trim().ifEmpty { "picture" }

/** The words of [node] and of what it holds, without their marks. */
private fun wordsOf(node: org.commonmark.node.Node): String {
  val words = StringBuilder()
  var child = node.firstChild
  while (child != null) {
    when (child) {
      is org.commonmark.node.Text -> words.append(child.literal)
      is org.commonmark.node.Code -> words.append(child.literal)
      is org.commonmark.node.SoftLineBreak, is org.commonmark.node.HardLineBreak -> words.append(' ')
      else -> words.append(wordsOf(child))
    }
    child = child.next
  }
  return words.toString()
}

/**
 * A picture in what an agent wrote (`![words](address)`) is read as a link to its address that says its words
 * ([pictureWords]). j3 fetches no picture: the link is followed only by a click, and then only one to the web
 * ([opensInBrowser]). Done where the text is parsed, so it holds in a paragraph, a list, a quote and a table alike.
 */
@OptIn(ExperimentalJewelApi::class)
internal object PicturesAsLinks : org.jetbrains.jewel.markdown.extensions.MarkdownProcessorExtension {
  override val parserExtension: org.commonmark.parser.Parser.ParserExtension = object : org.commonmark.parser.Parser.ParserExtension {
    override fun extend(parserBuilder: org.commonmark.parser.Parser.Builder) {
      parserBuilder.postProcessor { document ->
        document.accept(object : org.commonmark.node.AbstractVisitor() {
          override fun visit(image: org.commonmark.node.Image) {
            val link = org.commonmark.node.Link(image.destination.orEmpty(), image.title)
            link.appendChild(org.commonmark.node.Text(pictureWords(wordsOf(image), image.destination.orEmpty())))
            image.insertAfter(link)
            image.unlink()
          }
        })
        document
      }
    }
  }
}

/** CommonMark replaces a null character in the source before it reads the fence. */
internal const val OPEN_FENCE = "\u0000open"

private fun fenceLanguage(info: String) = info.trimStart().takeWhile { !it.isWhitespace() }

/** Carry the state of a diagram fence through the language field of the Markdown block. */
@OptIn(ExperimentalJewelApi::class)
internal object OpenFences : org.jetbrains.jewel.markdown.extensions.MarkdownProcessorExtension {
  override val parserExtension = org.commonmark.parser.Parser.ParserExtension { builder ->
    builder.postProcessor { document ->
      document.accept(object : org.commonmark.node.AbstractVisitor() {
        override fun visit(block: org.commonmark.node.FencedCodeBlock) {
          val info = block.info.orEmpty()
          if (block.closingFenceLength == null && j3.diagram.diagramLanguage(fenceLanguage(info)) != null) {
            block.info = "$info $OPEN_FENCE"
          }
        }
      })
      document
    }
  }
}

/**
 * The parser for agent messages: tables, strikethrough, bare links and alerts on top of plain markdown, then what
 * [GfmExtras] reads, then pictures as blocks of their own ([PicturesAsBlocks]), and those left in a link, a heading or
 * a table as links. Of embedded HTML only the tags GitHub keeps are read.
 */
@OptIn(ExperimentalJewelApi::class)
fun chatMarkdownProcessor(): MarkdownProcessor = MarkdownProcessor(
  extensions = listOf(
    GitHubTableProcessorExtension, GitHubStrikethroughProcessorExtension(), AutolinkProcessorExtension,
    org.jetbrains.jewel.markdown.extensions.github.alerts.GitHubAlertProcessorExtension, GfmExtras, PicturesAsBlocks, PicturesAsLinks, OpenFences,
  ),
)

/** Read a fenced block the same way at the top level and inside another block. */
internal fun codePart(block: MarkdownBlock.CodeBlock.FencedCodeBlock): MarkdownPart.Code {
  val info = block.language.orEmpty()
  return MarkdownPart.Code(fenceLanguage(info), block.content.trimEnd('\n', '\r'), arriving = info.endsWith(OPEN_FENCE))
}

/**
 * Parses the whole message once, then takes the top-level fenced code blocks out for j3 to draw. The message is
 * parsed as one document, not cut into pieces first: a fence inside a list item belongs to the list, and a link
 * defined at the end works everywhere above. A fence still open at the end (a message that is still arriving) is
 * code to the end, by the rules of markdown itself.
 */
@OptIn(ExperimentalJewelApi::class)
fun parseMessage(text: String, processor: MarkdownProcessor): List<MarkdownPart> {
  val parts = ArrayList<MarkdownPart>()
  val run = ArrayList<MarkdownBlock>()
  fun closeRun() {
    if (run.isNotEmpty()) parts += MarkdownPart.Blocks(run.toList())
    run.clear()
  }
  for (block in processor.processMarkdownDocument(text)) {
    if (block is MarkdownBlock.CodeBlock.FencedCodeBlock) {
      closeRun()
      parts += codePart(block)
    }
    else {
      run += block
    }
  }
  closeRun()
  return parts
}

/**
 * Parsed messages, most recently used last, held to a total size of text. A message is parsed again each time its
 * text changes while it arrives, and each of those versions lands here: counting entries alone would let a long
 * answer fill the cache with megabytes of its own earlier halves.
 */
class ParsedMessageCache(private val maxChars: Int = 2_000_000) {
  private val entries = LinkedHashMap<String, List<MarkdownPart>>(64, 0.75f, true)

  /** The text held, in characters. */
  var chars = 0
    private set

  @Synchronized
  fun get(text: String): List<MarkdownPart>? = entries[text]

  @Synchronized
  fun put(text: String, parts: List<MarkdownPart>) {
    if (text.length > maxChars) return
    if (entries.put(text, parts) == null) chars += text.length
    val eldest = entries.keys.iterator()
    while (chars > maxChars && eldest.hasNext()) {
      val key = eldest.next()
      if (key == text) continue
      chars -= key.length
      eldest.remove()
    }
  }
}

internal val ParsedMessages = ParsedMessageCache()
