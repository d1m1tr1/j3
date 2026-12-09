package j3.ui.chat

import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.WithInlineMarkdown
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** M.5: HTML inside Markdown, as GitHub renders it, within GitHub's list of tags and attributes. */
class MarkdownHtmlTest {
  private val processor = chatMarkdownProcessor()
  private fun blocks(text: String): List<MarkdownBlock> = parseMessage(text, processor).flatMap { if (it is MarkdownPart.Blocks) it.blocks else emptyList() }
  private fun all(nodes: Iterable<InlineMarkdown>): List<InlineMarkdown> = nodes.flatMap { listOf(it) + if (it is WithInlineMarkdown) all(it.inlineContent) else emptyList() }
  private fun words(nodes: Iterable<InlineMarkdown>): String = all(nodes).joinToString("") {
    when (it) {
      is InlineMarkdown.Text -> it.content
      is InlineMarkdown.Code -> it.content
      InlineMarkdown.HardLineBreak -> "\n"
      InlineMarkdown.SoftLineBreak -> " "
      else -> ""
    }
  }

  /** Every word the blocks show, depth first: what a reader sees as text. */
  private fun shown(blocks: List<MarkdownBlock>): String = blocks.joinToString("\n") { block ->
    when (block) {
      is MarkdownBlock.Paragraph -> words(block.inlineContent)
      is MarkdownBlock.Heading -> words(block.inlineContent)
      is AlignedBlock -> shown(block.children)
      is MarkdownBlock.BlockQuote -> shown(block.children)
      is MarkdownBlock.ListBlock -> block.children.joinToString("\n") { shown(it.children) }
      is MarkdownBlock.CodeBlock -> block.content
      is PictureBlock -> "[picture ${block.address}]"
      else -> block.toString()
    }
  }

  private fun paragraph(block: MarkdownBlock) = block as MarkdownBlock.Paragraph

  @Test
  fun `the README of j3's platform opens with the centred logo, title and line, and no tag as text`() {
    val text = javaClass.getResource("/j3/markdown/platform-readme-head.md")!!.readText()
    val top = blocks(text)
    val head = top.first() as AlignedBlock
    assertEquals(HtmlAlign.CENTER, head.align)
    assertEquals(PictureBlock("./community-resources/resources/j3.svg", "", width = 100, height = 100), head.children[0])
    val title = head.children[1] as MarkdownBlock.Heading
    assertEquals(1, title.level)
    assertEquals("j3", words(title.inlineContent))
    assertEquals("A desktop app for working with coding agents.", words(paragraph(head.children[2]).inlineContent))
    assertEquals(3, head.children.size)
    assertTrue(words(paragraph(top[1]).inlineContent).startsWith("j3 runs coding agents"))
    assertTrue('<' !in shown(top), shown(top))
  }

  @Test
  fun `bold, italics, code and links written as tags are what they say, and entities are read`() {
    val nodes = paragraph(blocks("<b>b</b> <strong>s</strong> <i>i</i> <em>e</em> <code>x &amp;&lt;y</code> <a href=\"https://example.com/a\">link</a>").single()).inlineContent
    val flat = all(nodes)
    assertEquals(listOf("b", "s"), flat.filterIsInstance<InlineMarkdown.StrongEmphasis>().map { words(it.inlineContent) })
    assertEquals(listOf("i", "e"), flat.filterIsInstance<InlineMarkdown.Emphasis>().map { words(it.inlineContent) })
    assertEquals(listOf("x &<y"), flat.filterIsInstance<InlineMarkdown.Code>().map { it.content })
    assertEquals(listOf("https://example.com/a"), flat.filterIsInstance<InlineMarkdown.Link>().map { it.destination })
    assertEquals("© 2026 & a b © © —", words(paragraph((blocks("<p>&copy; 2026 &amp; a&nbsp;b &#169; &#xA9; &mdash;</p>").single() as MarkdownBlock.Paragraph)).inlineContent))
    // A link that goes nowhere j3 follows is its words.
    assertTrue(all(paragraph(blocks("<a href=\"javascript:alert(1)\">x</a>").single()).inlineContent).none { it is InlineMarkdown.Link })
  }

