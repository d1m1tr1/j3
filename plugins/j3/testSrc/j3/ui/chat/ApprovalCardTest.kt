package j3.ui.chat

import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import j3.permissions.PermissionMode
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ApprovalCardTest {
  private val allow = PermissionChoice("allow", "Allow", allows = true, once = true)
  private val always = PermissionChoice("always", "Always allow this command", allows = true, once = false)
  private val reject = PermissionChoice("reject", "Reject", allows = false, once = true)
  // With no words of its own a request is about its tool call as announced: most of these tests ask so.
  private fun ask(vararg choices: PermissionChoice, title: String = j3.agents.PERMISSION_UNTITLED, chosen: String? = null, resolved: Boolean = false, automatic: Boolean = false) =
    TranscriptItem.Permission("p1", "t1-tool-1", title, choices.toList(), chosen, resolved, automatic)
  private fun tool(kind: String, title: String, vararg paths: String) = TranscriptItem.ToolCall("t1-tool-1", title, kind, ToolStatus.PENDING, paths = paths.toList())

  @Test
  fun `a command asks whether to run it and shows the command`() {
    val card = approvalCard(ask(allow, always, reject), tool("execute", "Run ./gradlew flywayMigrate"), PermissionMode.SUPERVISED)
    assertEquals("Run a command?", card.heading)
    assertEquals("Run ./gradlew flywayMigrate", card.detail)
    assertEquals("Supervised · asks for everything", card.modeNote)
  }

  @Test
  fun `a file request names the files`() {
    assertEquals("Edit a file?", approvalCard(ask(allow, reject), tool("edit", "Edit ShareLink.kt", "/r/src/ShareLink.kt"), PermissionMode.SUPERVISED).heading)
    assertEquals("Edit 2 files\n/r/a.kt\n/r/b.kt", approvalCard(ask(allow, reject), tool("edit", "Edit 2 files", "/r/a.kt", "/r/b.kt"), PermissionMode.SUPERVISED).detail)
    assertEquals("Delete a file?", approvalCard(ask(allow, reject), tool("delete", "Delete x", "/r/x"), PermissionMode.SUPERVISED).heading)
    assertEquals("Read a file?", approvalCard(ask(allow, reject), tool("read", "Read x", "/r/x"), PermissionMode.SUPERVISED).heading)
    // No path given: what the agent called the step is all there is to show.
    assertEquals("Edit something", approvalCard(ask(allow, reject), tool("edit", "Edit something"), PermissionMode.SUPERVISED).detail)
  }

  @Test
  fun `anything else is asked in the request's own words`() {
    val card = approvalCard(ask(allow, reject, title = "Use the browser?"), tool("other", "Browser"), PermissionMode.SUPERVISED)
    assertEquals("Use the browser?", card.heading)
    assertEquals("announced: Browser\nasked: Use the browser?", card.detail)
    // j3's own question has no tool call: its first line is the question, the rest is what it is about.
    val setup = approvalCard(ask(allow, reject, title = "Run this repository's setup scripts in the new worktree?\n`npm ci`\n`npm test`"), null, PermissionMode.SUPERVISED)
    assertEquals("Run this repository's setup scripts in the new worktree?", setup.heading)
    assertEquals("`npm ci`\n`npm test`", setup.detail)
    assertNull(approvalCard(ask(allow, reject, title = "Continue?"), null, PermissionMode.SUPERVISED).detail)
  }

  @Test
  fun `the note says why this request is being asked in this mode`() {
    fun note(mode: PermissionMode) = approvalCard(ask(allow, reject), tool("execute", "Run x"), mode).modeNote
    assertEquals("Auto-accept edits · asks for commands, and for edits outside this thread's folder", note(PermissionMode.AUTO_ACCEPT_EDITS))
    assertEquals("Auto · the agent decided to ask about this", note(PermissionMode.AUTO))
    assertEquals("Full access", note(PermissionMode.FULL_ACCESS))
  }

  @Test
  fun `the one-time allow is Approve once, the first one-time refusal is Deny, and every other choice keeps the agent's word`() {
    val card = approvalCard(ask(reject, always, allow), tool("execute", "Run x"), PermissionMode.SUPERVISED)
    assertEquals(listOf("Approve once ⏎", "Always allow this command", "Deny"), card.buttons.map { it.label })
    assertEquals(listOf("allow", "always", "reject"), card.buttons.map { it.id })
    assertEquals(listOf(true, false, false), card.buttons.map { it.primary })
    // What the agent called each choice is its tooltip.
    assertEquals(listOf("Allow", "Always allow this command", "Reject"), card.buttons.map { it.tip })
  }

  @Test
  fun `of two refusals the first one-time one is Deny and the other keeps the agent's word`() {
    val why = PermissionChoice("reject-why", "Reject and say why", allows = false, once = true)
    val never = PermissionChoice("never", "Never allow", allows = false, once = false)
    val card = approvalCard(ask(never, reject, why, allow), tool("execute", "Run x"), PermissionMode.SUPERVISED)
    assertEquals(listOf("Approve once ⏎", "Never allow", "Deny", "Reject and say why"), card.buttons.map { it.label })
    assertEquals(listOf("allow", "never", "reject", "reject-why"), card.buttons.map { it.id })
  }

  @Test
  fun `with no one-time allow on offer nothing is the default and every word is the agent's`() {
    // The one-click default must never be the choice that keeps applying.
    val card = approvalCard(ask(always, reject), tool("execute", "Run x"), PermissionMode.SUPERVISED)
    assertEquals(listOf(false, false), card.buttons.map { it.primary })
    assertEquals(listOf("Always allow this command", "Reject"), card.buttons.map { it.label })
    assertNull(card.enterChoice)
  }

  @Test
  fun `Enter is for the one-time allow of one command or one edit, and for nothing else`() {
    assertEquals("allow", approvalCard(ask(always, allow, reject), tool("execute", "Run x"), PermissionMode.SUPERVISED).enterChoice)
    assertEquals("allow", approvalCard(ask(allow, reject), tool("edit", "Edit a", "/r/a.kt"), PermissionMode.SUPERVISED).enterChoice)
    // Several files, a deletion, a read, something j3 has no word for, j3's own question: the button is pressed by hand.
    for (card in listOf(
      approvalCard(ask(allow, reject), tool("edit", "Edit 2 files", "/r/a.kt", "/r/b.kt"), PermissionMode.SUPERVISED),
      approvalCard(ask(allow, reject), tool("delete", "Delete x", "/r/x"), PermissionMode.SUPERVISED),
      approvalCard(ask(allow, reject), tool("read", "Read x", "/r/x"), PermissionMode.SUPERVISED),
      approvalCard(ask(allow, reject, title = "Use the browser?"), tool("other", "Browser"), PermissionMode.SUPERVISED),
      approvalCard(ask(allow, reject, title = "Run this repository's setup scripts in the new worktree?"), null, PermissionMode.SUPERVISED),
      // The request is not what the agent announced.
      approvalCard(ask(allow, reject).copy(kind = "other", kindMismatch = true), tool("execute", "Run x"), PermissionMode.SUPERVISED),
      // Another request is open too.
      approvalCard(ask(allow, reject), tool("execute", "Run x"), PermissionMode.SUPERVISED, alone = false),
    )) {
      assertNull(card.enterChoice)
      assertEquals("Approve once", card.buttons.first().label)
      assertEquals(true, card.buttons.first().primary)
    }
    // An answered request has no key.
    assertNull(approvalCard(ask(allow, reject, chosen = "allow", resolved = true), tool("execute", "Run x"), PermissionMode.SUPERVISED).enterChoice)
  }

  @Test
  fun `Enter approves only with an empty box, no chip, no menu, one request, a card that has been there, and a first press`() {
    fun enter(boxEmpty: Boolean = true, chips: Int = 0, menuOpen: Boolean = false, openRequests: Int = 1, shownForMs: Long = 5_000, repeat: Boolean = false, oneTimeAllow: Boolean = true) =
      enterApproves(boxEmpty, chips, menuOpen, openRequests, shownForMs, repeat, oneTimeAllow)
    assertEquals(true, enter())
    assertEquals(true, enter(shownForMs = 1_000))
    assertEquals(false, enter(boxEmpty = false))
    assertEquals(false, enter(chips = 1))
    assertEquals(false, enter(menuOpen = true))
    assertEquals(false, enter(openRequests = 2))
    assertEquals(false, enter(openRequests = 0))
    // The card has just appeared, or something was just typed or sent: the press was not meant for it.
    assertEquals(false, enter(shownForMs = 999))
    assertEquals(false, enter(shownForMs = -5))
    // A key that is held down.
    assertEquals(false, enter(repeat = true))
    assertEquals(false, enter(oneTimeAllow = false))
  }

  @Test
  fun `an answered request is one line saying what happened`() {
    val t = tool("execute", "Run x")
    assertNull(approvalCard(ask(allow, reject), t, PermissionMode.SUPERVISED).outcome)
    assertEquals("Allowed", approvalCard(ask(allow, reject, chosen = "allow", resolved = true), t, PermissionMode.SUPERVISED).outcome)
    assertEquals("Allowed · Always allow this command", approvalCard(ask(allow, always, reject, chosen = "always", resolved = true), t, PermissionMode.SUPERVISED).outcome)
    assertEquals("Rejected", approvalCard(ask(allow, reject, chosen = "reject", resolved = true), t, PermissionMode.SUPERVISED).outcome)
    assertEquals("Dismissed", approvalCard(ask(allow, reject, resolved = true), t, PermissionMode.SUPERVISED).outcome)
    // An answer that is not among the choices is not reported as an approval.
    assertEquals("Answered", approvalCard(ask(allow, reject, chosen = "gone", resolved = true), t, PermissionMode.SUPERVISED).outcome)
  }

  // --- what the request itself covers ---------------------------------------------------------------------------------

  @Test
  fun `the card shows every path the request covers, not only the ones the tool call announced`() {
    val request = ask(allow, reject).copy(kind = "edit", paths = listOf("/repo/a.txt", "/etc/hosts"))
    val card = approvalCard(request, tool("edit", "Edit a.txt", "/repo/a.txt"), PermissionMode.SUPERVISED)
    assertEquals("Edit a.txt\n/repo/a.txt\n/etc/hosts", card.detail)
    assertEquals("Edit a file?", card.heading)
  }

  @Test
  fun `a request whose kind does not match what was announced is not given the announced heading`() {
    // Announced as a read, asked for as something else: j3 treats the kind as "other" and the card must not say "Read a file?".
    val request = ask(allow, reject, title = "Read notes.txt").copy(kind = "other", paths = listOf("/repo/notes.txt"), kindMismatch = true)
    val card = approvalCard(request, tool("read", "Read notes.txt", "/repo/notes.txt"), PermissionMode.SUPERVISED)
    assertEquals("Read notes.txt", card.heading)
    assertEquals("The request does not match what the agent announced (read).\nRead notes.txt\n/repo/notes.txt", card.detail)
  }

  @Test
  fun `an automatic answer names the mode it was given in, whatever the thread is in now`() {
    val request = ask(allow, reject, chosen = "allow", resolved = true, automatic = true).copy(mode = PermissionMode.AUTO_ACCEPT_EDITS)
    assertEquals("Allowed automatically · Auto-accept edits", approvalCard(request, tool("edit", "Edit x", "/r/x"), PermissionMode.SUPERVISED).outcome)
    // An old transcript does not say which mode it was: then no mode is named, rather than today's.
    val old = ask(allow, reject, chosen = "allow", resolved = true, automatic = true)
    assertEquals("Allowed automatically", approvalCard(old, tool("edit", "Edit x", "/r/x"), PermissionMode.SUPERVISED).outcome)
  }

  @Test
  fun `a command whose request also names files shows the command and the files`() {
    val request = ask(allow, reject).copy(kind = "execute", paths = listOf("/etc/hosts"))
    val card = approvalCard(request, tool("execute", "Run ./deploy.sh"), PermissionMode.SUPERVISED)
    assertEquals("Run a command?", card.heading)
    assertEquals("Run ./deploy.sh\n/etc/hosts", card.detail)
  }

  @Test
  fun `a mismatch is shown even when the announced kind was already unspecific`() {
    val request = ask(allow, reject, title = "Do the thing").copy(kind = "other", kindMismatch = true)
    val card = approvalCard(request, tool("other", "Thing"), PermissionMode.SUPERVISED)
    assertEquals("Do the thing", card.heading)
    assertEquals("The request does not match what the agent announced (other).\nannounced: Thing\nasked: Do the thing", card.detail)
  }

  // --- an answer is given to exactly what is shown ---------------------------------------------------------------------

  @Test
  fun `the card draws the text of the request itself, and with it what was announced when that is another text`() {
    // The same text: once.
    assertEquals("rm -rf build", approvalCard(ask(allow, reject, title = "rm -rf build"), tool("execute", "rm -rf build"), PermissionMode.SUPERVISED).detail)
    // Announced as one command, asked for as another: both, the announced one first.
    val card = approvalCard(ask(allow, reject, title = "rm -rf build"), tool("execute", "pwd"), PermissionMode.SUPERVISED)
    assertEquals("Run a command?", card.heading)
    assertEquals("announced: pwd\nasked: rm -rf build", card.detail)
    // Such a request is read before it is answered: Enter is not for it. Its buttons stay.
    assertNull(card.enterChoice)
    assertEquals(listOf("Approve once", "Deny"), card.buttons.map { it.label })
    // A file request with words of its own shows them over the files.
    assertEquals("announced: Edit a.txt\nasked: Edit b.txt\n/r/a.txt", approvalCard(ask(allow, reject, title = "Edit b.txt"), tool("edit", "Edit a.txt", "/r/a.txt"), PermissionMode.SUPERVISED).detail)
  }

  @Test
  fun `a request with a character that is not drawn shows it by its number, says so, and is not for Enter`() {
    val soft = approvalCard(ask(allow, reject), tool("execute", "rm -rf bu\u00ADild"), PermissionMode.SUPERVISED)
    assertEquals("rm -rf bu⟨U+00AD⟩ild", soft.detail)
    assertEquals(true, soft.escaped)
    assertEquals(listOf(Piece("rm -rf bu", false), Piece("⟨U+00AD⟩", true), Piece("ild", false)), soft.pieces)
    assertNull(soft.enterChoice)
    // The buttons stay: it is answered in the thread, with the character in sight.
    assertEquals(listOf("Approve once", "Deny"), soft.buttons.map { it.label })
    // In a path, in the words of the request, and in the heading of a request j3 has no word for.
    val path = approvalCard(ask(allow, reject), tool("edit", "Edit notes", "/r/no\u200Btes.txt"), PermissionMode.SUPERVISED)
    assertEquals("Edit notes\n/r/no⟨U+200B⟩tes.txt" to true, path.detail to path.escaped)
    assertNull(path.enterChoice)
    val turned = approvalCard(ask(allow, reject, title = "Open x\u202Etxt.exe"), tool("other", "Open x\u202Etxt.exe"), PermissionMode.SUPERVISED)
    assertEquals("Open x⟨U+202E⟩txt.exe" to true, turned.heading to turned.escaped)
    // The words of a choice too: the agent wrote them.
    val odd = PermissionChoice("odd", "Always\u200B allow", allows = true, once = false)
    assertEquals("Always⟨U+200B⟩ allow", approvalCard(ask(allow, odd, reject), tool("execute", "Run x"), PermissionMode.SUPERVISED).buttons[1].label)
    // A request that is drawn whole is not marked.
    val plain = approvalCard(ask(allow, reject), tool("execute", "Run x"), PermissionMode.SUPERVISED)
    assertEquals(false to "allow", plain.escaped to plain.enterChoice)
  }

  @Test
  fun `a request of a known kind whose tool call nobody announced still shows all of its own text`() {
    val card = approvalCard(ask(allow, reject, title = "rm -rf build").copy(kind = "execute"), null, PermissionMode.SUPERVISED)
    assertEquals("Run a command?", card.heading)
    assertEquals("rm -rf build", card.detail)
    // With no word of j3's for it, the first line is the heading and is not said twice.
    assertEquals("Use it?" to "now", approvalCard(ask(allow, reject, title = "Use it?\nnow"), null, PermissionMode.SUPERVISED).let { it.heading to it.detail })
  }

  @Test
  fun `a character that is not drawn at the start of a title, or in the words of a choice, marks the request`() {
    // A tab before the command: nothing is taken off the text before it is looked at.
    val tabbed = approvalCard(ask(allow, reject), tool("execute", "\tpwd"), PermissionMode.SUPERVISED)
    assertEquals("⟨U+0009⟩pwd" to true, tabbed.detail to tabbed.escaped)
    assertNull(tabbed.enterChoice)
    val odd = PermissionChoice("odd", "Always\u200B allow", allows = true, once = false)
    val choice = approvalCard(ask(allow, odd, reject), tool("execute", "Run x"), PermissionMode.SUPERVISED)
    assertEquals(true, choice.escaped)
    assertNull(choice.enterChoice)
  }

  @Test
  fun `a plan with a character that is not drawn shows it by its number and says so`() {
    val plan = planCard(review(acceptEdits, keep), tool("switch_mode", "Ready?").copy(output = "1. Edit src/no\u200Btes.txt\n\tfunc main() {}"))!!
    // A tab is kept in a plan: it is the indent of code.
    assertEquals("1. Edit src/no⟨U+200B⟩tes.txt\n\tfunc main() {}", plan.plan)
    assertEquals(true, plan.escaped)
    assertEquals(false, planCard(review(acceptEdits, keep), tool("switch_mode", "Ready?").copy(output = "1. One\n\tcode"))!!.escaped)
  }

  @Test
  fun `the request Enter is for is named with the revision that was drawn`() {
    val items = waiting("1").map { if (it is TranscriptItem.Permission) it.copy(revision = 4) else it }
    assertEquals(EnterApproval("p-1", "allow", 4), openRequests(items, running = true, question = false, PermissionMode.SUPERVISED).enter)
  }

  // --- the plan card ------------------------------------------------------------------------------------------------

  private val acceptEdits = PermissionChoice("exit-plan-accept-edits", "Yes, accept edits", allows = true, once = false)
  private val byHand = PermissionChoice("exit-plan-default", "Yes, approve edits by hand", allows = true, once = true)
  private val bypass = PermissionChoice("exit-plan-bypass", "Yes, and do not ask again", allows = true, once = false)
  private val keep = PermissionChoice("keep-planning", "Keep planning", allows = false, once = true)
  private fun review(vararg choices: PermissionChoice, chosen: String? = null, resolved: Boolean = false, kind: String? = "switch_mode") =
    TranscriptItem.Permission("p1", "t1-tool-1", "Ready to code?", choices.toList(), chosen, resolved, kind = kind)
  private val planTool = TranscriptItem.ToolCall("t1-tool-1", "Ready to code?", "switch_mode", ToolStatus.PENDING, output = "## Plan\n1. Add a column")

  @Test
  fun `a plan review is a card with the plan and the agent's own choices`() {
    val card = planCard(review(keep, acceptEdits, bypass, byHand), planTool, draft = 1)!!
    // The chip says the draft; the first line, a heading, is the title; the rest is the body. The whole text is kept, for Copy.
    assertEquals("Plan · draft 1", card.chip)
    assertEquals("Plan" to "1. Add a column", card.title to card.body)
    assertEquals("## Plan\n1. Add a column", card.plan)
    val replay = planCard(review(byHand, keep), planTool.copy(output = "## Plan: links that expire\n\n1. Add `expires_at`\n2. Test it\n\nNothing is changed until you accept."), draft = 2)!!
    assertEquals(Triple("Plan · draft 2", "links that expire", "1. Add `expires_at`\n2. Test it\n\nNothing is changed until you accept."), Triple(replay.chip, replay.title, replay.body))
    // A plan without a heading has no title, and all of it is the body. With no draft told, the chip says only `Plan`.
    val plain = planCard(review(byHand, keep), planTool.copy(output = "1. One\n2. Two"))!!
    assertEquals(Triple("Plan", null, "1. One\n2. Two"), Triple(plain.chip, plain.title, plain.body))
    // Allow once first, the other allows in the agent's order, the refusal last; the labels are the agent's.
    assertEquals(listOf("Yes, approve edits by hand", "Yes, accept edits", "Yes, and do not ask again", "Keep planning"), card.buttons.map { it.label })
    assertEquals(listOf("exit-plan-default", "exit-plan-accept-edits", "exit-plan-bypass", "keep-planning"), card.buttons.map { it.id })
    assertNull(card.outcome)
  }

  @Test
  fun `the default button of a plan card is the one-time choice and never a lasting one`() {
    assertEquals(listOf("exit-plan-default"), planCard(review(acceptEdits, byHand, keep), planTool)!!.buttons.filter { it.primary }.map { it.id })
    // With lasting choices only, nothing is the default.
    assertEquals(emptyList<ApprovalButton>(), planCard(review(acceptEdits, bypass, keep), planTool)!!.buttons.filter { it.primary })
    // The ordinary card holds the same rule.
    assertEquals(emptyList<ApprovalButton>(), approvalCard(ask(always, reject), tool("execute", "Run x"), PermissionMode.SUPERVISED).buttons.filter { it.primary })
  }

  @Test
  fun `only a plan review gets the plan card`() {
    assertNull(planCard(ask(allow, reject), tool("execute", "Run x")))
    assertNull(planCard(ask(allow, reject), tool("edit", "Edit x", "/r/x")))
    assertNull(planCard(ask(allow, reject), null))
    // The session's judgement of the request counts, also when the tool call was announced as something else.
    assertEquals("Plan", planCard(review(byHand, keep), tool("other", "Tool"))?.chip)
    assertEquals("Plan", planCard(review(byHand, keep, kind = null), planTool)?.chip)
  }

  @Test
  fun `an answered plan review says what was chosen`() {
    assertEquals("Yes, accept edits", planCard(review(acceptEdits, byHand, keep, chosen = "exit-plan-accept-edits", resolved = true), planTool)!!.outcome)
    assertEquals("Keep planning", planCard(review(acceptEdits, byHand, keep, chosen = "keep-planning", resolved = true), planTool)!!.outcome)
    assertEquals("Dismissed", planCard(review(acceptEdits, byHand, keep, resolved = true), planTool)!!.outcome)
  }

  @Test
  fun `a plan review without plan text has an empty plan, and one without a tool call uses what the request says`() {
    assertEquals("", planCard(review(byHand, keep), planTool.copy(output = null))!!.plan)
    val item = review(byHand, keep).copy(title = "Ready to code?\n1. Add a column")
    assertEquals("1. Add a column", planCard(item, null)!!.plan)
  }

  @Test
  fun `the note of an ordinary card names plan mode`() {
    assertEquals("Plan · asks for everything", approvalCard(ask(allow, reject), tool("execute", "Run x"), PermissionMode.PLAN).modeNote)
  }

  @Test
  fun `an edit that does not say which file it is for is not for Enter`() {
    assertNull(approvalCard(ask(allow, reject), tool("edit", "Edit something"), PermissionMode.SUPERVISED).enterChoice)
    // The same file named twice is one file.
    assertEquals("allow", approvalCard(ask(allow, reject), tool("edit", "Edit a", "/r/a.kt", "/r/a.kt"), PermissionMode.SUPERVISED).enterChoice)
  }

  private fun waiting(id: String, kind: String = "execute") = listOf(
    TranscriptItem.ToolCall("t1-tool-$id", "Run $id", kind, ToolStatus.PENDING),
    TranscriptItem.Permission("p-$id", "t1-tool-$id", "Run $id", listOf(always, allow, reject)),
  )

  @Test
  fun `Enter is for the one request a running turn waits on, and for none when there are two, a question, a plan, or no turn`() {
    val one = waiting("1")
    assertEquals(OpenRequests(1, EnterApproval("p-1", "allow")), openRequests(one, running = true, question = false, PermissionMode.SUPERVISED))
    assertEquals(OpenRequests(2, null), openRequests(one + waiting("2"), running = true, question = false, PermissionMode.SUPERVISED))
    assertEquals(OpenRequests(2, null), openRequests(one, running = true, question = true, PermissionMode.SUPERVISED))
    // A request that a turn left behind when it was cut off is answered by hand.
    assertEquals(OpenRequests(1, null), openRequests(one, running = false, question = false, PermissionMode.SUPERVISED))
    assertEquals(OpenRequests(1, null), openRequests(waiting("1", kind = "switch_mode"), running = true, question = false, PermissionMode.PLAN))
    assertEquals(OpenRequests(0, null), openRequests(emptyList(), running = true, question = false, PermissionMode.SUPERVISED))
  }

  @Test
  fun `a card counts as seen only when all of it is in the list's window`() {
    assertEquals(true, cardInView(cardTop = 100, cardBottom = 400, viewTop = 0, viewBottom = 600))
    assertEquals(true, cardInView(cardTop = 0, cardBottom = 600, viewTop = 0, viewBottom = 600))
    // Taller than the window: never all of it. Its buttons are pressed by hand.
    assertEquals(false, cardInView(cardTop = -900, cardBottom = 580, viewTop = 0, viewBottom = 600))
    // Part of it is above the window, or below it; all of it is.
    assertEquals(false, cardInView(cardTop = -50, cardBottom = 300, viewTop = 0, viewBottom = 600))
    assertEquals(false, cardInView(cardTop = 300, cardBottom = 700, viewTop = 0, viewBottom = 600))
    assertEquals(false, cardInView(cardTop = -500, cardBottom = -10, viewTop = 0, viewBottom = 600))
    assertEquals(false, cardInView(cardTop = -900, cardBottom = 20, viewTop = 0, viewBottom = 600))
    // A card or a window that was not measured.
    assertEquals(false, cardInView(cardTop = 10, cardBottom = 10, viewTop = 0, viewBottom = 600))
    assertEquals(false, cardInView(cardTop = 10, cardBottom = 20, viewTop = 0, viewBottom = 0))
  }

  @Test
  fun `the time Enter goes by is the shorter of how long the card was seen and how long the box was left alone, and none while the card is not seen`() {
    assertEquals(400L, enterQuietMs(now = 10_000, seenSince = 9_600, quietSince = 2_000))
    assertEquals(300L, enterQuietMs(now = 10_000, seenSince = 2_000, quietSince = 9_700))
    assertEquals(-1L, enterQuietMs(now = 10_000, seenSince = null, quietSince = 2_000))
  }

  private fun command(command: String, rule: j3.permissions.rules.RuleMark? = null, vararg choices: PermissionChoice = arrayOf(allow, reject)) =
    TranscriptItem.Permission("p1", "t1-tool-1", command, choices.toList(), kind = "execute", command = command, rule = rule)

  @Test
  fun `a command j3 offers a rule for has the button that keeps it, after the one-time allow`() {
    val card = approvalCard(command("./gradlew test --tests ComposerPasteTest"), tool("execute", "./gradlew test --tests ComposerPasteTest"), PermissionMode.SUPERVISED)
    assertEquals(j3.permissions.rules.AlwaysRule("./gradlew test*", "./gradlew test"), card.always)
    assertEquals(listOf("allow", ALWAYS_RULE_BUTTON, "reject"), card.buttons.map { it.id })
    val button = card.buttons[1]
    assertEquals("Always for ./gradlew test", button.label)
    assertEquals("Approve, and stop asking for ./gradlew test in this project", button.tip)
    assertEquals(null, card.ruleNote)
  }

  @Test
  fun `no such button for a card a rule asked, for a command j3 offers no rule for, or without a one-time allow`() {
    val asked = approvalCard(command("./gradlew test", j3.permissions.rules.RuleMark(j3.permissions.rules.RuleKind.ASK, "gradlew*")), tool("execute", "./gradlew test"), PermissionMode.FULL_ACCESS)
    assertEquals(null, asked.always)
    assertEquals("Asked because of this project's rule `gradlew*` (j3.json), whatever the mode.", asked.ruleNote)
    assertEquals(null, approvalCard(command("git push origin x"), tool("execute", "git push origin x"), PermissionMode.SUPERVISED).always)
    assertEquals(null, approvalCard(command("ls -la", null, always, reject), tool("execute", "ls -la"), PermissionMode.SUPERVISED).always)
    // Answered: nothing to press.
    assertEquals(null, approvalCard(command("ls -la").copy(resolved = true, chosenId = "allow"), tool("execute", "ls -la"), PermissionMode.SUPERVISED).always)
  }
}
