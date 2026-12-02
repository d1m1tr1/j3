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
    assertEquals("- [x] Add the **column**\n- [ ] Test it\n  with care", planMarkdown(listOf(j3.agents.PlanEntry("Add the **column**", true), j3.agents.PlanEntry("Test it\nwith care", false))))
  }

  @Test
  fun `what stands in code is shown as it is in a one-line place`() {
    assertEquals("**literal** and bold", plainLine("`**literal**` and **bold**"))
    assertEquals("[name](url) is how a link is written, see docs", plainLine("`[name](url)` is how a link is written, see [docs](https://example.com)"))
    assertEquals("a ` b", plainLine("``a ` b``"))
    assertEquals("_x_ is emphasis", plainLine("`_x_` is *emphasis*"))
  }

  @Test
  fun `a fence ends only at a line of its own kind that is as long, and code that is set in is not touched`() {
    val longer = "````\n- [ ] a\n```\n- [x] still code\n````\n- [ ] after"
    assertEquals("````\n- [ ] a\n```\n- [x] still code\n````\n- ☐ after", taskMarks(longer))
    // Another kind of fence, or a fence with words after it, does not end it.
    assertEquals("```\n~~~\n- [ ] code\n``` not the end\n- [x] code\n```\n- ☑ list", taskMarks("```\n~~~\n- [ ] code\n``` not the end\n- [x] code\n```\n- [x] list"))
    // Four spaces in, after a paragraph: code. Four spaces in, under a list item: an item of the list.
    assertEquals("text\n\n    - [ ] code", taskMarks("text\n\n    - [ ] code"))
    assertEquals("- ☐ top\n    - ☑ under it\n\n    - ☐ still under it", taskMarks("- [ ] top\n    - [x] under it\n\n    - [ ] still under it"))
    assertEquals("- ☐ top\n\nparagraph\n\n    - [x] code again", taskMarks("- [ ] top\n\nparagraph\n\n    - [x] code again"))
  }

  @Test
  fun `an entry of the agent's list keeps its lines under its box`() {
    val entry = j3.agents.PlanEntry("Add the column\n\n- with an index\n\n```sql\nALTER TABLE x;\n```", false)
    assertEquals("- [ ] Add the column\n\n  - with an index\n\n  ```sql\n  ALTER TABLE x;\n  ```\n- [x] Test it", planMarkdown(listOf(entry, j3.agents.PlanEntry("  Test it  \n", true))))
    assertEquals("- [ ] (nothing)", planMarkdown(listOf(j3.agents.PlanEntry(" \n ", false))))
  }

  @Test
  fun `a run of ticks is one sign, and a long run with nothing to close it costs little and changes nothing`() {
    assertEquals("a `` b", plainLine("a `` b"))
    assertEquals("code and ``` open", plainLine("`code` and ``` open"))
    assertEquals("x", plainLine("```x```"))
    val hostile = "`".repeat(2_000) + "a".repeat(1_900)
    val started = System.nanoTime()
    assertEquals(hostile, plainLine(hostile))
    assertEquals(true, (System.nanoTime() - started) / 1_000_000 < 2_000)
  }

  @Test
  fun `a rule in a line is a chip, the words around it are plain, and the spaces beside it are wider`() {
    val text = chipped("Refused by this project's rule `git stash*` (j3.json). The agent was told no.")
    assertEquals("Refused by this project's rule git stash* (j3.json). The agent was told no.", text.text)
    assertEquals(listOf("git stash*"), chipRanges(text).map { text.text.substring(it) })
    // The space before the chip and the one after it make room for its frame.
    val wide = text.spanStyles.filter { it.item.letterSpacing == CHIP_ROOM }.map { text.text.substring(it.start, it.end) }
    assertEquals(listOf(" ", " "), wide)
    assertEquals(emptyList<IntRange>(), chipRanges(chipped("no rule here")))
  }
}