  @Test
  fun `paragraphs, headings, rules, lists, quotes, code and tables written as tags are those blocks`() {
    val right = blocks("<p align=\"right\">words</p>").single() as AlignedBlock
    assertEquals(HtmlAlign.RIGHT, right.align)
    assertEquals("words", words(paragraph(right.children.single()).inlineContent))
    assertEquals(2, (blocks("<h2>Title</h2>").single() as MarkdownBlock.Heading).level)
    assertTrue(blocks("<hr>").single() is MarkdownBlock.ThematicBreak)
    val list = blocks("<ul>\n<li>a</li>\n<li><b>b</b></li>\n</ul>").single() as MarkdownBlock.ListBlock.UnorderedList
    assertEquals(listOf("a", "b"), list.children.map { shown(it.children) })
    assertTrue(blocks("<ol><li>one</li></ol>").single() is MarkdownBlock.ListBlock.OrderedList)
    assertEquals("quoted", shown((blocks("<blockquote>quoted</blockquote>").single() as MarkdownBlock.BlockQuote).children))
    // A `<pre>` at the top is a code block j3 draws itself, with its Copy, as a fenced one is.
    assertEquals(listOf(MarkdownPart.Code("", "a < b\n  c")), parseMessage("<pre><code>a &lt; b\n  c</code></pre>", processor))
    val table = blocks("<table><tr><th>Case</th><th align=\"right\">Result</th></tr><tr><td>Old</td><td>404</td></tr></table>").single()
    val rows = (table as HtmlTableBlock).rows
    assertEquals(listOf(listOf("Case", "Result"), listOf("Old", "404")), rows.map { row -> row.map { words(it.content) } })
    assertEquals(listOf(true, true), rows[0].map { it.header })
    assertEquals(listOf(null, HtmlAlign.RIGHT), rows[0].map { it.align })
    // Rows of fewer cells are made as wide as the widest.
    val ragged = blocks("<table><thead><tr><th>a</th><th>b</th></tr></thead><tbody><tr><td>1</td></tr></tbody></table>").single() as HtmlTableBlock
    assertEquals(listOf(2, 2), ragged.rows.map { it.size })
  }

  @Test
  fun `a picture element shows the source of the theme, and an img keeps its size and nothing else`() {
    val picture = blocks("<picture>\n<source media=\"(prefers-color-scheme: dark)\" srcset=\"dark.png\">\n<img src=\"light.png\" alt=\"Logo\">\n</picture>").single()
    assertEquals(PictureBlock("light.png", "Logo", dark = "dark.png"), picture)
    assertEquals(PictureBlock("a.png", "A", width = 40), blocks("<img src=\"a.png\" alt=\"A\" width=\"40\" onerror=\"x()\" style=\"y\" class=\"z\">").single())
  }

  @Test
  fun `scripts, styles, frames, forms and every other tag are shown as their text, and no other attribute is kept`() {
    val shownText = shown(blocks("<div><script>alert(1)</script><iframe src=\"x\"></iframe><style>p{}</style><form><input></form><object></object><embed></div>"))
    for (tag in listOf("<script>", "<iframe src=\"x\">", "<style>", "<form>", "<input>", "<object>", "<embed>")) assertTrue(tag in shownText, "$tag in $shownText")
    val aligned = blocks("<p onclick=\"x()\" style=\"color:red\" class=\"c\" align=\"center\">w</p>").single() as AlignedBlock
    assertEquals(HtmlAlign.CENTER, aligned.align)
    assertEquals("w", shown(aligned.children))
    // An align that GitHub does not know is no align.
    assertTrue(blocks("<p align=\"justify\">w</p>").single() is MarkdownBlock.Paragraph)
  }

  @Test
  fun `Markdown inside an HTML block is read when a blank line parts it from the tags, as CommonMark says`() {
    val inside = blocks("<div align=\"center\">\n\n**bold** words\n\n- an item\n\n</div>\n\nAfter.")
    val aligned = inside.first() as AlignedBlock
    assertTrue(all(paragraph(aligned.children[0]).inlineContent).any { it is InlineMarkdown.StrongEmphasis }, "${aligned.children}")
    assertTrue(aligned.children[1] is MarkdownBlock.ListBlock)
    assertEquals("After.", words(paragraph(inside[1]).inlineContent))
    // With no blank line it is HTML's text, stars and all.
    assertEquals("**bold**", shown(listOf(blocks("<div>\n**bold**\n</div>").single())))
  }

