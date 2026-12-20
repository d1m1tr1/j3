package j3.ui.chat

import org.commonmark.node.CustomBlock
import org.commonmark.node.Image
import org.commonmark.node.Node
import org.commonmark.node.Paragraph
import org.commonmark.parser.Parser
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.extensions.MarkdownBlockProcessorExtension
import org.jetbrains.jewel.markdown.extensions.MarkdownProcessorExtension
import org.jetbrains.jewel.markdown.processing.MarkdownProcessor
import java.net.URI
import java.nio.file.Path

/*
 * Pictures in Markdown (plan 2026-12-01, ruling 1). A picture of the thread's folder is drawn at once; one of the
 * web is fetched only when the user says so, or from a host the user named for the project. An agent can put any
 * address in a picture, and a fetch would tell that server what the thread holds.
 */

/** Where a picture comes from, by its address. */
sealed interface PictureSource {
  /** A file of the folder: drawn at once. */
  data class Local(val target: FileTarget) : PictureSource

  /** An https address with its [host]: fetched only on the user's word. */
  data class Web(val url: String, val host: String) : PictureSource

  /** Anything else: the picture is shown as its words. */
  data object None : PictureSource
}

/**
 * Where the picture at [address] comes from, for a text whose folder is [folder] (relative addresses are read from
 * [base]). Only `https` is of the web; `http`, `data:` and an address with a user in it are none. A file must be of
 * [folder]; with no folder there is no file.
 */
fun pictureSource(address: String, folder: Path?, base: Path? = folder): PictureSource {
  val trimmed = address.trim()
  if (trimmed.startsWith("https://", ignoreCase = true)) {
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return PictureSource.None
    val host = uri.host?.lowercase()?.takeIf { pictureHost(it) } ?: return PictureSource.None
    if (uri.rawUserInfo != null) return PictureSource.None
    val port = if (uri.port == -1) "" else ":${uri.port}"
    return PictureSource.Web("https://$host$port${uri.rawPath.orEmpty()}${uri.rawQuery?.let { "?$it" }.orEmpty()}", host)
  }
  if (folder == null) return PictureSource.None
  return fileTarget(trimmed, folder, base ?: folder)?.let { PictureSource.Local(it.copy(line = null)) } ?: PictureSource.None
}

/** Whether [host] is a name or an address a picture may come from: letters, digits, dots and dashes. */
fun pictureHost(host: String): Boolean =
  host.length in 1..253 && host.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' } && !host.startsWith(".") && !host.contains("..")

internal fun readExternalPicture(path: Path): ByteArray? {
  val root = path.root ?: return null
  if (path.parent == null || path != path.normalize()) return null
  return readLocalPicture(root, root.relativize(path).joinToString("/"))
}

/**
 * A picture that stands on its own in the text: its [address] and the words that stand for it; from an `<img>`, the
 * [width] and [height] it asks and the side it stands to ([align]); from a `<picture>`, the address for the dark theme.
 */
data class PictureBlock(
  val address: String, val alt: String, val width: Int? = null, val height: Int? = null, val dark: String? = null, val align: HtmlAlign? = null,
) : MarkdownBlock.CustomBlock

/** The kinds of picture j3 draws, read from their first bytes. */
enum class PictureType(val label: String) { PNG("PNG"), JPEG("JPEG"), GIF("GIF"), WEBP("WebP"), SVG("SVG") }

/**
 * How far into a file the `<svg` or `<!DOCTYPE svg` of an SVG is looked for: past an `<?xml?>` and comments, such as a
 * long licence. A file whose comments run past this is no picture for j3.
 */
const val SVG_HEAD_BYTES = 64 * 1024

/** The kind of picture [bytes] hold, by their first bytes; null for anything else. */
fun pictureType(bytes: ByteArray): PictureType? {
  fun at(index: Int) = if (index < bytes.size) bytes[index].toInt() and 0xFF else -1
  fun ascii(from: Int, text: String) = text.indices.all { at(from + it) == text[it].code }
  return when {
    at(0) == 0x89 && ascii(1, "PNG") -> PictureType.PNG
    at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> PictureType.JPEG
    ascii(0, "GIF87a") || ascii(0, "GIF89a") -> PictureType.GIF
    ascii(0, "RIFF") && ascii(8, "WEBP") -> PictureType.WEBP
    else -> {
      val head = String(bytes, 0, minOf(bytes.size, SVG_HEAD_BYTES), Charsets.UTF_8).trimStart('﻿', ' ', '\t', '\r', '\n')
      val rest = if (head.startsWith("<?xml")) head.substringAfter("?>") else head
      // Comments are passed one after the other, not by a pattern: thousands of them in the head need no stack.
      var at = 0
      while (true) {
        while (at < rest.length && rest[at].isWhitespace()) at++
        if (!rest.startsWith("<!--", at)) break
        val end = rest.indexOf("-->", at + 4)
        if (end < 0) return null
        at = end + 3
      }
      if (rest.startsWith("<svg", at) || rest.startsWith("<!DOCTYPE svg", at)) PictureType.SVG else null
    }
  }
}

