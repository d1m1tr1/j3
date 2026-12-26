package j3.dev

import j3.agents.ModelChoice
import j3.threads.VisitMessage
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

  /** The screen of Claude Code in the real run of 2026-12-26, before Enter. Its program draws on a screen of its own, with no history. */
  private val claudeBefore = """
    ❯ [j3: notes] This thread has a notes file that only you and the user write:
      It is outside your working folder: writing it may need the user's approval.

      Remember the word KIWI. Answer only: ok.

    ⏺ ok
                                                          ◐ medium · /effort
    ──────────────────────── Remember the word KIWI. Answer only: ok. ─
    ❯${'\u00A0'}Remember the word PLUM too. Answer only: ok.
    ───────────────────────────────────────────────────────────────────
      [Haiku 5.5] │ visit-real git:(main)
      Context ░░░░░░░░░░ 4%
      ⏵⏵ auto mode on (shift+tab to cycle)
  """.trimIndent()

  /** The same after the answer: the lines of the hooks pushed the message off it. */
  private val claudeAfter = """
      ⎿  22 skills available
      Ran 1 shell command

    ⏺ ok

    ✻ Sautéed for 3s · done 4:19 PM

    ──────────────────────── Remember the word KIWI. Answer only: ok. ─
    ❯${'\u00A0'}
    ───────────────────────────────────────────────────────────────────
      [Haiku 5.5] │ visit-real git:(main)
      Context █░░░░░░░░░ 13%   Usage 7d: ███████░░░ 71% (resets in 16h 41m)
      ⏵⏵ auto mode on (shift+tab to cycle)
  """.trimIndent()

  @Test
  fun `the answer is a line of its own after the message`() {
    fun answered(screen: String) = visitAnswered(screen, message, before = "❯ Remember the word KIWI. Answer only: ok.\n\n⏺ ok\n\n❯ $message\n")
    assertTrue(answered("❯ $message\n\n⏺ ok\n\n❯ \n"))
    assertTrue(answered("› $message\n\n\n• Ok.\n\n› Explain\n"))
    assertTrue(answered("❯ Remember the word PLUM too.\n  Answer only: ok.\n\n⏺ ok\n❯ "))
    // The title in the frame of the box can be this message.
    assertTrue(answered("❯ $message\n\n⏺ ok\n\n──── $message ─\n❯ \n────"))
    // The end of a message that is cut into lines is no answer, nor is the answer to the one before.
    assertFalse(answered("❯ Remember the word PLUM too. Answer only:\n  ok.\n\n✻ Thinking…\n❯ "))
    assertFalse(answered("❯ Remember the word KIWI. Answer only: ok.\n\n⏺ ok\n\n❯ $message\n\n✻ Thinking…\n❯ "))
    // It stands in the box still: it was not sent.
    assertFalse(answered("⏺ ok\n\n❯ $message\n"))
  }

  @Test
  fun `the answer is seen when the message is not on the screen any more`() {
    assertTrue(visitAnswered(claudeAfter, message, claudeBefore))
    // Codex, whose box shows a suggestion.
    val codexBefore = "› Remember the word KIWI. Answer only: ok.\n\n• ok\n\n› $message\n\n  gpt-6-mini low · /x"
    assertTrue(visitAnswered("• Ran a hook\n  └ done\n\n• ok\n\n› Explain this codebase\n\n  gpt-6-mini low · /x", message, codexBefore))
    // The hooks said the same before the first answer, and more stands above it now.
    val same = "  Ran 1 shell command\n⏺ ok\n❯ $message\n"
    assertTrue(visitAnswered("  ⎿  22 skills available\n  Ran 1 shell command\n⏺ ok\n❯ \n", message, "Welcome\n$same"))
  }

  @Test
  fun `the answer of before is none, also when the message is not drawn yet or not any more`() {
    // The box was emptied, and nothing else is drawn yet.
    assertFalse(visitAnswered(claudeBefore.replace("${'\u00A0'}$message", "${'\u00A0'}"), message, claudeBefore))
    // It moved up by some lines.
    assertFalse(visitAnswered(claudeBefore.lines().drop(3).joinToString("\n").replace("${'\u00A0'}$message", "${'\u00A0'}"), message, claudeBefore))
    assertFalse(visitAnswered("⏺ ok\n❯ \n", message, claudeBefore))
    // It works, and the first answer is gone.
    assertFalse(visitAnswered(claudeAfter.replace("⏺ ok", "✻ Thinking…"), message, claudeBefore))
    // The end of a message whose first line is gone.
    assertFalse(visitAnswered("  ok.\n\n✻ Thinking…\n❯ \n", message, claudeBefore))
    // The box is not empty: it was not sent.
    assertFalse(visitAnswered(claudeAfter.replace("❯${'\u00A0'}", "❯ $message"), message, claudeBefore))
    assertFalse(visitAnswered("", message, claudeBefore))
  }

  @Test
  fun `the word that ends the program is found over or under the list of commands that it opens`() {
    assertTrue(visitTyped("⏺ ok\n❯ /exit\n────\n  /exit   Exit\n  /export Export", "/exit"))
    assertTrue(visitTyped("• ok\n› /quit\n\n› /quit   exit\n  /quiet  less", "/quit"))
    assertTrue(visitTyped("• ok\n› /quit\n\n› /quiet  less\n  /quit   exit", "/quit"))
    assertFalse(visitTyped("⏺ ok\n❯ /ex\n────\n  /exit   Exit", "/exit"))
    assertFalse(visitTyped("⏺ ok\n❯ \n────", "/exit"))
  }

  @Test
  fun `a question whose words are not on the screen any more is known by its options`() {
    assertEquals(VisitScreen.Menu(listOf("No, exit", "Yes, I trust this folder"), 0, 1), readVisitScreen("❯ No, exit\n  Yes, I trust this folder\n\nEnter to confirm"))
    assertEquals(VisitScreen.Menu(listOf("Update now (runs `x`)", "Skip"), 0, 1), readVisitScreen("› 1. Update now (runs `x`)\n  2. Skip"))
    assertEquals(VisitScreen.Menu(listOf("Yes", "Yes, and always trust this command", "No"), 0, null), readVisitScreen("❯ 1. Yes\n  2. Yes, and always trust this command\n  3. No"))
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

  @Test
  fun `a run is finished only where exactly two messages were sent`() {
    val two = listOf("claude: sending 1 from j3", "claude: sending 2 in the terminal")
    fun problem(vararg words: String, real: List<String>? = two, rehearsed: List<String>? = null, standInLeft: Boolean = false, inherited: List<String> = emptyList()) =
      visitFinishProblem(words.toList(), real, rehearsed, standInLeft, inherited)
    assertNull(problem("claude"))
    for (marks in listOf(null, emptyList(), two.take(1), two + "claude: sending 3 from j3", listOf("codex: sending 1 from j3", "codex: sending 2 in the terminal"), two.reversed())) assertNotNull(problem("claude", real = marks), "$marks")
    assertNotNull(problem("claude", standInLeft = true))
    assertTrue("CLAUDECODE" in problem("claude", inherited = listOf("CLAUDECODE")).orEmpty())
    for (wrong in listOf(emptyList(), listOf("gemini"), listOf("claude", "again"), listOf("stand-in", "stops"))) assertNotNull(problem(*wrong.toTypedArray()), "$wrong")
    // A rehearsal finishes a rehearsal, and never stands beside a real run.
    val rehearsed = two.map { it.replace("claude", "stand-in") }
    assertNull(problem("stand-in", real = null, rehearsed = rehearsed, standInLeft = true, inherited = listOf("CLAUDECODE")))
    assertNotNull(problem("stand-in", real = two, rehearsed = rehearsed, standInLeft = true))
    assertNotNull(problem("stand-in", real = null, rehearsed = rehearsed, standInLeft = false))
    assertNotNull(problem("stand-in", real = null, rehearsed = rehearsed + "stand-in: sending 3 from j3", standInLeft = true))
    for (way in listOf("stops", "leaves")) assertNull(visitRealProblem(listOf("stand-in", way), realMade = false, standInLeft = false), way)
    assertTrue("visit-real-finish" in DEV_HOME_ONLY)
    assertTrue(devLimitMs("visit-real-finish claude") >= 900_000)
  }

  @Test
  fun `the word that ended the program is no message of the stay, and is named`() {
    fun said(vararg messages: Pair<Boolean, String>) = visitSaid(messages.map { VisitMessage(it.first, it.second) }, "/exit")
    assertEquals(emptyList<VisitMessage>() to false, said())
    assertEquals(emptyList<VisitMessage>() to true, said(true to "/exit"))
    assertEquals(listOf(VisitMessage(true, message), VisitMessage(false, "ok")) to true, said(true to message, false to "ok", true to " /exit\n"))
    // Only the last one, and only of the user.
    assertEquals(2 to false, said(true to "/exit", false to "ok").let { it.first.size to it.second })
    assertEquals(1 to false, said(false to "/exit").let { it.first.size to it.second })
  }

  /** Codex 0.180.0 in the real run of 2026-12-26. */
  @Test
  fun `the question of Codex about the folder is answered with trust and continue, and no other one`() {
    val asks = """
      Folder access
      /Users/me/.j3-dev-x/visit-real-codex-1

      Trust this folder? Codex can read, edit, and run files here, subject to your permission settings. Folder settings can run code automatically, even without a
      model request. Continue only if you trust these files. Your trust decision will be saved.

      › 1. Trust and continue
        2. Back to Agent Command Center

      enter continue · esc back · ⌃c quit
    """.trimIndent()
    assertEquals(VisitScreen.Menu(listOf("Trust and continue", "Back to Agent Command Center"), 0, 0), readVisitScreen(asks))
    assertNull((readVisitScreen("Hooks need review\n› 1. Trust and continue\n  2. Back") as VisitScreen.Menu).target)
    assertNull((readVisitScreen("Do you trust this command?\n› 1. Trust and continue always\n  2. Back") as VisitScreen.Menu).target)
  }

  /** The screens of Codex 0.180.0 as docs/research/2026-12-26-terminal-round-trip recorded them. */
  @Test
  fun `the box, the answer and the end of Codex are read from its own screens`() {
    val head = "  >_ OpenAI Codex (v0.180.0)\n     GPT-6.3 Astra low\n     /x\n\n"
    val foot = "\n\n  GPT-6.3 Astra low · /x · Remember KIWI · weekly 96% left\n  ← for agents · ? for shortcuts"
    val first = head + "› Remember the word KIWI. Answer only: ok.\n\n\n• ok\n\n  Worked for 2s • 04:42\n\n"
    val box = "› Ask Codex to do anything"
    // The box is there before the conversation is: what is typed then can get lost.
    assertEquals(VisitScreen.Unknown, readVisitScreen("  >_ OpenAI Codex (v0.180.0)\n     loading\n  Resuming session…\n\n$box\n\n  ? for shortcuts"))
    assertEquals(VisitScreen.Input("Ask Codex to do anything"), readVisitScreen(first + box + foot))
    val before = "$first› $message$foot"
    assertTrue(visitTyped(before, message))
    val sent = "$first› $message\n\n\n"
    assertFalse(visitAnswered("$sent• Working (0s • esc to interrupt)\n\n$box$foot", message, before))
    assertFalse(visitAnswered(first + box + foot, message, before))
    val done = "$sent• ok\n\n  Worked for 2s • 04:43\n\n"
    assertTrue(visitAnswered(done + box + foot, message, before))
    // A low screen: the message went off it.
    assertTrue(visitAnswered("  Ran a hook\n\n• ok\n\n  Worked for 2s • 04:43\n\n$box$foot", message, before))
    // The list of commands stands over the box.
    assertTrue(visitTyped("$done› /quit  exit Codex\n\n› /quit$foot", "/quit"))
    assertFalse(visitTyped("$done› /quit  exit Codex\n\n› /qui$foot", "/quit"))
    assertFalse(visitTyped("$done$box$foot", "/quit"))
  }

  @Test
  fun `a run of Codex is finished only where exactly one message was sent`() {
    val one = listOf("codex: sending 1 from j3")
    fun problem(who: String, real: List<String>?, rehearsed: List<String>? = null, standInLeft: Boolean = false, inherited: List<String> = emptyList()) =
      visitFinishProblem(listOf(who), real, rehearsed, standInLeft, inherited)
    assertNull(problem("codex", one))
    for (marks in listOf(null, emptyList(), one + "codex: sending 2 in the terminal", one + one, listOf("claude: sending 1 from j3"))) assertNotNull(problem("codex", marks), "$marks")
    assertNotNull(problem("codex", one, inherited = listOf("CODEX_THREAD_ID")))
    assertNotNull(problem("codex", one, standInLeft = true))
    assertNotNull(problem("claude", listOf("claude: sending 1 from j3")))
    // A rehearsal is finished after the first or the second.
    assertNull(problem("stand-in", null, listOf("stand-in: sending 1 from j3"), standInLeft = true))
    assertNull(visitRealProblem(listOf("stand-in", "asks"), realMade = false, standInLeft = false))
  }
}
