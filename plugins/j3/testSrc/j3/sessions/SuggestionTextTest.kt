package j3.sessions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What a text from outside must be to stand in the box as a suggestion (spec of #91, "The checks"). */
class SuggestionTextTest {
  private fun own(raw: String, user: String? = "Round the totals") = suggestionText(raw, user, handoffMask(emptyList()))
  private fun asked(raw: String, user: String? = "Round the totals") = suggestionText(raw, user, handoffMask(emptyList()), asked = true)

  @Test
  fun `blanks and line ends become one space, but the answer of a request is one line`() {
    assertEquals("Run the tests for the totals", own("  Run  the\ttests\n for the totals \n"))
    assertEquals("Run the tests", asked("  Run  the tests\n"))
    for (end in listOf("\n", "\r\n", " ", "\u0085")) assertEquals(null, asked("Run the tests${end}and commit"))
  }

  @Test
  fun `it has 1 to 120 characters and a letter or a digit in it`() {
    assertEquals("x".repeat(120), own("x".repeat(120)))
    assertEquals(null, own("x".repeat(121)))
    for (empty in listOf("", " \n ", "...", "—", "👍")) assertEquals(null, own(empty), empty)
    assertEquals("7", own("7"))
    assertEquals("Führe die Tests für „Summe“ aus", own("Führe die Tests für „Summe“ aus"))
    assertEquals("テストを実行して", own("テストを実行して"))
  }

  @Test
  fun `a hidden character and one that turns the writing drop it`() {
    for (hidden in listOf("​", "‮", "⁦", "­", "\u0007", "\uD83D")) assertEquals(null, own("Run ${hidden}the tests"))
  }

  @Test
  fun `it cannot be a command or a file, and it holds no secret`() {
    for (start in listOf("/clear", "!rm -rf build", "\$review", "@App.kt fix it", " /clear")) assertEquals(null, own(start), start)
    assertEquals("Look at src/App.kt", own("Look at src/App.kt"))
    assertEquals(null, own("Use ghp_abcdefghijklmnopqrstuvwxyz0123456789 for it"))
    assertEquals(null, suggestionText("Use 0f3a9c7e5b1d4826a0c4 here", null, handoffMask(listOf("0f3a9c7e5b1d4826a0c4"))))
  }

  @Test
  fun `it is not what the user said last`() {
    for (again in listOf("Round the totals", "round  the totals.", "ROUND THE TOTALS!")) assertEquals(null, own(again), again)
    assertEquals("Round the totals per order", own("Round the totals per order"))
    assertEquals("Round the totals", own("Round the totals", user = null))
  }

  @Test
  fun `the answer of a request says it as the user would, with nothing around it`() {
    for (bad in listOf("NONE", "none.", "Suggestion: run the tests", "Next message: run the tests", "\"Run the tests\"", "“Run the tests”", "`npm test`",
                       "I'll run the tests", "I’ll run the tests", "Let me run the tests", "Here is a message", "Sure, run them")) assertEquals(null, asked(bad), bad)
    for (good in listOf("Run the tests", "I want the view by week", "Yes, add the view by week too", "Commit it as \"Round once\"", "Letter spacing looks off")) assertEquals(good, asked(good))
    // The agent's own is judged by the agent.
    assertEquals("Let me see the diff", own("Let me see the diff"))
  }
}
