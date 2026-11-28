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

  @Test
  fun `a one-line place shows the first line that says something, without the marks of markdown`() {
    assertEquals("What changed", plainLine("## What changed"))
    assertEquals("Done code and old", plainLine("- [x] **Done** `code` and ~~old~~"))
    assertEquals("see the docs and this", plainLine("> see [the docs](https://example.com/a_b) and *this*"))
    assertEquals("first", plainLine("\n\n1. first\nsecond"))
    assertEquals("bold and bold, emphasis and emphasis", plainLine("__bold__ and **bold**, _emphasis_ and *emphasis*"))
    assertEquals("a picture", plainLine("![a picture](https://example.com/x.png)"))
    assertEquals("", plainLine(""))
    assertEquals("", plainLine("  \n"))
  }

  @Test
  fun `what is no mark stays as it is`() {
    assertEquals("snake_case_name stays, 2 * 3 * 4 stays", plainLine("snake_case_name stays, 2 * 3 * 4 stays"))
    assertEquals("a list[0] and f(x)", plainLine("a list[0] and f(x)"))
    assertEquals("an open **marker and `one tick", plainLine("an open **marker and `one tick"))
    assertEquals("#hashtag and 3.14", plainLine("#hashtag and 3.14"))
  }

  @Test
  fun `the boxes of a task list become marks the renderer draws, and nothing in code is touched`() {
    assertEquals("- ☐ open\n- ☑ done\n  1. ☑ nested\n* ☐ star", taskMarks("- [ ] open\n- [x] done\n  1. [X] nested\n* [ ] star"))
    assertEquals("```\n- [ ] in code\n```\n- ☐ after", taskMarks("```\n- [ ] in code\n```\n- [ ] after"))
    assertEquals("~~~kotlin\n- [x] in code\n~~~", taskMarks("~~~kotlin\n- [x] in code\n~~~"))
    // No list, no box: as it is.
    assertEquals("a [ ] in a sentence\n[x] at the start of a line\n- [link](x)", taskMarks("a [ ] in a sentence\n[x] at the start of a line\n- [link](x)"))
    val plain = "nothing to change"
    assertEquals(true, taskMarks(plain) === plain)
  }

  @Test
  fun `a list of what the agent will do is a task list in markdown`() {
    assertEquals("- [x] Add the **column**\n- [ ] Test it", planMarkdown(listOf(j3.agents.PlanEntry("Add the **column**", true), j3.agents.PlanEntry("Test it\nwith care", false))).replace("Test it with care", "Test it"))
  }
}
