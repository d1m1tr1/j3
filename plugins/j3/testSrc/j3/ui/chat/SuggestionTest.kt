package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SuggestionTest {
  private val ended = SuggestionInput(turnEnded = true, waits = false)

  // --- where a suggestion comes from: one test for each rule ----------------------------------------------------------

  @Test
  fun `nothing is suggested while a turn runs, before the first turn, or while something waits for an answer`() {
    val all = ended.copy(planWaits = true, testsFailed = true, stopped = true, uncommitted = true)
    assertTrue(suggestionsFor(all).isNotEmpty())
    assertEquals(emptyList<String>(), suggestionsFor(all.copy(turnEnded = false)))
    assertEquals(emptyList<String>(), suggestionsFor(all.copy(waits = true)))
    assertEquals(emptyList<String>(), suggestionsFor(ended))
  }

  @Test
  fun `a plan that waits and was not approved suggests going ahead with it`() {
    assertEquals(listOf("Go ahead with the plan"), suggestionsFor(ended.copy(planWaits = true)))
  }

  @Test
  fun `a test command that failed last suggests fixing the tests`() {
    assertEquals(listOf("Fix the failing tests"), suggestionsFor(ended.copy(testsFailed = true)))
  }

  @Test
  fun `a turn the user stopped suggests going on`() {
    assertEquals(listOf("Continue"), suggestionsFor(ended.copy(stopped = true)))
  }

  @Test
  fun `a turn that ended with an error suggests trying again`() {
    assertEquals(listOf("Try again"), suggestionsFor(ended.copy(failed = true)))
  }

  @Test
  fun `changes that nothing committed suggest committing them`() {
    assertEquals(listOf("Commit these changes"), suggestionsFor(ended.copy(uncommitted = true)))
  }

  @Test
  fun `a last message that ends with a question suggests nothing - the answer is the user's`() {
    val asks = ended.copy(planWaits = true, uncommitted = true)
    assertEquals(emptyList<String>(), suggestionsFor(asks.copy(lastMessage = "Done.\n\nShould I also update the README?")))
    assertEquals(emptyList<String>(), suggestionsFor(asks.copy(lastMessage = "Which one do you want?  \n")))
    assertEquals(emptyList<String>(), suggestionsFor(asks.copy(lastMessage = "Shall I go on? **")))
    // A question earlier in the message is not what it ends with.
    assertEquals(2, suggestionsFor(asks.copy(lastMessage = "Why did it fail? The path was wrong. Fixed.")).size)
    assertEquals(2, suggestionsFor(asks.copy(lastMessage = null)).size)
  }

  private fun reply(outcome: j3.threads.TurnOutcome = j3.threads.TurnOutcome.DONE, reason: String? = "end_turn", plans: Boolean = false) =
    j3.sessions.EndedReply(1, "claude", outcome, reason, plans = plans)

  @Test
  fun `the rules come in their order, without doubles, three at most`() {
    val every = ended.copy(planWaits = true, testsFailed = true, stopped = true, failed = true, uncommitted = true)
    assertEquals(listOf("Go ahead with the plan", "Fix the failing tests", "Continue"), suggestionsFor(every))
    assertEquals(listOf("Fix the failing tests", "Try again", "Commit these changes"), suggestionsFor(every.copy(planWaits = false, stopped = false)))
  }

  @Test
  fun `the agent's own come first, then the fixed ones that the reply allows, and none of those while something can still come`() {
    val state = ended.copy(testsFailed = true, uncommitted = true)
    fun after(reply: j3.sessions.EndedReply, texts: List<String> = emptyList(), waits: Boolean = false, over: Boolean = false, of: SuggestionInput = state) =
      suggestionsAfter(j3.sessions.ReplyOffers(reply, texts, waits, over), of)
    assertEquals(listOf("Run it", "Fix the failing tests", "Commit these changes"), after(reply(), listOf("Run it")))
    // The agent's, when it says what a rule says, is there once, in its own place.
    assertEquals(listOf("commit these changes", "Fix the failing tests"), after(reply(), listOf("commit these changes")))
    assertEquals(listOf("a", "b", "c"), after(reply(), listOf("a", "b", "c")))
    assertEquals(emptyList<String>(), after(reply(), waits = true))
    assertEquals(listOf("Run it"), after(reply(), listOf("Run it"), waits = true))
    assertEquals(emptyList<String>(), after(reply(), listOf("Run it"), over = true))
    assertEquals(emptyList<String>(), after(reply(reason = "refusal")))
    assertEquals(listOf("Go ahead with the plan"), after(reply(plans = true), of = state.copy(planWaits = true)))
    assertEquals(emptyList<String>(), after(reply(), listOf("Run it"), of = state.copy(waits = true)))
    assertEquals(emptyList<String>(), after(reply(), listOf("Run it"), of = state.copy(turnEnded = false)))
    // A question in the reply is answered by the agent's own, and by no fixed sentence.
    assertEquals(listOf("Yes, add it"), after(reply(), listOf("Yes, add it"), of = state.copy(lastMessage = "Should I also add a view by week?")))
  }

  @Test
  fun `a long suggestion is drawn cut at 120 characters and said whole by the tooltip`() {
    val long = "Run the tests " + "and then some more ".repeat(10)
    val drawn = suggestionDrawn(long.trim())
    assertEquals(120, drawn.length)
    assertTrue(drawn.endsWith("…"))
    assertEquals("Continue", suggestionDrawn("Continue"))
    assertEquals("x".repeat(120), suggestionDrawn("x".repeat(120)))
    assertEquals("Suggestion: Continue. Tab to take it.", suggestionSpoken("Continue"))
  }

  @Test
  fun `a test command is told by its words`() {
    for (command in listOf("npm test", "npm run test:unit", "./gradlew test", "go test ./...", "cargo test", "pytest -q", "bazel test //x:y", "vendor/bin/phpunit", "yarn jest", "npx vitest run", "make test", "./bazel.cmd test //plugins/j3:j3-tests_test")) {
      assertTrue(isTestCommand(command), command)
    }
    for (command in listOf("npm install", "git status", "cat latest.txt", "echo contest", "ls tests", "")) assertFalse(isTestCommand(command), command)
    // Words about tests are no command that runs them: only a line that begins with a program that runs tests is one.
    for (title in listOf("Read test configuration", "Run the test suite", "Verify changes", "test", "Edit src/test/Foo.kt", "grep -r test src", "npm install test", "yarn add jest", "go build ./test", "make install")) assertFalse(isTestCommand(title), title)
    assertTrue(isTestCommand("./gradlew :app:test"))
    // As an agent may write its command: in the marks of code, behind a change of folder, with a variable set.
    for (command in listOf("`npm test`", "cd app && npm test", "CI=1 pnpm test", "python -m pytest -q", "php artisan test", "bundle exec rspec")) assertTrue(isTestCommand(command), command)
  }

  // --- in the box: Tab takes, and goes round -------------------------------------------------------------------------

  private val three = Suggesting(listOf("Go ahead with the plan", "Fix the failing tests", "Continue"))

  @Test
  fun `the mark says Tab, with the place among several`() {
    assertEquals("Tab · 1 of 3", three.mark(""))
    assertEquals("Tab", Suggesting(listOf("Continue")).mark(""))
    assertNull(Suggesting(emptyList()).mark(""))
    assertEquals("Go ahead with the plan", three.offered(""))
    assertNull(Suggesting(emptyList()).offered(""))
    // With something typed there is no suggestion to draw.
    assertNull(three.offered("x"))
    assertNull(three.mark("x"))
  }

  @Test
  fun `Tab at an empty prompt takes the first as ordinary text, and Tab, Tab, Tab goes round while the text is untouched`() {
    val (one, first) = three.tab("")
    assertEquals("Go ahead with the plan", first)
    assertEquals("Tab · next, 2 of 3", one.mark(first!!))
    assertNull(one.offered(first))
    val (two, second) = one.tab(first)
    assertEquals("Fix the failing tests", second)
    assertEquals("Tab · next, 3 of 3", two.mark(second!!))
    val (last, third) = two.tab(second)
    assertEquals("Continue", third)
    assertEquals("Tab · next, 1 of 3", last.mark(third!!))
    val (again, round) = last.tab(third)
    assertEquals("Go ahead with the plan", round)
    assertEquals("Tab · next, 2 of 3", again.mark(round!!))
  }

  @Test
  fun `an edit between two Tabs stops the swap - Tab is the ordinary Tab again and the mark goes`() {
    val (one, first) = three.tab("")
    val edited = one.edited(first!! + "!")
    assertNull(edited.mark(first + "!"))
    assertEquals(edited to null, edited.tab(first + "!"))
    // Also when the text is made the same again: the take was touched.
    assertEquals(edited to null, edited.tab(first))
    assertNull(edited.mark(first))
    // And with the prompt emptied again nothing comes back before the next turn ends.
    assertNull(edited.offered(""))
    assertEquals(edited to null, edited.tab(""))
  }

  @Test
  fun `one suggestion is taken once - there is nothing to swap it for`() {
    val (one, first) = Suggesting(listOf("Continue")).tab("")
    assertEquals("Continue", first)
    assertNull(one.mark("Continue"))
    assertEquals(one to null, one.tab("Continue"))
  }

  @Test
  fun `Tab is not taken with something typed, with a menu open, or with nothing to suggest`() {
    assertEquals(three to null, three.tab("x"))
    assertEquals(three to null, three.tab("", menu = true))
    val (one, first) = three.tab("")
    assertEquals(one to null, one.tab(first!!, menu = true))
    val none = Suggesting(emptyList())
    assertEquals(none to null, none.tab(""))
  }

  @Test
  fun `typing, a paste or an attachment removes the suggestion for this turn`() {
    val typed = three.edited("R")
    assertNull(typed.offered(""))
    assertNull(typed.mark(""))
    assertEquals(typed to null, typed.tab(""))
    val attached = three.attached()
    assertNull(attached.offered(""))
    assertEquals(attached to null, attached.tab(""))
    // The text of a take arriving in the box is no edit.
    val (one, first) = three.tab("")
    assertEquals(one, one.edited(first!!))
    // Nothing changed, nothing ends: the box says its text again when the view is drawn anew.
    assertEquals(three, three.edited(""))
  }

  @Test
  fun `Esc removes the suggestion, and after a take empties the prompt and ends the suggestions for this turn`() {
    val (gone, took) = three.escape("")
    assertTrue(took.taken)
    assertFalse(took.clears)
    assertNull(gone.offered(""))
    val (one, first) = three.tab("")
    val (ended, after) = one.escape(first!!)
    assertTrue(after.taken && after.clears)
    assertNull(ended.offered(""))
    assertEquals(ended to null, ended.tab(""))
    // Esc is not taken where there is nothing of a suggestion: with text of the user's, after an edit, with none.
    assertEquals(three to EscapeDid(taken = false, clears = false), three.escape("x"))
    val edited = one.edited("mine")
    assertEquals(edited to EscapeDid(taken = false, clears = false), edited.escape("mine"))
    assertEquals(false, Suggesting(emptyList()).escape("").second.taken)
  }

  @Test
  fun `the right arrow takes at an empty prompt, as Tab does, and is the arrow everywhere else`() {
    val (one, first) = three.right("")
    assertEquals("Go ahead with the plan", first)
    // After the take the arrow moves the caret: it does not swap.
    assertEquals(one to null, one.right(first!!))
    assertEquals(three to null, three.right("x"))
    assertEquals(three to null, three.right("", menu = true))
  }

  @Test
  fun `suggestions that are read a moment later take the place of the offered ones, and never bring back what went`() {
    val one = Suggesting(listOf("Go ahead with the plan"))
    assertEquals(Suggesting(listOf("Go ahead with the plan", "Commit these changes")), one.withAll(listOf("Go ahead with the plan", "Commit these changes")))
    val (took, _) = one.tab("")
    assertEquals(took, took.withAll(listOf("Go ahead with the plan", "Commit these changes")))
    val gone = one.escape("").first
    assertEquals(gone, gone.withAll(listOf("Commit these changes")))
    assertNull(gone.withAll(listOf("Commit these changes")).offered(""))
  }

  @Test
  fun `suggestions that are withdrawn after a take end the round, and the take stays`() {
    val (took, text) = three.tab("")
    val after = took.withAll(emptyList())
    assertNull(after.mark(text!!))
    assertEquals(after to null, after.tab(text))
    assertEquals(true, after.stands(text))
    // Before a take nothing is left to offer.
    assertNull(three.withAll(emptyList()).offered(""))
  }

  @Test
  fun `a take that the user wrote in is theirs, also when it reads the same again`() {
    val (took, text) = three.tab("")
    assertEquals(true, took.stands(text!!))
    assertEquals(false, took.stands("$text."))
    assertEquals(false, took.written().stands(text))
    assertEquals(false, three.stands(three.all.first()), "typed, and not taken")
  }

  @Test
  fun `what is offered keeps its place when another one comes, and one that is withdrawn makes room`() {
    val one = Suggesting(listOf("Commit these changes"))
    val two = one.withAll(listOf("Run the tests", "Commit these changes"))
    assertEquals(listOf("Commit these changes", "Run the tests"), two.all)
    assertEquals(listOf("Commit these changes", "Run the tests", "a"), two.withAll(listOf("a", "Run the tests", "b", "Commit these changes")).all)
    assertEquals(listOf("Run the tests"), two.withAll(listOf("Run the tests")).all)
  }

  @Test
  fun `every colour of a suggestion is readable on the box, in both themes`() {
    for (dark in listOf(true, false)) {
      val inks = suggestionInks(dark)
      assertEquals(listOf(j3.ui.kit.KitColor.SurfaceFrame.of(dark)), inks.map { it.ground }.distinct())
      assertEquals(j3.ui.kit.KitColor.InkMuted.of(dark), inks.first().text)
      for (ink in inks) assertTrue(ink.readable, ink.line())
    }
    assertEquals("Tab takes the suggestion. Esc removes it.", suggestionMarkTip(taken = false))
    assertEquals("Tab again swaps this text for the next suggestion, until you edit it", suggestionMarkTip(taken = true))
  }

  // --- from the thread ------------------------------------------------------------------------------------------------

  private fun thread(outcome: j3.threads.TurnOutcome? = j3.threads.TurnOutcome.DONE, mode: j3.permissions.PermissionMode = j3.permissions.PermissionMode.SUPERVISED) =
    j3.threads.J3Thread(id = "t", title = "T", projectPath = "/repo", agentId = "replay", modelId = null, state = j3.threads.ThreadState.IDLE, sessionId = "s", createdAt = 0, updatedAt = 0)
      .copy(outcome = outcome, permissionMode = mode, finishedAt = 5)

  private val user = j3.threads.TranscriptItem.UserMessage("u1", "go")
  private fun said(text: String) = j3.threads.TranscriptItem.AgentMessage("a1", text)
  private fun ran(command: String, status: j3.agents.ToolStatus, key: String = "c1") = j3.threads.TranscriptItem.ToolCall(key, command, "execute", status)
  private fun review(chosen: String?, resolved: Boolean) = listOf(
    j3.threads.TranscriptItem.ToolCall("tool-1", "Ready to code?", "switch_mode", j3.agents.ToolStatus.PENDING, output = "1. One"),
    j3.threads.TranscriptItem.Permission("r1", "tool-1", "Ready to code?", listOf(j3.agents.PermissionChoice("yes", "Yes", allows = true, once = true), j3.agents.PermissionChoice("no", "No", allows = false, once = true)),
                                         chosen, resolved, kind = "switch_mode"),
  )

  @Test
  fun `what a suggestion is made from is read from the thread as it stands when its turn has ended`() {
    // A turn that ended well, with nothing to say about it.
    assertEquals(SuggestionInput(turnEnded = true, waits = false, lastMessage = "Done."), suggestionInput(thread(), listOf(user, said("Done.")), running = false, requests = 0, uncommitted = null))
    // Running, never run, something waits.
    assertFalse(suggestionInput(thread(), listOf(user), running = true, requests = 0, uncommitted = null).turnEnded)
    assertFalse(suggestionInput(thread(outcome = null), emptyList(), running = false, requests = 0, uncommitted = null).turnEnded)
    assertTrue(suggestionInput(thread(), listOf(user), running = false, requests = 1, uncommitted = null).waits)
    // How the turn ended.
    assertTrue(suggestionInput(thread(j3.threads.TurnOutcome.STOPPED), listOf(user), false, 0, null).stopped)
    assertTrue(suggestionInput(thread(j3.threads.TurnOutcome.FAILED), listOf(user), false, 0, null).failed)
    // What git said: only a yes is a yes.
    assertTrue(suggestionInput(thread(), listOf(user), false, 0, true).uncommitted)
    assertFalse(suggestionInput(thread(), listOf(user), false, 0, false).uncommitted)
    assertFalse(suggestionInput(thread(), listOf(user), false, 0, null).uncommitted)
    // The last run of a test command of this turn failed; one that passed after it, or failed in a turn before, does not count.
    assertTrue(suggestionInput(thread(), listOf(user, ran("npm test", j3.agents.ToolStatus.FAILED)), false, 0, null).testsFailed)
    assertFalse(suggestionInput(thread(), listOf(user, ran("npm test", j3.agents.ToolStatus.FAILED), ran("npm test", j3.agents.ToolStatus.DONE, "c2")), false, 0, null).testsFailed)
    assertFalse(suggestionInput(thread(), listOf(user, ran("npm test", j3.agents.ToolStatus.FAILED), j3.threads.TranscriptItem.UserMessage("u2", "again"), ran("ls", j3.agents.ToolStatus.FAILED, "c2")), false, 0, null).testsFailed)
    assertFalse(suggestionInput(thread(), listOf(user, ran("git status", j3.agents.ToolStatus.FAILED)), false, 0, null).testsFailed)
    // What ran last decides: a command after the failed tests, whatever it is called, may be the run that passed.
    assertFalse(suggestionInput(thread(), listOf(user, ran("npm test", j3.agents.ToolStatus.FAILED), ran("Verify changes", j3.agents.ToolStatus.DONE, "c2")), false, 0, null).testsFailed)
    assertFalse(suggestionInput(thread(), listOf(user, ran("Read test configuration", j3.agents.ToolStatus.FAILED)), false, 0, null).testsFailed)
    // A plan that was sent back or dismissed waits; an approved one does not; steps alone are a plan only while the thread plans.
    assertTrue(suggestionInput(thread(), listOf(user) + review("no", true), false, 0, null).planWaits)
    assertTrue(suggestionInput(thread(), listOf(user) + review(null, true), false, 0, null).planWaits)
    assertFalse(suggestionInput(thread(), listOf(user) + review("yes", true), false, 0, null).planWaits)
    val steps = j3.threads.TranscriptItem.Plan("p1", listOf(j3.agents.PlanEntry("One", false)))
    assertTrue(suggestionInput(thread(mode = j3.permissions.PermissionMode.PLAN), listOf(user, steps), false, 0, null).planWaits)
    assertFalse(suggestionInput(thread(), listOf(user, steps), false, 0, null).planWaits)
  }

  private val edit = j3.threads.TranscriptItem.ToolCall("e", "Edit", "edit", j3.agents.ToolStatus.DONE, paths = listOf("App.kt"))

  private fun suggest(vararg items: j3.threads.TranscriptItem) =
    suggestionsFor(suggestionInput(thread(), listOf(user, *items), running = false, requests = 0, uncommitted = null))

  @Test
  fun `a reply can report an edit and skipped tests without a tool call`() {
    for (reply in listOf(
      "I changed the code but didn't run the tests.",
      "Updated the parser. Tests were not run.",
      "I fixed the bug.\n- **Tests:** skipped",
      "I implemented the fix and skipped tests.",
      "Changed `App.kt`. I haven’t run tests yet.",
    )) assertEquals(listOf("Run the tests"), suggest(said(reply)), reply)
    assertEquals(listOf("Run the tests"), suggest(edit, said("Tests not run.")))
    assertEquals(listOf("Review the changes"), suggest(said("The changes are ready for review.")))
    assertEquals(listOf("Review the changes"), suggest(edit, said("All tests passed.")))
  }

  @Test
  fun `only completed work from this turn contributes to the latest reply`() {
    val skipped = said("Tests not run.")
    val passed = ran("Run checks", j3.agents.ToolStatus.DONE).copy(command = "npm test")
    assertEquals(listOf("Review the changes"), suggest(edit, passed, said("Done.")))
    assertEquals(emptyList<String>(), suggest(passed, edit, said("Done.")))
    assertEquals(emptyList<String>(), suggest(edit, passed, skipped))
    assertEquals(emptyList<String>(), suggest(edit.copy(paths = listOf("notes.md")), skipped))
    assertEquals(emptyList<String>(), suggest(edit.copy(parent = "subagent"), skipped))
    assertEquals(emptyList<String>(), suggest(edit, passed.copy(parent = "subagent"), said("Done.")))
    assertEquals(emptyList<String>(), suggest(edit.copy(interrupted = true), skipped))
    assertEquals(emptyList<String>(), suggest(edit.copy(status = j3.agents.ToolStatus.FAILED), skipped))
    assertEquals(emptyList<String>(), suggest(edit, j3.threads.TranscriptItem.UserMessage("u2", "again"), skipped))
    assertEquals(emptyList<String>(), suggest(said("Ready for review."), said("Done.")))
    assertEquals(listOf("Fix the failing tests"), suggest(edit, passed.copy(exitCode = 1), said("Ready for review.")))
  }

  @Test
  fun `examples quotes completed tasks and ambiguous replies offer no work`() {
    for (reply in listOf(
      "I updated the README. Tests not run.", "I changed the parser. Tests not run. I then ran the tests.",
      "I changed the code. Tests not run. Tests passed.", "I changed my mind. Tests skipped.",
      "Done.", "No changes were needed. Tests not run.", "I would change the parser. Tests not run.",
      "Tests not run.", "If the changes are ready for review, let me know.", "The changes are not ready for review.",
      "I changed the code. Tests were not run initially. All tests passed.",
      "I changed the parser. Tests passed. I reviewed the changes.",
      "I changed the code. Tests failed.", "I changed the code. Tests not run at your request.",
      "> I changed the parser. Tests not run.", "`Ready for review.`", "Example: “Ready for review.”",
      "\"I changed the code. Tests not run.\"", "~~~\nReady for review.\n~~~", "    Ready for review.",
      "The README says `I changed the code. Tests not run.`",
    )) assertEquals(emptyList<String>(), suggest(said(reply)), reply)
  }

  @Test
  fun `a request for a decision blocks what is only read from the reply, and a question at its end blocks all that hangs on an answer`() {
    val state = ended.copy(uncommitted = true, planWaits = true)
    val certain = listOf("Go ahead with the plan", "Commit these changes")
    for ((reply, rest) in listOf(
      "Which branch? The changes are ready for review." to certain,
      "Ready for review. Should I push? The branch is local." to certain,
      "Ready for review. Please confirm before I continue." to certain,
      "Ready for review. Let me know if you want more." to certain,
      "Should I push?\n\nThe branch is local." to certain,
      "Ready for review. Which branch should I use？" to emptyList(),
      "Done.\n\nShall I push? \n " to emptyList(),
      "Done.\n\n**Shall I push?**" to emptyList(),
    )) assertEquals(rest, suggestionsFor(state.copy(lastMessage = reply)), reply)
    assertEquals(emptyList<String>(), suggestionsFor(ended.copy(testsFailed = true, lastMessage = "Two fail. Shall I fix them?")))
    assertEquals(listOf("Fix the failing tests"), suggestionsFor(ended.copy(testsFailed = true, lastMessage = "Two fail. Tell me what you think.")))
  }

  @Test
  fun `a Stop and an error say what comes next, whatever stands in the reply that was cut off`() {
    for (reply in listOf("Which one do you want?", "Let me know if", "x".repeat(20_000) + "?")) {
      assertEquals(listOf("Continue"), suggestionsFor(ended.copy(stopped = true, lastMessage = reply)))
      assertEquals(listOf("Try again"), suggestionsFor(ended.copy(failed = true, lastMessage = reply)))
    }
  }

  @Test
  fun `a long reply blocks only the sentences that are read from it`() {
    fun reply(length: Int) = "Ready for review.\n".let { it + "\n".repeat(length - it.length) }
    val state = ended.copy(uncommitted = true, testsFailed = false)
    assertEquals(listOf("Review the changes", "Commit these changes"), suggestionsFor(state.copy(lastMessage = reply(16_384))))
    assertEquals(listOf("Commit these changes"), suggestionsFor(state.copy(lastMessage = reply(16_385))))
    assertEquals(listOf("Fix the failing tests", "Commit these changes"), suggestionsFor(state.copy(testsFailed = true, lastMessage = reply(16_385))))
  }

  @Test
  fun `context precedes commit and shares the limit and duplicate check`() {
    val state = ended.copy(lastMessage = "I changed the code. Tests not run. Ready for review.", uncommitted = true)
    assertEquals(listOf("Run the tests", "Review the changes", "Commit these changes"), suggestionsFor(state))
    assertEquals(listOf("First", "run the tests", "Review the changes"),
                 suggestionsAfter(j3.sessions.ReplyOffers(reply(), listOf("First", "run the tests")), state))
    assertEquals(listOf("Continue", "Commit these changes"), suggestionsFor(state.copy(stopped = true)))
    assertEquals(listOf("Try again", "Commit these changes"), suggestionsFor(state.copy(failed = true)))
    assertEquals(emptyList<String>(), suggestionsFor(state.copy(waits = true)))
  }
}