/** The most bytes of a picture j3 reads or fetches. */
const val PICTURE_MAX_BYTES = 10 * 1024 * 1024

/**
 * The bytes of the picture [path] of [folder], when it is a picture of [maxBytes] at most; null for anything else.
 * Read as [j3.changes.readInside] reads: each folder on the way is opened from the one above it and no link is
 * followed, so what is read lies in [folder] whatever is done to the path meanwhile. Off the UI thread.
 */
fun readLocalPicture(folder: Path, path: String, maxBytes: Int = PICTURE_MAX_BYTES, secure: Boolean = true): ByteArray? = try {
  // One byte past the limit is read, whatever size the file said when it was opened: a file that grows is not taken whole.
  val read = { channel: java.nio.channels.SeekableByteChannel -> java.nio.channels.Channels.newInputStream(channel).readNBytes(maxBytes + 1) }
  // Strict: a system that cannot open a folder from the one above it reads no picture, rather than one by its path.
  // Without [secure] (a test) it is read as such a system reads.
  val bytes = if (secure) j3.changes.readInside(folder, path, strict = true, block = read) else j3.changes.readInsideNow(folder, path, strict = true, secure = false, block = read)
  bytes.takeIf { it.size <= maxBytes && pictureType(it) != null }
}
catch (e: java.io.IOException) {
  null
}
catch (e: RuntimeException) {
  // Whatever else the read fails with, the picture is shown as its words: a message never breaks on one.
  null
}

/**
 * A picture that stands in a paragraph, a list, a quote, an alert or a `<details>` becomes a [PictureBlock] of its
 * own, between the words around it. One in a link, a heading or a table stays where it is, and [PicturesAsLinks]
 * makes it a link.
 */
@OptIn(ExperimentalJewelApi::class)
internal object PicturesAsBlocks : MarkdownProcessorExtension {
  override val parserExtension: Parser.ParserExtension = object : Parser.ParserExtension {
    override fun extend(parserBuilder: Parser.Builder) {
      parserBuilder.postProcessor { document ->
        lift(document)
        document
      }
    }
  }

  override val blockProcessorExtension: MarkdownBlockProcessorExtension = object : MarkdownBlockProcessorExtension {
    override fun canProcess(block: CustomBlock): Boolean = block is PictureNode
    override fun processMarkdownBlock(block: CustomBlock, processor: MarkdownProcessor): MarkdownBlock.CustomBlock =
      (block as PictureNode).let { PictureBlock(it.address, it.alt, it.html?.width, it.html?.height, it.html?.dark, it.html?.align) }
  }
}

/** A picture taken out of its paragraph. */
private class PictureNode(val address: String, val alt: String, val html: HtmlImage? = null) : CustomBlock()

private fun lift(parent: Node) {
  var node = parent.firstChild
  while (node != null) {
    val next = node.next
    if (node is Paragraph && generateSequence(node.firstChild) { it.next }.any { it is Image }) split(node)
    else if (node.firstChild != null && node !is Paragraph) lift(node)
    node = next
  }
}

/** [paragraph] cut at each picture in it: the words before, the picture, the words after. Empty pieces go. */
private fun split(paragraph: Paragraph) {
  var piece = Paragraph()
  fun close() {
    val blank = generateSequence(piece.firstChild) { it.next }.all { it is org.commonmark.node.SoftLineBreak || it is org.commonmark.node.HardLineBreak || (it is org.commonmark.node.Text && it.literal.isBlank()) }
    if (!blank) paragraph.insertBefore(piece)
    piece = Paragraph()
  }
  var child = paragraph.firstChild
  while (child != null) {
    val next = child.next
    if (child is Image) {
      close()
      paragraph.insertBefore(PictureNode(child.destination.orEmpty(), pictureAlt(child), child as? HtmlImage))
      child.unlink()
    }
    else piece.appendChild(child)
    child = next
  }
  close()
  paragraph.unlink()
}

/** The words of a picture, without their marks. */
private fun pictureAlt(image: Image): String = buildString {
  fun add(node: Node) {
    var child = node.firstChild
    while (child != null) {
      when (child) {
        is org.commonmark.node.Text -> append(child.literal)
        is org.commonmark.node.Code -> append(child.literal)
        else -> add(child)
      }
      child = child.next
    }
  }
  add(image)
}.trim()
