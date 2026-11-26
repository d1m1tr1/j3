package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class InlineTextTest {
  @Test
  fun `bold and code are split out of plain text`() {
    assertEquals(
      listOf(InlineSpan("Done. ", InlineStyle.PLAIN), InlineSpan("hello.txt", InlineStyle.BOLD), InlineSpan(" now says ", InlineStyle.PLAIN),
             InlineSpan("hello", InlineStyle.CODE), InlineSpan(".", InlineStyle.PLAIN)),
      inlineSpans("Done. **hello.txt** now says `hello`."),
    )
  }

  @Test
  fun `an unclosed marker stays as typed`() {
    assertEquals(listOf(InlineSpan("a **b and `c", InlineStyle.PLAIN)), inlineSpans("a **b and `c"))
  }

  @Test
  fun `markers inside code are left alone`() {
    assertEquals(listOf(InlineSpan("x **y**", InlineStyle.CODE)), inlineSpans("`x **y**`"))
  }

  @Test
  fun `empty text gives no spans`() {
    assertEquals(emptyList<InlineSpan>(), inlineSpans(""))
  }
}
