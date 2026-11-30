package j3.ui.files

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkdownSourceTest {
  private fun marked(text: String, max: Int = PREVIEW_MAX_CHARS) = markdownSourceSpans(text, max).map { "${it.kind}:" + text.substring(it.start, it.end) }

  @Test
  fun `a heading line is one span, with the code inside it`() {
    assertEquals(listOf("HEADING:# What `acp` offers", "HEADING:## Prompt content"), marked("# What `acp` offers\n\ntext\n## Prompt content\n"))
    assertEquals(listOf("HEADING:   ###### six"), marked("   ###### six"))
    // Seven marks, a mark without a space, and four spaces before it are no heading.
    assertEquals(emptyList<String>(), marked("####### seven\n#tag\n    # indented\n"))
    assertEquals(listOf("HEADING:#"), marked("#\nplain"))
  }

  @Test
  fun `inline code is a span with its marks`() {
    assertEquals(listOf("CODE:`acp-jvm`", "CODE:`acp-model-jvm`"), marked("Read (`acp-jvm`, `acp-model-jvm`)."))
    assertEquals(listOf("CODE:`Text`"), marked("| `Text` | always |"))
    assertEquals(listOf("CODE:``a ` b``"), marked("x ``a ` b`` y"))
    // A mark that nothing closes on its line colours nothing.
    assertEquals(emptyList<String>(), marked("one ` mark\nand `` two ` marks"))
  }

  @Test
  fun `a fenced block is code from its first line to its last, and nothing in it is a heading`() {
    val text = "before\n```kotlin\n# not a heading\nval a = `b`\n```\n# after\n"
    assertEquals(listOf("CODE:```kotlin\n# not a heading\nval a = `b`\n```", "HEADING:# after"), marked(text))
    assertEquals(listOf("CODE:~~~\n```\n~~~~"), marked("~~~\n```\n~~~~\n"))
    // A fence that nothing closes runs to the end of the text.
    assertEquals(listOf("CODE:```\n# open"), marked("```\n# open"))
  }

  @Test
  fun `spans are in order, do not overlap, and stop at the limit`() {
    val text = "# a\n`b` and `c`\n```\nd\n```\n## e `f`\n"
    val spans = markdownSourceSpans(text)
    assertTrue(spans.zipWithNext().all { (a, b) -> a.end <= b.start })
    assertTrue(spans.all { it.start < it.end && it.end <= text.length })
    assertEquals(listOf("HEADING:# a", "CODE:`b`"), marked(text, max = 9))
    assertEquals(emptyList<String>(), marked("", 10))
  }

  @Test
  fun `carriage returns do not end up in a span`() {
    assertEquals(listOf("HEADING:# a", "CODE:`b`"), marked("# a\r\n`b`\r\n"))
  }

  @Test
  fun `colours are put on the text they were worked out for and no other`() {
    assertTrue(coloursFit(stampThen = 4, stampNow = 4, disposed = false))
    assertTrue(!coloursFit(stampThen = 4, stampNow = 5, disposed = false))
    assertTrue(!coloursFit(stampThen = 4, stampNow = 4, disposed = true))
  }

  @Test
  fun `one long line of code marks stops at the cap, not after it`() {
    val text = "`x` ".repeat(40_000)
    val spans = markdownSourceSpans(text)
    assertEquals(SOURCE_MAX_SPANS, spans.size)
    assertTrue(inlineCodeCount(text, 0, text.length, cap = 10) == 10)
  }
}
