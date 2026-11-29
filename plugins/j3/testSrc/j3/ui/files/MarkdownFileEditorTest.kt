package j3.ui.files

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkdownFileEditorTest {
  @Test
  fun `a Markdown file is told by its ending`() {
    for (name in listOf("notes.md", "README.MD", "a.markdown", "x.y.Markdown")) assertTrue(isMarkdown(name), name)
    for (name in listOf("notes.txt", "md", "markdown", "notes.md.bak", "a.mdx", "")) assertFalse(isMarkdown(name), name)
  }

  @Test
  fun `a tab opens in Source and preview unless another layout was chosen`() {
    assertEquals(PreviewLayout.BOTH, previewLayout(null))
    assertEquals(PreviewLayout.BOTH, previewLayout("something else"))
    assertEquals(PreviewLayout.BOTH, previewLayout("BOTH"))
    assertEquals(PreviewLayout.SOURCE, previewLayout("SOURCE"))
    assertEquals(PreviewLayout.PREVIEW, previewLayout("PREVIEW"))
    assertEquals(listOf("Source", "Source and preview", "Preview"), PreviewLayout.entries.map { it.label })
  }

  @Test
  fun `the headings of a page are the board's`() {
    assertEquals(20f, pageHeading(1).size)
    assertEquals(15f, pageHeading(2).size)
    assertTrue((1..6).all { pageHeading(it).bold && !pageHeading(it).rule })
    // No heading is smaller than the text.
    assertTrue((3..6).all { pageHeading(it).size in 13f..15f })
  }

  @Test
  fun `a long file is previewed from its start, up to the end of a line, and says so`() {
    assertEquals("short" to false, previewText("short", 100))
    val long = "line one\nline two\nline three\n"
    assertEquals("line one\nline two\n" to true, previewText(long, 20))
    // A first line longer than the room is cut where the room ends.
    assertEquals("aaaa" to true, previewText("aaaaaaaa", 4))
    assertEquals(long to false, previewText(long, long.length))
    assertTrue(PREVIEW_MAX_CHARS >= 100_000)
  }
}
