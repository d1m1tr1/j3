package j3.ui.chat

import j3.ui.chat.MarkdownSegment.Code
import j3.ui.chat.MarkdownSegment.Prose
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MarkdownSegmentsTest {
  @Test
  fun `text without a fence is one piece of prose`() {
    assertEquals(listOf(Prose("Hello **there**\n\n- one\n- two")), markdownSegments("Hello **there**\n\n- one\n- two"))
    assertEquals(emptyList<MarkdownSegment>(), markdownSegments(""))
    assertEquals(emptyList<MarkdownSegment>(), markdownSegments("  \n\n"))
  }

  @Test
  fun `a fenced block between prose gives three pieces`() {
    val text = "Before\n\n```kotlin\nval x = 1\n```\n\nAfter"
    assertEquals(listOf(Prose("Before"), Code("kotlin", "val x = 1", closed = true), Prose("After")), markdownSegments(text))
  }

  @Test
  fun `the language is the first word after the fence, and may be missing`() {
    assertEquals(Code("kotlin", "x", true), markdownSegments("```kotlin title=\"a.kt\"\nx\n```").single())
    assertEquals(Code("", "x", true), markdownSegments("```\nx\n```").single())
    assertEquals(Code("sh", "x", true), markdownSegments("```  sh  \nx\n```").single())
  }

  @Test
  fun `a fence still open at the end is code to the end`() {
    // What a message looks like while it is still arriving.
    assertEquals(listOf(Prose("Run this:"), Code("sh", "npm ci\nnpm te", closed = false)), markdownSegments("Run this:\n```sh\nnpm ci\nnpm te"))
    assertEquals(listOf(Code("", "", closed = false)), markdownSegments("```"))
  }

  @Test
  fun `a fence closes only on the same character and at least the same length`() {
    assertEquals(Code("", "a\n~~~\n``\nb", true), markdownSegments("```\na\n~~~\n``\nb\n```").single())
    assertEquals(Code("md", "```\ninner\n```", true), markdownSegments("````md\n```\ninner\n```\n````").single())
    assertEquals(Code("", "a", true), markdownSegments("```\na\n`````").single())
    // A closing fence carries nothing after it.
    assertEquals(Code("", "a\n``` not the end\nb", true), markdownSegments("```\na\n``` not the end\nb\n```").single())
  }

  @Test
  fun `tildes fence too`() {
    assertEquals(Code("py", "print(1)", true), markdownSegments("~~~py\nprint(1)\n~~~").single())
  }

  @Test
  fun `backticks inside a line do not open a fence`() {
    val text = "Use ```inline``` or `x` here"
    assertEquals(listOf(Prose(text)), markdownSegments(text))
  }

  @Test
  fun `a fence may be indented by up to three spaces, four make it prose`() {
    assertEquals(Code("js", "a", true), markdownSegments("   ```js\na\n   ```").single())
    val indented = "    ```js\n    a\n    ```"
    assertEquals(listOf(Prose(indented)), markdownSegments(indented))
  }

  @Test
  fun `code keeps its blank lines and indentation exactly`() {
    assertEquals(Code("", "  a\n\n\tb\n", true), markdownSegments("```\n  a\n\n\tb\n\n```").single())
  }

  @Test
  fun `two blocks in a row, and blank prose between them is dropped`() {
    assertEquals(listOf(Code("a", "1", true), Code("b", "2", true)), markdownSegments("```a\n1\n```\n\n```b\n2\n```"))
  }

  @Test
  fun `windows line ends are understood`() {
    assertEquals(listOf(Prose("Before"), Code("kotlin", "val x = 1", true), Prose("After")), markdownSegments("Before\r\n```kotlin\r\nval x = 1\r\n```\r\nAfter"))
  }

  @Test
  fun `a very long message is split without trouble`() {
    val text = "word ".repeat(40_000) + "\n```\n" + "line\n".repeat(20_000) + "```\nend"
    val segments = markdownSegments(text)
    assertEquals(3, segments.size)
    assertEquals(Prose("end"), segments.last())
  }
}