  @Test
  fun `hostile nesting of block tags is read in time and stops at the deepest nesting`() {
    val text = "<div>".repeat(20_000) + "x" + "</div>".repeat(20_000)
    val read = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofMillis(3_000), org.junit.jupiter.api.function.ThrowingSupplier { blocks(text) })
    var depth = 0
    var block: MarkdownBlock? = read.firstOrNull()
    while (block is AlignedBlock) { depth++; block = block.children.firstOrNull() }
    assertTrue(depth <= HTML_DEPTH_MAX, "$depth")
  }

  @Test
  fun `Codex on 487fb14c99 - a wide table with many empty rows is not made square, and is read in time`() {
    val text = "<table><tr>" + "<td>x</td>".repeat(10_000) + "</tr>" + "<tr></tr>".repeat(10_000) + "</table>"
    val read = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofMillis(5_000), org.junit.jupiter.api.function.ThrowingSupplier { blocks(text) })
    val cells = read.filterIsInstance<HtmlTableBlock>().sumOf { table -> table.rows.sumOf { it.size } }
    assertTrue(cells <= HTML_TABLE_CELLS_MAX + 10_000, "$cells")
  }

  @Test
  fun `Codex on 487fb14c99 - an empty paragraph goes alone, not the block it stands in`() {
    val div = blocks("<div><p></p><p>Kept</p></div>").single() as AlignedBlock
    assertEquals("Kept", shown(div.children))
    val centred = blocks("<div><p align=\"center\"></p><p>Kept too</p></div>").single() as AlignedBlock
    assertEquals("Kept too", shown(centred.children))
  }

  @Test
  fun `Codex on 487fb14c99 - a pre that is not closed yet is code to the end, as it arrives`() {
    assertEquals(listOf(MarkdownPart.Code("", "hello")), parseMessage("<pre>hello", processor))
    assertEquals(listOf(MarkdownPart.Code("", "a\n\nb")), parseMessage("Before.\n\n<pre>a\n\nb", processor).filterIsInstance<MarkdownPart.Code>())
  }

  @Test
  fun `Codex on 487fb14c99 - what a cell holds stays in the cell, paragraphs and Markdown parted by blank lines alike`() {
    val one = blocks("<table><tr><td><p>Kept</p></td><td>b</td></tr></table>").single() as HtmlTableBlock
    assertEquals(listOf(listOf("Kept", "b")), one.rows.map { row -> row.map { words(it.content) } })
    val read = blocks("<table><tr><td>\n\n**text**\n\n</td></tr></table>")
    assertEquals(1, read.size, "$read")
    val inside = read.single() as HtmlTableBlock
    assertEquals("text", words(inside.rows.single().single().content))
    assertTrue(all(inside.rows.single().single().content).any { it is InlineMarkdown.StrongEmphasis })
  }

  @Test
  fun `Codex on 487fb14c99 - words and other tags in a picture are kept as text, and code keeps the space of a line end`() {
    // On lines of its own, as CommonMark starts an HTML block with a tag it does not know as a block.
    val read = blocks("<picture>\nVisible <unknown>t</unknown>\n<img src=\"logo.png\">\n</picture>")
    assertEquals(PictureBlock("logo.png", ""), read.first())
    assertEquals("Visible <unknown>t</unknown>", shown(read.drop(1)))
    val code = all(paragraph(blocks("a <code>first\nsecond</code>").single()).inlineContent).filterIsInstance<InlineMarkdown.Code>().single()
    assertEquals("first second", code.content)
  }

  private fun cell(text: String): HtmlCell {
    val read = blocks(text)
    val table = (read.singleOrNull() as? HtmlTableBlock) ?: ((read.single() as AlignedBlock).children.single() as HtmlTableBlock)
    return table.rows.single().single()
  }

  @Test
  fun `follow-up 3 - a close in a cell closes only what was opened in it, and blocks in a cell are lines of it`() {
    assertEquals("A\nB", words(cell("<div><table><tr><td><div>A</div>B</td></tr></table></div>").content))
    assertEquals("A\nB", words(cell("<table><tr><td><p>A</p>B</td></tr></table>").content))
    assertEquals("A", words(cell("<table><tr><td><p>A</p></td></tr></table>").content))
  }

  @Test
  fun `follow-up 3 - code and pictures in a cell are kept`() {
    assertEquals(listOf("KEPT"), all(cell("<table><tr><td><pre>KEPT</pre></td></tr></table>").content).filterIsInstance<InlineMarkdown.Code>().map { it.content })
    assertEquals(listOf("KEPT"), all(cell("<table><tr><td>\n\n~~~\nKEPT\n~~~\n\n</td></tr></table>").content).filterIsInstance<InlineMarkdown.Code>().map { it.content })
    val picture = cell("<table><tr><td><picture><img src=\"https://example.invalid/a.png\" alt=\"A\"></picture></td></tr></table>").content
    assertTrue(all(picture).any { it is InlineMarkdown.Link || it is InlineMarkdown.Image }, "$picture")
  }

  @Test
  fun `follow-up 4 - details nested deep and parted by blank lines are read in time, as deep as the deepest nesting`() {
    for (levels in listOf(200, 5_000)) {
      val text = "<details>\n\n".repeat(levels) + "text"
      val read = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofMillis(2_000), org.junit.jupiter.api.function.ThrowingSupplier { blocks(text) })
      var depth = 0
      var block: MarkdownBlock? = read.firstOrNull()
      while (block is DetailsBlock) { depth++; block = block.children.firstOrNull() }
      assertTrue(depth in 1..HTML_DEPTH_MAX, "$levels: $depth")
      assertTrue("text" in read.toString(), "$levels")
    }
  }

  @Test
  fun `follow-up 5 - details inside a div folds`() {
    val div = blocks("<div><details><summary>S</summary>B</details></div>").single() as AlignedBlock
    val details = div.children.single() as DetailsBlock
    assertEquals("S", details.summary)
    assertEquals("B", shown(details.children))
    val apart = blocks("<div align=\"center\">\n\n<details open>\n<summary>More</summary>\n\nInside.\n\n</details>\n\n</div>").single() as AlignedBlock
    assertEquals(true, (apart.children.single() as DetailsBlock).open)
    assertEquals("Inside.", shown((apart.children.single() as DetailsBlock).children))
  }

  @Test
  fun `follow-up Codex - a summary left open ends at its details' close, and one parted by blank lines keeps all its words`() {
    val read = blocks("<details><summary>S</details><p>Outside</p>")
    assertEquals("S", (read[0] as DetailsBlock).summary)
    assertEquals("Outside", shown(read.drop(1)))
    val apart = blocks("<details><summary>A\n\nB\n\n</summary></details>").single() as DetailsBlock
    assertEquals("A B", apart.summary)
    assertTrue(apart.children.isEmpty(), "${apart.children}")
  }

  @Test
  fun `follow-up Codex r2 - pictures nested deep around inline HTML are read in time`() {
    // Deeper than this the platform's own parser runs out of stack in its autolink step, HTML or not: a limit of its own.
    val n = 3_000
    val text = "![<br>".repeat(n) + "x" + "](u)".repeat(n)
    org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofMillis(2_000), org.junit.jupiter.api.function.ThrowingSupplier { blocks(text) })
  }

  @Test
  fun `pictures nested deep need no deep stack of the chat's own code`() {
    // A thread of 768 KB: the default of a thread on Linux is 1 MB, and the platform's parser needs more than 512 KB here.
    val n = 3_000
    val text = "![<br>".repeat(n) + "x" + "](u)".repeat(n)
    var failure: Throwable? = null
    val thread = Thread(null, { try { blocks(text) } catch (e: Throwable) { failure = e } }, "j3-small-stack", 768 * 1024L)
    thread.start()
    thread.join()
    assertEquals(null, failure?.toString())
  }

  @Test
  fun `follow-up Codex r2 - a summary's words parted by blank lines join as written, and the first summary names its details`() {
    assertEquals("A internal", (blocks("<details><summary>A\n\ninter**nal**\n\n</summary></details>").single() as DetailsBlock).summary)
    assertEquals("A &lt;", (blocks("<details><summary>A\n\n&amp;lt;\n\n</summary></details>").single() as DetailsBlock).summary)
    val two = blocks("<details><summary>First</summary><summary>Second</summary>Body</details>").single() as DetailsBlock
    assertEquals("First", two.summary)
    assertEquals("SecondBody", shown(two.children).replace(" ", ""))
  }
}
