package j3.ui.chat

import j3.diagram.DiagramKind
import j3.diagram.DiagramResult
import j3.diagram.Measure
import j3.diagram.readDiagram
import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.WithInlineMarkdown
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class MarkdownGfmTest {
  private val processor = chatMarkdownProcessor()
  private fun blocks(text: String): List<MarkdownBlock> = parseMessage(text, processor).flatMap { if (it is MarkdownPart.Blocks) it.blocks else emptyList() }
  private fun inlines(text: String): List<InlineMarkdown> = (blocks(text).single() as MarkdownBlock.Paragraph).inlineContent.toList()

  /** Every inline node of [nodes], depth first. */
  private fun all(nodes: Iterable<InlineMarkdown>): List<InlineMarkdown> = nodes.flatMap { listOf(it) + if (it is WithInlineMarkdown) all(it.inlineContent) else emptyList() }

  private fun words(nodes: Iterable<InlineMarkdown>): String = all(nodes).joinToString("") {
    when (it) {
      is InlineMarkdown.Text -> it.content
      is InlineMarkdown.Code -> it.content
      InlineMarkdown.HardLineBreak -> "\n"
      else -> ""
    }
  }

  @Test
  fun installerLinksRevealOnlyOnAnExplicitChatClick() {
    val folder = Path.of("/project")
    val opened = mutableListOf<FileTarget>()
    val revealed = mutableListOf<Path>()
    val chat = MarkdownPlace(folder, reveal = { revealed.add(it) }) { opened.add(it) }
    val link = all(inlines("[Updated Mac installer](file:///private/tmp/j3%20build/j3-aarch64.dmg)"))
      .filterIsInstance<InlineMarkdown.Link>().single().destination
    MarkdownPlace(folder) { opened.add(it) }.follow(link)
    for (bad in listOf("../outside", "//host/share", "file://host/share", "file:////host/share", "file:/%2Fhost/share",
                       "file:///bad%00name", "file:///tmp/a?x=1", "javascript:x", "https://example.org")) chat.follow(bad)
    assertTrue(opened.isEmpty())
    assertTrue(revealed.isEmpty())
    chat.follow(link)
    chat.follow("/private/tmp/j3%20build/preview.png")
    chat.follow("file:///project/src/Main.kt#L12")
    assertEquals(listOf(Path.of("/private/tmp/j3 build/j3-aarch64.dmg"), Path.of("/private/tmp/j3 build/preview.png")), revealed)
    assertEquals(listOf(FileTarget("src/Main.kt", 12)), opened)
  }

  @Test
  fun `the five alerts of GitHub are read, also inside a list, and an ordinary quote stays a quote`() {
    val kinds = listOf("NOTE", "TIP", "IMPORTANT", "WARNING", "CAUTION").map { alertOf(blocks("> [!$it]\n> words").single())?.kind }
    assertEquals(AlertKind.entries.toList(), kinds)
    assertTrue(blocks("> just a quote").single() is MarkdownBlock.BlockQuote)
    val list = blocks("- item\n\n  > [!WARNING]\n  > careful").single() as MarkdownBlock.ListBlock
    assertTrue(list.children.single().children.any { alertOf(it)?.kind == AlertKind.WARNING }, "${list.children}")
  }

  @Test
  fun `each alert has its own colour, readable on a panel in both themes, and its own icon`() {
    val kinds = AlertKind.entries
    for (dark in listOf(true, false)) {
      val ground = if (dark) j3.ui.kit.KitColor.SurfaceIsland.dark else j3.ui.kit.KitColor.SurfaceIsland.light
      for (kind in kinds) assertTrue(contrast(alertColor(kind, dark), ground) >= 4.5) { "$kind dark=$dark" }
      assertEquals(kinds.size, kinds.map { alertColor(it, dark) }.toSet().size)
    }
    // The colours of the board, in the dark.
    assertEquals(0x6B9BFA, alertColor(AlertKind.NOTE, dark = true))
    assertEquals(0xE0A84A, alertColor(AlertKind.WARNING, dark = true))
    assertEquals(kinds.size, kinds.map { alertIcon(it) }.toSet().size)
    assertEquals(listOf("Note", "Tip", "Important", "Warning", "Caution"), kinds.map { it.title })
  }

  @Test
  fun `footnotes are numbered by their first mention and gathered at the end, once each`() {
    val all = blocks("Second[^b] and first[^a], again[^b].\n\n[^a]: The a note.\n[^b]: The b note.\n\n[^unused]: Never named.\n\nAfter.")
    val notes = all.last() as FootnotesBlock
    assertEquals(listOf(1, 2), notes.entries.map { it.number })
    assertEquals(listOf("The b note.", "The a note."), notes.entries.map { words((it.blocks.single() as MarkdownBlock.Paragraph).inlineContent) })
    val refs = all(all.first().let { (it as MarkdownBlock.Paragraph).inlineContent }).filterIsInstance<HtmlSpan>().filter { it.kind == SpanKind.NOTE }
    assertEquals(listOf("1", "2", "1"), refs.map { words(it.inlineContent) })
    assertTrue(all.none { it is MarkdownBlock.Paragraph && words(it.inlineContent).contains("[^") }, "$all")
  }

  @Test
  fun `a mention of a note that does not exist stays as it was written`() {
    assertEquals("See [^nope].", words(inlines("See [^nope].")))
    assertTrue(blocks("See [^nope].").none { it is FootnotesBlock })
  }

  @Test
  fun `a note whose text is one address is still a note, not a link definition`() {
    val all = blocks("Read[^1].\n\n[^1]: https://example.com/x")
    assertTrue(all.last() is FootnotesBlock, "$all")
    val first = all((all.first() as MarkdownBlock.Paragraph).inlineContent)
    assertFalse(first.any { it is InlineMarkdown.Link }, "$first")
    assertTrue(first.any { it is HtmlSpan && it.kind == SpanKind.NOTE }, "$first")
  }

  @Test
  fun `emoji shortcodes become emoji, outside code only, and an unknown one stays`() {
    assertEquals("Ship it 🚀 now :not-an-emoji: 👍 👍", words(inlines("Ship it :rocket: now :not-an-emoji: :+1: :thumbsup:")))
    assertEquals(":rocket:", (inlines("`:rocket:`").single() as InlineMarkdown.Code).content)
    assertEquals("🚀", emojiFor("rocket"))
    assertNull(emojiFor("nothing-like-this"))
    assertTrue(EMOJI_COUNT >= 150) { "$EMOJI_COUNT" }
  }

  @Test
  fun `details folds what stands between its tags, with its summary, open when it says so`() {
    val text = "<details open>\n<summary>The <b>title</b></summary>\n\nInside **here**.\n\n- a list\n\n</details>\n\nAfter."
    val all = blocks(text)
    val details = all.first() as DetailsBlock
    assertEquals("The title", details.summary)
    assertTrue(details.open)
    assertEquals(2, details.children.size, "${details.children}")
    assertTrue(details.children[1] is MarkdownBlock.ListBlock)
    assertEquals("After.", words((all[1] as MarkdownBlock.Paragraph).inlineContent))
    assertFalse((blocks("<details><summary>S</summary>\n\nx\n\n</details>").single() as DetailsBlock).open)
    assertEquals("<details> & \"it\"", (blocks("<details><summary>&lt;details&gt; &amp; &quot;it&quot;</summary>\n\nx\n\n</details>").single() as DetailsBlock).summary)
  }

  @Test
  fun `details with no end folds the rest, and one written on a single line keeps its words`() {
    val open = blocks("<details>\n<summary>S</summary>\n\nx\n\ny").single() as DetailsBlock
    assertEquals(2, open.children.size)
    val single = blocks("<details><summary>Short</summary>Body words</details>").single() as DetailsBlock
    assertEquals("Short", single.summary)
    assertEquals("Body words", words((single.children.single() as MarkdownBlock.Paragraph).inlineContent))
  }

  @Test
  fun `br, sub, sup and kbd are kept, as GitHub keeps them`() {
    val nodes = inlines("H<sub>2</sub>O, x<sup>2</sup>, <kbd>⌘</kbd><kbd>K</kbd> and<br>a break")
    val spans = all(nodes).filterIsInstance<HtmlSpan>()
    assertEquals(listOf(SpanKind.SUB, SpanKind.SUP, SpanKind.KBD, SpanKind.KBD), spans.map { it.kind })
    assertEquals(listOf("2", "2", "⌘", "K"), spans.map { words(it.inlineContent) })
    assertTrue(nodes.contains(InlineMarkdown.HardLineBreak), "$nodes")
    assertTrue(all(nodes).none { it is InlineMarkdown.HtmlInline }, "$nodes")
  }

  @Test
  fun `any other tag is shown as the text it is, and a comment is not shown`() {
    assertEquals("a <span style=\"x\">b</span> c", words(inlines("a <span style=\"x\">b</span> c")))
    assertEquals("an unclosed <sub>tag", words(inlines("an unclosed <sub>tag")))
    // M.5: the div is kept, as GitHub keeps it; the script in it is the text it is.
    val block = (blocks("<div align=\"center\">\n<script>alert(1)</script>\n</div>").single() as AlignedBlock).children.single() as MarkdownBlock.Paragraph
    assertEquals("<script>alert(1)</script>", words(block.inlineContent))
    assertEquals("before  after", words(inlines("before <!-- hidden --> after")))
    assertTrue(blocks("<!-- a comment\nover lines -->").isEmpty())
  }

  @Test
  fun `an img tag is a picture like one written in markdown`() {
    assertEquals(blocks("![The flow](docs/a.png)"), blocks("<img src=\"docs/a.png\" alt=\"The flow\">"))
    // M.5: its width is kept, as GitHub keeps it.
    assertEquals(PictureBlock("docs/a.png", "The flow", width = 200), blocks("<img src=\"docs/a.png\" alt=\"The flow\" width=\"200\">").single())
    assertEquals(PictureBlock("docs/a.png", "The flow"), blocks("<img src=\"docs/a.png\" alt=\"The flow\">").single())
  }

  @Test
  fun `a link goes to the web, to a thread or to a file, and anything else is plain text`() {
    assertEquals(LinkKind.WEB, linkKind("https://example.com"))
    assertEquals(LinkKind.THREAD, linkKind("j3://thread/abc"))
    assertEquals(LinkKind.FILE, linkKind("src/Main.kt#L12"))
    assertEquals(LinkKind.FILE, linkKind("file:///w/src/Main.kt"))
    assertEquals(LinkKind.FILE, linkKind("/w/src/Main.kt"))
    for (other in listOf("javascript:alert(1)", "mailto:a@b.c", "vscode://x", "#heading", "data:text/html,x", "//host/x", "")) {
      assertEquals(LinkKind.NONE, linkKind(other), other)
    }
    val nodes = inlines("[run](javascript:alert(1)) and [file](src/A.kt) and [web](https://e.com)")
    assertEquals(listOf("src/A.kt", "https://e.com"), all(nodes).filterIsInstance<InlineMarkdown.Link>().map { it.destination })
    assertEquals("run and file and web", words(nodes))
  }

  @Test
  fun `a file link opens a file of the folder, at its line, and nothing outside it`() {
    val folder = Path.of("/w/proj")
    assertEquals(FileTarget("src/Main.kt", 12), fileTarget("src/Main.kt#L12", folder))
    assertEquals(FileTarget("src/Main.kt", 12), fileTarget("src/Main.kt#L12-L20", folder))
    assertEquals(FileTarget("src/Main.kt", null), fileTarget("./src/Main.kt", folder))
    assertEquals(FileTarget("my file.md", null), fileTarget("my%20file.md", folder))
    assertEquals(FileTarget("src/Main.kt", 3), fileTarget("/w/proj/src/Main.kt#L3", folder))
    assertEquals(FileTarget("src/Main.kt", null), fileTarget("file:///w/proj/src/Main.kt", folder))
    assertEquals(FileTarget("docs/b.md", null), fileTarget("b.md", folder, base = folder.resolve("docs")))
    assertEquals(FileTarget("src/A.kt", null), fileTarget("../src/A.kt", folder, base = folder.resolve("docs")))
    for (outside in listOf("../other/x", "/etc/passwd", "file:///etc/passwd", "src/../../x", "https://e.com/a.kt", "javascript:x")) {
      assertNull(fileTarget(outside, folder), outside)
    }
    assertNull(fileTarget("/w/project-two/x", folder))
  }

  @Test
  fun `the folder of a Markdown file's page is the project it is in, else the file's own folder`() {
    val projects = listOf("/w/proj", "/w/proj/sub", "/w/other")
    assertEquals(Path.of("/w/proj/sub"), markdownFolder(Path.of("/w/proj/sub/docs/a.md"), projects))
    assertEquals(Path.of("/w/proj"), markdownFolder(Path.of("/w/proj/README.md"), projects))
    assertEquals(Path.of("/tmp/notes"), markdownFolder(Path.of("/tmp/notes/a.md"), projects))
    assertEquals(Path.of("/w/proj"), markdownFolder(Path.of("/w/proj-two/../proj/a.md"), projects))
  }

  @Test
  fun `a code span that names a file is a link to that file, at its line`() {
    assertEquals("docs/plans/work.md", codeFileLink("docs/plans/work.md"))
    assertEquals("src/j3/ui/ChatView.kt#L221", codeFileLink("src/j3/ui/ChatView.kt:221"))
    assertEquals("src/A.kt#L12", codeFileLink("src/A.kt:12:5"))
    assertEquals("src/A.kt", codeFileLink("./src/A.kt"))
    assertEquals("/w/src/A.kt", codeFileLink("/w/src/A.kt"))
    assertEquals("docs/a%20b.md", codeFileLink("docs/a b.md"))
    assertEquals(".github/workflows/tests.yml", codeFileLink(".github/workflows/tests.yml"))
    // An address with marks in the name is read back as the same file and line.
    assertEquals(FileTarget("docs/a%20 b#+.md", 12), fileTarget(codeFileLink("docs/a%20 b#+.md:12")!!, Path.of("/w")))
    // No folder, no ending, a branch, a command, an address, a pattern: not a file to open.
    for (not in listOf("ChatView.kt", "j3/main", "docs/plans", "./tests.cmd --module x", "git add a/b.kt", "https://a.b/c.md", "a/*.kt", "a/[bc].kt", "a/{b,c}.kt", "f(a/b.kt)", "example.com/a.html", "www.example.org/x/a.md", "@scope/pkg.js", "1/2.5", "~/x/a.md", "a/b.md:", "", "a//b.md".repeat(80))) {
      assertNull(codeFileLink(not), not)
    }
    val link = all(inlines("Plan: `docs/plans/work.md`, see `ChatView.kt` and `src/A.kt:12`.")).filterIsInstance<InlineMarkdown.Link>()
    assertEquals(listOf("docs/plans/work.md", "src/A.kt#L12"), link.map { it.destination })
    // The link holds the code span: it keeps its look and its words.
    assertEquals(listOf("docs/plans/work.md", "src/A.kt:12"), link.map { (it.inlineContent.single() as InlineMarkdown.Code).content })
    assertEquals(FileTarget("docs/plans/work.md", null), fileTarget(link[0].destination, Path.of("/w")))
    assertEquals(FileTarget("src/A.kt", 12), fileTarget(link[1].destination, Path.of("/w")))
    // A code span inside a link keeps the link it has.
    assertEquals(listOf("https://a.b"), all(inlines("[`src/A.kt`](https://a.b)")).filterIsInstance<InlineMarkdown.Link>().map { it.destination })
  }

  @Test
  fun `a heading's link is the address GitHub gives it`() {
    assertEquals("keep-the-file-name-of-a-pasted-image", headingSlug("Keep the file name of a pasted image"))
    assertEquals("whats-new-in-v2", headingSlug("What's new in v2?"))
    assertEquals("a_b----c", headingSlug("A_b -- c"))
    assertEquals("über-straße", headingSlug("Über Straße"))
  }

  @Test
  fun `a task item has a box that says whether it is done, and its words without the mark`() {
    val list = blocks(taskMarks("- [x] done thing\n- [ ] open thing\n- plain")).single() as MarkdownBlock.ListBlock
    val tasks = list.children.map { taskItem(it) }
    assertEquals(listOf(true, false), tasks.take(2).map { it!!.done })
    assertEquals("done thing", words((tasks[0]!!.item.children.first() as MarkdownBlock.Paragraph).inlineContent))
    assertNull(tasks[2])
  }

  @Test
  fun `mermaid and math keep their language names outside a diagram card`() {
    assertEquals("mermaid", languageLabel("mermaid"))
    assertEquals("math", languageLabel("math"))
  }

  @Test
  fun `a fenced block inside a list or a quote is a fenced block the renderer draws`() {
    val list = blocks("- item\n\n  ```kotlin\n  val x = 1\n  ```").single() as MarkdownBlock.ListBlock
    assertTrue(list.children.single().children.any { it is MarkdownBlock.CodeBlock.FencedCodeBlock })
  }

  @Test
  fun `list quote alert and details keep the complete closed diagram`() {
    val code = "flowchart TD\nA[Paste] --> B{Has pictures?}"
    val fence = "```mermaid\n$code\n```"
    val quote = fence.prependIndent("> ")
    val list = blocks("- " + fence.replace("\n", "\n  ")).single() as MarkdownBlock.ListBlock
    val quoted = blocks(quote).single() as MarkdownBlock.BlockQuote
    val note = requireNotNull(alertOf(blocks("> [!NOTE]\n$quote").single()))
    val details = blocks("<details>\n<summary>Diagram</summary>\n\n$fence\n\n</details>").single() as DetailsBlock
    for (children in listOf(list.children.single().children, quoted.children, note.blocks, details.children)) {
      val nested = children.single() as MarkdownBlock.CodeBlock.FencedCodeBlock
      assertEquals(MarkdownPart.Code("mermaid", code, arriving = false), codePart(nested))
    }
  }

  @Test
  fun `a fence that starts with a list marker keeps task syntax in its source`() {
    val open = "- - ~~~mermaid\n    - [x] literal"
    assertEquals("$open\n- ☑ next", taskMarks("$open\n- [x] next"))
    assertEquals("- ```inline```\n- ☑ next", taskMarks("- ```inline```\n- [x] next"))
    for (marker in listOf("- ", "1. ", "2) ", "* ", "+ ")) {
      val code = "flowchart TD\n- [x] literal\n- [ ] literal"
      val fence = "```mermaid\n$code\n```"
      val item = marker + fence.replace("\n", "\n" + " ".repeat(marker.length))
      val marked = taskMarks("$item\n- [x] actual task")
      assertEquals("$item\n- ☑ actual task", marked)
      val list = blocks(marked).first() as MarkdownBlock.ListBlock
      val nested = list.children.first().children.single() as MarkdownBlock.CodeBlock.FencedCodeBlock
      assertEquals(MarkdownPart.Code("mermaid", code), codePart(nested))
    }
  }

  @Test
  fun `list fences use columns for tabs and allow only three extra spaces before a closer`() {
    val tabbed = "- ```mermaid\n\t- [x] literal\n  ```"
    val indented = "- ```mermaid\n      ```\n  - [x] literal\n     ```"
    val continued = "10. item\n\n    ```mermaid\n    - [x] literal\n    ```"
    val items = listOf(tabbed, indented, continued)
    val marked = items.map { taskMarks("$it\n- [x] actual task") }
    assertEquals(items.map { "$it\n- ☑ actual task" }, marked)
    fun source(text: String): MarkdownPart.Code {
      val list = blocks(text).first() as MarkdownBlock.ListBlock
      val nested = list.children.first().children.last() as MarkdownBlock.CodeBlock.FencedCodeBlock
      return codePart(nested)
    }
    for ((item, result) in items.zip(marked)) {
      val code = source(result)
      assertEquals(source(item), code)
      assertFalse(code.arriving)
    }
  }

  @Test
  fun `forty diagrams remain separate in one message`() {
    val text = (1..40).joinToString("\n\n") { "```mermaid\nflowchart TD\nA --> B$it\n```" }
    val expected = (1..40).map { MarkdownPart.Code("mermaid", "flowchart TD\nA --> B$it") }
    assertEquals(expected, readMarkdown(text, processor))
  }

  @Test
  fun `the sample text has every construct the renderer draws`() {
    val all = parseMessage(taskMarks(MARKDOWN_SAMPLE), processor)
    val diagrams = all.filterIsInstance<MarkdownPart.Code>().filter { it.language == "mermaid" }
    assertEquals(2, diagrams.size)
    assertTrue(diagrams.none { it.arriving })
    val measure = Measure { text, _ -> text.length * 7f }
    val drawings = diagrams.map { readDiagram(it.code, measure) as DiagramResult.Drawn }
    assertEquals(DiagramKind.FLOWCHART, drawings[0].kind)
    assertEquals("Flowchart, 5 boxes, 5 arrows", drawings[0].description)
    assertEquals(DiagramKind.SEQUENCE, drawings[1].kind)
    assertEquals("Sequence diagram, 3 participants, 6 messages", drawings[1].description)
    val flat = all.flatMap { if (it is MarkdownPart.Blocks) it.blocks else emptyList() }
    fun deep(list: List<MarkdownBlock>): List<MarkdownBlock> = list.flatMap { block ->
      listOf(block) + when (block) {
        is MarkdownBlock.BlockQuote -> deep(block.children)
        is MarkdownBlock.ListBlock -> deep(block.children)
        is MarkdownBlock.ListItem -> deep(block.children)
        is DetailsBlock -> deep(block.children)
        else -> alertOf(block)?.let { deep(it.blocks) } ?: emptyList()
      }
    }
    val blocks = deep(flat)
    assertTrue(all.any { it is MarkdownPart.Code })
    assertTrue(blocks.mapNotNull { alertOf(it)?.kind }.containsAll(listOf(AlertKind.NOTE, AlertKind.WARNING)))
    for (kind in listOf("Heading", "BlockQuote", "DetailsBlock", "FootnotesBlock", "FencedCodeBlock", "OrderedList", "UnorderedList")) {
      assertTrue(blocks.any { it::class.simpleName == kind }, "no $kind in the sample")
    }
    assertTrue(blocks.filterIsInstance<MarkdownBlock.ListItem>().any { taskItem(it)?.done == true })
    assertTrue(blocks.filterIsInstance<MarkdownBlock.ListItem>().any { taskItem(it)?.done == false })
    assertTrue(blocks.any { it is MarkdownBlock.CustomBlock && it::class.simpleName!!.contains("Table") })
    val spans = blocks.flatMap { if (it is WithInlineMarkdown) all(it.inlineContent) else emptyList() }
    assertTrue(spans.filterIsInstance<HtmlSpan>().map { it.kind }.containsAll(SpanKind.entries), "${spans.filterIsInstance<HtmlSpan>()}")
    assertTrue(words(spans).contains("🚀"))
  }

  /** Parses [text] and says how long it took, failing past [ms]. */
  private fun parsedWithin(ms: Long, text: String): List<MarkdownBlock> =
    org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofMillis(ms), org.junit.jupiter.api.function.ThrowingSupplier { blocks(text) })

  @Test
  fun `hostile HTML is read in time and without running out of stack (Codex on b1cdaa43b3)`() {
    // Many comments then a word: a regular expression that backtracks takes for ever here.
    parsedWithin(2_000, "<div>" + "<!--x-->".repeat(4_000) + "x</div>")
    parsedWithin(2_000, "<!--x-->".repeat(4_000) + "x")
    parsedWithin(2_000, "<div>" + "<!--".repeat(4_000) + "</div>")
    // Many tags that open and never close, and tags nested very deep.
    parsedWithin(2_000, "a " + "<sub>".repeat(20_000) + "x")
    val deep = parsedWithin(3_000, "a " + "<sup>".repeat(5_000) + "x" + "</sup>".repeat(5_000))
    val spans = all((deep.single() as MarkdownBlock.Paragraph).inlineContent).filterIsInstance<HtmlSpan>()
    assertTrue(spans.size <= SPAN_DEPTH_MAX, "${spans.size}")
  }

  @Test
  fun `a mention inside a note that is never mentioned numbers nothing (Codex on b1cdaa43b3)`() {
    val all = blocks("[^unused]: hidden [^b]\n\nVisible[^a].\n\n[^a]: A, see[^b].\n[^b]: B.")
    val notes = all.last() as FootnotesBlock
    assertEquals(listOf("A, see2.", "B."), notes.entries.map { words((it.blocks.single() as MarkdownBlock.Paragraph).inlineContent) })
    val first = all((all.first() as MarkdownBlock.Paragraph).inlineContent).filterIsInstance<HtmlSpan>()
    assertEquals(listOf("1"), first.map { words(it.inlineContent) })
  }

  @Test
  fun `a tag past the deepest nesting keeps its own close (Codex on e2f9414b41)`() {
    val text = "<sup>".repeat(SPAN_DEPTH_MAX + 1) + "x" + "</sup>".repeat(SPAN_DEPTH_MAX) + "y</sup>"
    val outer = inlines(text).filterIsInstance<HtmlSpan>().single()
    assertTrue(words(listOf(outer)).endsWith("y"), words(listOf(outer)))
  }

  @Test
  fun `a link to a drive of Windows names its file, and nothing else does`() {
    assertEquals("C:/work/a b.txt", drivePath("C:/work/a%20b.txt#L3"))
    assertEquals("c:/work/a.txt", drivePath("c:\\work\\a.txt"))
    assertEquals("D:/a+b.txt", drivePath("D:/a+b.txt"))
    for (other in listOf("C:/", "C:a.txt", "C:/a.txt:stream", "//host/share/a.txt", "\\\\host\\a.txt", "/tmp/a.txt", "https://a.b/c", "C:/a%0Ab", "C:/a?b")) {
      assertNull(drivePath(other), other)
    }
    assertNull(localRevealPath("C:/work/a.txt", windows = false))
  }
}
