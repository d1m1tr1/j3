package j3.dev

import j3.agents.ModelChoice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What `visit-real` (#30) reads from the screen of an agent's program before it presses a key, and when it does not run. */
class VisitRealTest {
  private val message = "Remember the word PLUM too. Answer only: ok."

  @Test
  fun `the question about the folder is answered with yes, wherever yes stands`() {
    assertEquals(VisitScreen.Menu(listOf("No, exit", "Yes, I trust this folder"), 0, 1), readVisitScreen("""
      Accessing workspace:
      /Users/me/.j3-dev-x/visit-real
      Quick safety check: Is this a project you created or one you trust?

      ❯${'\u00A0'}No, exit
        Yes, I trust this folder

      Enter to confirm · Esc to cancel
    """.trimIndent()))
    assertEquals(VisitScreen.Menu(listOf("Yes, I trust this folder", "No, exit"), 1, 0), readVisitScreen("Do you trust this folder?\n\n  1. Yes, I trust this folder\n❯ 2. No, exit\n\nEnter to confirm"))
    assertEquals(VisitScreen.Menu(listOf("Yes, continue", "No, quit"), 0, 0), readVisitScreen("> You are in /x\n\n  Do you trust the contents of this directory? It can run code.\n\n› 1. Yes, continue\n  2. No, quit\n\n  Press enter to continue"))
  }

  @Test
  fun `an update is skipped, never made, and another question is left alone`() {
    assertEquals(VisitScreen.Menu(listOf("Update now (runs `npm install -g x`)", "Skip", "Skip until next version"), 0, 1),
                 readVisitScreen("  ✨ Update available! 0.180.0 -> 0.181.0\n\n› 1. Update now (runs `npm install -g x`)\n  2. Skip\n  3. Skip until next version\n\n  Press enter to continue"))
    assertEquals(VisitScreen.Menu(listOf("Yes", "Yes, and don't ask again", "No"), 0, null), readVisitScreen("Do you want to run rm x?\n❯ 1. Yes\n  2. Yes, and don't ask again\n  3. No"))
  }

  @Test
  fun `the box is the last place with the mark, also under the messages of before`() {
    assertEquals(VisitScreen.Input(""), readVisitScreen("❯ Remember the word KIWI. Answer only: ok.\n\n⏺ ok\n\n──────\n❯${'\u00A0'}\n──────\n  ? for shortcuts"))
    assertEquals(VisitScreen.Input("Explain this codebase"), readVisitScreen("› Remember the word KIWI.\n\n• ok\n\n\n› Explain this codebase\n\n  gpt-5 low · /x"))
    assertEquals(VisitScreen.Input(""), readVisitScreen("Do you trust this folder?\n❯ No, exit\n  Yes, I trust this folder\n\n╭────╮\n│ > │\n╰────╯"))
    assertEquals(VisitScreen.Unknown, readVisitScreen(""))
    assertEquals(VisitScreen.Unknown, readVisitScreen("Resuming the conversation…"))
  }

  @Test
  fun `Enter is pressed only when the whole message stands in the box`() {
    assertTrue(visitTyped("❯ hi\n⏺ ok\n\n❯ $message\n────", message))
    // The terminal is narrow.
    assertTrue(visitTyped("│ > Remember the word PLUM │\n│   too. Answer only: ok.  │\n╰───╯", message))
    assertFalse(visitTyped("❯ Remember the word PLUM too. Ans\n────", message))
    // It was sent already, and the box is empty.
    assertFalse(visitTyped("❯ $message\n\n⏺ ok\n\n❯ \n────", message))
  }

  @Test
  fun `the answer is a line of its own after the message`() {
    assertTrue(visitAnswered("❯ $message\n\n⏺ ok\n\n❯ \n", message))
    assertTrue(visitAnswered("› $message\n\n\n• Ok.\n\n› Explain\n", message))
    assertTrue(visitAnswered("❯ Remember the word PLUM too.\n  Answer only: ok.\n\n⏺ ok\n❯ ", message))
    // The end of a message that is cut into lines is no answer, nor is the answer to the one before.
    assertFalse(visitAnswered("❯ Remember the word PLUM too. Answer only:\n  ok.\n\n✻ Thinking…\n❯ ", message))
    assertFalse(visitAnswered("❯ Remember the word KIWI. Answer only: ok.\n\n⏺ ok\n\n❯ $message\n\n✻ Thinking…\n", message))
    assertFalse(visitAnswered("⏺ ok\n❯ \n", message))
  }

  @Test
  fun `a small model and the lowest effort are taken only when they are offered`() {
    fun models(vararg names: String) = names.map { ModelChoice(it.lowercase().replace(' ', '-'), it) }
    assertEquals("haiku-5.5", cheapestModel(models("Default", "Opus 5.6", "Haiku 5.5")))
    assertEquals("gpt-6-mini", cheapestModel(models("GPT-6", "GPT-6-mini")))
    assertNull(cheapestModel(models("Opus 5.6", "Gemini")))
    assertEquals("low", lowestEffort(models("High", "Low", "Medium")))
    assertEquals("minimal", lowestEffort(models("Low", "Minimal")))
    assertNull(lowestEffort(models("High")))
  }

  @Test
  fun `the line in the log has the end of the screen and no address`() {
    val said = screenForLog((1..60).joinToString("\n") { "line $it" } + "\n\nWelcome, someone@example.com\n")
    assertFalse("someone" in said || "line 10 " in said || '\n' in said, said)
    assertTrue("line 60" in said, said)
  }

  @Test
  fun `one real run for each home, and none beside what a rehearsal left`() {
    assertNull(visitRealProblem(listOf("claude"), realMade = false, standInLeft = false))
    assertNull(visitRealProblem(listOf("codex"), realMade = false, standInLeft = false))
    for (who in listOf("claude", "codex")) {
      assertNotNull(visitRealProblem(listOf(who), realMade = true, standInLeft = false))
      assertNotNull(visitRealProblem(listOf(who), realMade = false, standInLeft = true))
    }
    for (way in listOf(listOf("stand-in"), listOf("stand-in", "silent"), listOf("stand-in", "ends"))) {
      assertNull(visitRealProblem(way, realMade = false, standInLeft = true), "$way")
      assertNotNull(visitRealProblem(way, realMade = true, standInLeft = false), "$way")
    }
    for (wrong in listOf(emptyList(), listOf("gemini"), listOf("claude", "again"), listOf("stand-in", "other"))) assertNotNull(visitRealProblem(wrong, realMade = false, standInLeft = false), "$wrong")
    assertTrue("visit-real" in DEV_HOME_ONLY)
    assertNotNull(devOnlyProblem("visit-real claude", null, "/Users/me") { it })
    assertNotNull(devOnlyProblem("visit-real claude", "/Users/me/.j3", "/Users/me") { it })
    assertNull(devOnlyProblem("visit-real claude", "/Users/me/.j3-dev-visit", "/Users/me") { it })
    assertTrue(devLimitMs("visit-real claude") >= 900_000)
  }

  @Test
  fun `an app that was started from the shell of an agent makes no real run`() {
    val inherited = visitInherited(setOf("PATH", "HOME", "CLAUDECODE", "CLAUDE_CODE_SESSION_ID", "CODEX_THREAD_ID", "CLAUDE_CONFIG_DIR", "CODEX_HOME", "ANTHROPIC_API_KEY"))
    // Where the user keeps an agent's things and how they sign in is theirs, and stays.
    assertEquals(listOf("CLAUDECODE", "CLAUDE_CODE_SESSION_ID", "CODEX_THREAD_ID"), inherited)
    val why = visitRealProblem(listOf("claude"), realMade = false, standInLeft = false, inherited = inherited)
    assertTrue("CLAUDECODE" in why.orEmpty(), "$why")
    assertNotNull(visitRealProblem(listOf("codex"), realMade = false, standInLeft = false, inherited = inherited))
    // A rehearsal speaks to nobody.
    assertNull(visitRealProblem(listOf("stand-in"), realMade = false, standInLeft = false, inherited = inherited))
  }
}
