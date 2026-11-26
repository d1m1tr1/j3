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

  /** A fenced code block at the top level of the message: drawn by j3, with its language and a copy button. */
  data class Code(val language: String, val code: String) : MarkdownPart
}

/** The parser for agent messages: tables, strikethrough and bare links on top of plain markdown. Embedded HTML is not interpreted. */
@OptIn(ExperimentalJewelApi::class)
fun chatMarkdownProcessor(): MarkdownProcessor =
  MarkdownProcessor(extensions = listOf(GitHubTableProcessorExtension, GitHubStrikethroughProcessorExtension(), AutolinkProcessorExtension))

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
      parts += MarkdownPart.Code(block.language.orEmpty().trim().substringBefore(' '), block.content.trimEnd('\n', '\r'))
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
