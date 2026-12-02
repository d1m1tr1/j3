package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Text the platform's parser cannot take is shown as plain text with one line under it; the error is logged once, by its class only. */
class MarkdownFallbackTest {
  @Test
  fun `text nested deeper than the parser can go is unreadable Markdown, not a lost message`() {
    val text = "![a".repeat(20_000) + "x" + "](u)".repeat(20_000)
    val logged = ArrayList<String>()
    var read: List<MarkdownPart>? = null
    // A thread with a stack of its own, small enough that the platform's parser runs out of it on this text.
    val thread = Thread(null, { read = readMarkdown(text, chatMarkdownProcessor(), log = { logged += it }) }, "deep", 512L * 1024)
    thread.start()
    thread.join(30_000)
    assertEquals(listOf(MarkdownPart.Unreadable("StackOverflowError")), read)
    assertEquals(listOf("StackOverflowError"), logged)
    assertEquals("This text could not be shown as Markdown.", UNREADABLE_MARKDOWN)
  }

  @Test
  fun `any other failure of the parser is the same, logged by its class alone, and a text that reads is read`() {
    val logged = ArrayList<String>()
    assertEquals(listOf(MarkdownPart.Unreadable("IllegalStateException")), readMarkdown("x", log = { logged += it }) { throw IllegalStateException("secret words of the message") })
    assertEquals(listOf(MarkdownPart.Unreadable("AssertionError")), readMarkdown("x", log = { logged += it }) { throw AssertionError("more") })
    assertEquals(listOf("IllegalStateException", "AssertionError"), logged)
    assertTrue(logged.none { "secret" in it })
    val fine = readMarkdown("**ok**", chatMarkdownProcessor(), log = { logged += it })
    assertTrue(fine.single() is MarkdownPart.Blocks)
    assertEquals(2, logged.size)
  }

  @Test
  fun `a cancelled read is not a failure`() {
    org.junit.jupiter.api.assertThrows<kotlinx.coroutines.CancellationException> {
      readMarkdown("x", log = { error("not to be logged") }) { throw kotlinx.coroutines.CancellationException() }
    }
  }

  @Test
  fun `Codex - text that reads but nests deeper than the renderer may go is unreadable too, and ordinary nesting is read`() {
    val logged = ArrayList<String>()
    assertEquals(listOf(MarkdownPart.Unreadable("TooDeep")), readMarkdown("> ".repeat(MARKDOWN_DEPTH_MAX + 5) + "x", chatMarkdownProcessor(), log = { logged += it }))
    assertTrue(readMarkdown("> > - a\n>   - b", chatMarkdownProcessor(), log = { logged += it }).single() is MarkdownPart.Blocks)
  }

  @Test
  fun `Codex - an error of the machine itself is not hidden, but a stack too small is the fallback`() {
    org.junit.jupiter.api.assertThrows<OutOfMemoryError> { readMarkdown("x", log = {}) { throw OutOfMemoryError() } }
    assertEquals(listOf(MarkdownPart.Unreadable("StackOverflowError")), readMarkdown("x", log = {}) { throw StackOverflowError() })
  }

  @Test
  fun `Codex - each kind of failure is logged once in a run, however many texts fail`() {
    val written = ArrayList<String>()
    val once = LoggedOnce { written += it }
    once.log("StackOverflowError"); once.log("StackOverflowError"); once.log("IllegalStateException")
    assertEquals(listOf("StackOverflowError", "IllegalStateException"), written)
  }

  @Test
  fun `Codex on 448f2091fd - marks nested deep inside a table's cell are too deep too`() {
    // Each mark opened before a word and closed after one: `*a _a x_ b* …` nests one in the other.
    val marks = (1..MARKDOWN_DEPTH_MAX + 6).map { if (it % 2 == 0) "*" else "_" }
    val cell = marks.joinToString("") { "${it}a " } + "x" + marks.reversed().joinToString(" b")
    val text = "| a |\n|---|\n| $cell |"
    assertEquals(listOf(MarkdownPart.Unreadable("TooDeep")), readMarkdown(text, chatMarkdownProcessor(), log = {}))
    assertTrue(readMarkdown("| a |\n|---|\n| **b** |", chatMarkdownProcessor(), log = {}).single() is MarkdownPart.Blocks)
  }

  @Test
  fun `follow-up 3 - a part of the platform's table that cannot be read counts as too deep`() {
    val table = readMarkdown("| a |\n|---|\n| b |", chatMarkdownProcessor(), log = {})
    assertEquals(false, nestsDeeper(table))
    assertEquals(true, nestsDeeper(table, read = { _, _ -> throw IllegalAccessException("closed") }))
  }
}
