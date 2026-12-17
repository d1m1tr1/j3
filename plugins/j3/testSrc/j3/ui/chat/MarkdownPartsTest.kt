package j3.ui.chat

import org.jetbrains.jewel.markdown.MarkdownBlock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkdownPartsTest {
  private val processor = chatMarkdownProcessor()
  private fun parts(text: String) = parseMessage(text, processor)
  private fun shape(text: String) = parts(text).map { if (it is MarkdownPart.Code) "Code(${it.language})" else "Blocks(${(it as MarkdownPart.Blocks).blocks.size})" }

  @Test
  fun `prose is one part, however many blocks it has`() {
    assertEquals(listOf("Blocks(3)"), shape("# Title\n\nA paragraph.\n\n- one\n- two"))
    assertEquals(emptyList<String>(), shape(""))
  }

  @Test
  fun `a fenced block between prose is drawn by j3, with its language and exact content`() {
    val all = parts("Before\n\n```kotlin\nval x = 1\n\n  indented\n```\n\nAfter")
    assertEquals(listOf("Blocks(1)", "Code(kotlin)", "Blocks(1)"), all.map { if (it is MarkdownPart.Code) "Code(${it.language})" else "Blocks(${(it as MarkdownPart.Blocks).blocks.size})" })
    assertEquals("val x = 1\n\n  indented", (all[1] as MarkdownPart.Code).code)
  }

  @Test
  fun `a block without a language says so with an empty one`() {
    assertEquals(MarkdownPart.Code("", "x"), parts("```\nx\n```").single())
    assertEquals(MarkdownPart.Code("py", "print(1)"), parts("~~~py\nprint(1)\n~~~").single())
  }

  @Test
  fun `a fence still open at the end is code to the end`() {
    // What a message looks like while it is still arriving.
    assertEquals(listOf(MarkdownPart.Code("sh", "npm ci\nnpm te")), parts("Run this:\n```sh\nnpm ci\nnpm te").drop(1))
  }

  @Test
  fun `only a closing fence completes a Mermaid block even after a message ends`() {
    val code = "flowchart TD\nA --> B"
    val open = "```mermaid\n$code"
    assertEquals(MarkdownPart.Code("mermaid", code), parts("$open\n```").single())
    assertEquals(MarkdownPart.Code("mermaid", code, arriving = true), parts(open).single())
    assertEquals(MarkdownPart.Code("mermaid", code, arriving = true), readMarkdown("$open\n", processor).single())
    assertEquals(MarkdownPart.Code("Mermaid", code, arriving = true), parts("~~~Mermaid\toptions\n$code").single())
    assertEquals(MarkdownPart.Code("mermaidjs", code), parts("```mermaidjs\n$code").single())
  }

  @Test
  fun `open Mermaid fences keep their state inside a list and a quote`() {
    val list = (parts("- ```Mermaid\n  graph TD").single() as MarkdownPart.Blocks).blocks.single() as MarkdownBlock.ListBlock
    val quote = (parts("> ```Mermaid\n> graph TD").single() as MarkdownPart.Blocks).blocks.single() as MarkdownBlock.BlockQuote
    for (block in listOf(list.children.single().children.single(), quote.children.single())) {
      assertEquals(MarkdownPart.Code("Mermaid", "graph TD", arriving = true), codePart(block as MarkdownBlock.CodeBlock.FencedCodeBlock))
    }
  }

  @Test
  fun `a message cannot mark a closed block as open`() {
    for (marker in listOf("\u0000open", "&#0;open", "&#x0;open")) {
      assertEquals(MarkdownPart.Code("mermaid", "graph TD"), parts("```mermaid $marker\ngraph TD\n```").single())
    }
  }

  @Test
  fun `a fence inside a list item stays in the list, and what follows is not swallowed`() {
    // Splitting by lines would take the indented closing fence for an opening one and turn "After" into code.
    val all = parts("- ```\n  x\n  ```\n\nAfter")
    assertTrue(all.none { it is MarkdownPart.Code }, "$all")
    val blocks = (all.single() as MarkdownPart.Blocks).blocks
    assertEquals(2, blocks.size)
    assertTrue(blocks[0] is MarkdownBlock.ListBlock && blocks[1] is MarkdownBlock.Paragraph, "$blocks")
  }

  @Test
  fun `a link defined at the end of the message works above a code block`() {
    val all = parts("[docs][d]\n\n```\nx\n```\n\n[d]: https://example.com")
    val first = (all.first() as MarkdownPart.Blocks).blocks.single() as MarkdownBlock.Paragraph
    assertTrue(first.inlineContent.toString().contains("https://example.com"), "the reference was not resolved: ${first.inlineContent}")
  }

  @Test
  fun `two blocks in a row are two parts, in order`() {
    assertEquals(listOf("Code(a)", "Code(b)"), shape("```a\n1\n```\n\n```b\n2\n```"))
  }

  @Test
  fun `an indented code block is left to the renderer`() {
    assertEquals(listOf("Blocks(2)"), shape("Text\n\n    indented code  \n"))
  }

  @Test
  fun `a table and strikethrough are understood`() {
    val blocks = (parts("| a | b |\n|---|---|\n| 1 | 2 |\n\n~~gone~~").single() as MarkdownPart.Blocks).blocks
    assertEquals(2, blocks.size)
    assertTrue(blocks[0] !is MarkdownBlock.Paragraph, "the table was read as a paragraph")
  }

  @Test
  fun `the cache of parsed messages is held to a size, dropping what was used longest ago`() {
    val cache = ParsedMessageCache(maxChars = 100)
    cache.put("a".repeat(40), emptyList())
    cache.put("b".repeat(40), emptyList())
    cache.get("a".repeat(40))
    cache.put("c".repeat(40), emptyList())
    assertTrue(cache.get("a".repeat(40)) != null && cache.get("c".repeat(40)) != null)
    assertEquals(null, cache.get("b".repeat(40)))
    // Something larger than the whole budget is not kept at all.
    cache.put("d".repeat(500), emptyList())
    assertEquals(null, cache.get("d".repeat(500)))
    assertTrue(cache.chars <= 100)
  }

  @Test
  fun `a picture in a plan is a picture block of its own, and the renderer loads none by itself`() {
    // The text of a plan card, as the agent may write it: one picture from the web, one from the disk, one with no words.
    // Plan 2026-12-01, ruling 1: each is a block the picture view draws, by where it comes from ([pictureSource]).
    val plan = "1. Look at ![the web](http://example.invalid/a.png)\n2. And at ![the disk](file:///etc/hosts)\n3. ![](https://example.invalid/c.png) and ![**bold** `code`](x.png \"said\")\n\n" +
               "<img src=\"http://example.invalid/b.png\">"
    fun pictures(block: MarkdownBlock): List<PictureBlock> = when (block) {
      is PictureBlock -> listOf(block)
      is MarkdownBlock.ListBlock -> block.children.flatMap { item -> item.children.flatMap(::pictures) }
      else -> emptyList()
    }
    fun images(block: MarkdownBlock): List<org.jetbrains.jewel.markdown.InlineMarkdown> = when (block) {
      is MarkdownBlock.Paragraph -> block.inlineContent.filterIsInstance<org.jetbrains.jewel.markdown.InlineMarkdown.Image>()
      is MarkdownBlock.ListBlock -> block.children.flatMap { item -> item.children.flatMap(::images) }
      else -> emptyList()
    }
    val blocks = parts(plan).flatMap { (it as MarkdownPart.Blocks).blocks }
    assertEquals(emptyList<Any>(), blocks.flatMap(::images))
    assertEquals(
      listOf("http://example.invalid/a.png" to "the web", "file:///etc/hosts" to "the disk", "https://example.invalid/c.png" to "", "x.png" to "bold code", "http://example.invalid/b.png" to ""),
      blocks.flatMap(::pictures).map { it.address to it.alt },
    )
    // None of these is fetched or read by itself: http and a file outside the folder are words, https asks first.
    val folder = java.nio.file.Path.of("/w/proj")
    assertEquals(PictureSource.None, pictureSource("http://example.invalid/a.png", folder))
    assertEquals(PictureSource.None, pictureSource("file:///etc/hosts", folder))
    assertTrue(pictureSource("https://example.invalid/c.png", folder) is PictureSource.Web)
    // The renderer draws a picture only through j3's own picture view: the platform's image extension is never given.
    val drawn = chatRendererExtensions(object : org.jetbrains.jewel.markdown.extensions.MarkdownRendererExtension {})
    // The table, struck text, and j3's alerts, HTML blocks set to a side (M.5), HTML tables (M.5), details, footnotes, pictures and kept tags.
    assertEquals(9, drawn.size)
    assertTrue(drawn.all { it.imageRendererExtension == null })
    // A link is followed only by a click, and then only one to the web ([opensInBrowser]).
    assertTrue(opensInBrowser("https://example.invalid/x") && opensInBrowser("http://example.invalid/x"))
    for (address in listOf("file:///etc/hosts", "FILE:///etc/hosts", "/etc/hosts", "javascript:alert(1)", "j3://open", " http://example.invalid", "")) assertTrue(!opensInBrowser(address), address)
  }

  @Test
  fun `a picture is a link in a heading and a table, a block in a quote, and stays as written in code`() {
    val text = "# Head ![h](http://example.invalid/h.png)\n\n> quoted ![q](http://example.invalid/q.png)\n\n| a | b |\n|---|---|\n| ![t](http://example.invalid/t.png) | x |\n\n" +
               "Inline `![c](http://example.invalid/c.png)` stays.\n\n```\n![f](http://example.invalid/f.png)\n```"
    val all = parts(text)
    val said = all.filterIsInstance<MarkdownPart.Blocks>().joinToString(" ") { it.blocks.toString() }
    assertTrue("Image(" !in said, said)
    for (letter in listOf("h", "t")) assertTrue("Link(destination='http://example.invalid/$letter.png'" in said, "$letter: $said")
    assertTrue("PictureBlock(address=http://example.invalid/q.png, alt=q," in said, said)
    assertTrue("Code(content='![c](http://example.invalid/c.png)')" in said, said)
    assertEquals(listOf("![f](http://example.invalid/f.png)"), all.filterIsInstance<MarkdownPart.Code>().map { it.code })
  }

  @Test
  fun `a picture says its words, its address when it has none, and a plain word when it has neither`() {
    assertEquals("a chart", pictureWords(" a chart ", "http://example.invalid/a.png"))
    assertEquals("http://example.invalid/a.png", pictureWords("", "http://example.invalid/a.png"))
    assertEquals("http://example.invalid/a.png", pictureWords("  ", " http://example.invalid/a.png "))
    assertEquals("picture", pictureWords("", ""))
    // Words nobody can see are no words: the address is said.
    assertEquals("http://example.invalid/a.png", pictureWords("\u200B", "http://example.invalid/a.png"))
    assertEquals("http://example.invalid/a.png", pictureWords("a\u202Eb", "http://example.invalid/a.png"))
  }
}
