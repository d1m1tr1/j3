package j3.review

import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentState
import j3.agents.FileMark
import j3.agents.InstalledProgram
import j3.agents.ProgramFound
import j3.agents.Readiness
import j3.permissions.PermissionMode
import j3.threads.AgentIdentity
import j3.threads.J3Thread
import j3.threads.ReviewerPick
import j3.threads.ThreadState
import j3.ui.details.FactStyle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What the picker of a reviewer lists, and what the row in Details and the button Review say (#93, board `ThreadReviewer`). */
class ReviewerPickerTest {
  private val claude = AgentDefinitions.claude
  private val codex = AgentDefinitions.codex
  private val gemini = AgentDefinitions.all().first { it.id == "gemini" }
  private fun mine(command: String = "x") = AgentDefinition("custom:x", "My agent", learnsModes = true, custom = j3.settings.CustomAgent("custom:x", "My agent", listOf(command))) { error("not started") }
  private val agents = listOf(claude, codex, gemini, mine(), AgentDefinitions.replay)

  private fun there(id: String, signedIn: Boolean? = true, version: String? = "9.0.0", found: ProgramFound = ProgramFound.There(InstalledProgram(id, "/x/$id", "/x/$id", FileMark("/x", 1, 1), located = false, script = false))) =
    id to Readiness(id, found, version, j3.agents.minimumOf(id), AgentState(true, null, signedIn, ""))
  private val allReady = mapOf(there("claude"), there("codex"), there("gemini"), there("custom:x"))

  private fun choices(
    what: PickFor = PickFor.Thread, own: String = "claude", picked: ReviewerPick? = null, agents: List<AgentDefinition> = this.agents, off: Set<String> = emptySet(), book: Map<String, Readiness> = allReady,
    known: Set<PermissionMode>? = setOf(PermissionMode.SUPERVISED),
  ) = reviewerChoices(what, own, picked, agents, off, book, { if (it.learnsModes) known else null }) { _, none -> if (none) "none" else "1 needs sign-in" }

  /** `name`, `(name)` for one that cannot be picked, with `*` for the chosen one. */
  private fun ReviewerChoices.listed() = rows.map { (if (it.enabled) it.name else "(${it.name})") + if (it.chosen) "*" else "" }

  @Test
  fun `the hint says that the agent can ask, only in a thread and only while it can`() {
    fun hint(what: PickFor, asks: Boolean) = reviewerChoices(what, "claude", null, agents, emptySet(), allReady, { null }, agentAsks = asks).hint
    assertEquals("Read-only. It runs when you press Review in Changes, or when this thread's agent asks for it.", hint(PickFor.Thread, true))
    assertEquals("Read-only. It runs when you press Review in Changes.", hint(PickFor.Thread, false))
    assertEquals("The review starts when you pick. The pick is kept for this thread.", hint(PickFor.Changes(2), true))
  }

  @Test
  fun `the picker of Details - None first, the thread's own after the others, then those that cannot be kept to reading`() {
    val picker = choices()
    assertEquals(listOf("None*", "Codex", "My agent", "Claude Code", "(Gemini CLI)"), picker.listed())
    assertEquals("Reviewer" to "Read-only. It runs when you press Review in Changes.", picker.title to picker.hint)
    assertEquals(false, picker.asks)
    assertEquals("This thread's agent. It reviews in a new session.", picker.rows[3].note)
    assertEquals("j3 has not tested yet whether Gemini CLI asks before it changes a file, so Gemini CLI cannot review.", picker.rows[4].note)
    assertEquals(ReviewerPick(AgentIdentity("codex"), "Codex"), picker.rows[1].pick)
    assertEquals(null, picker.rows[0].pick)
    assertEquals("Start a thread with My agent first. Then j3 knows if it can keep a review read-only.", choices(known = null).rows.single { it.name == "My agent" }.note)
    assertEquals(listOf("None", "Codex*", "My agent", "Claude Code", "(Gemini CLI)"), choices(picked = reviewerPick(codex)).listed())
  }

  @Test
  fun `the picker after Review and that of a pull request ask in their words, without None, and the box's agent stands first for a pull request`() {
    val changes = choices(PickFor.Changes(4))
    assertEquals(listOf("Codex", "My agent", "Claude Code", "(Gemini CLI)"), changes.listed())
    assertEquals("Who reviews these 4 files?" to "The review starts when you pick. The pick is kept for this thread.", changes.title to changes.hint)
    assertEquals("Who reviews this file?", choices(PickFor.Changes(1)).title)
    val pull = choices(PickFor.Pull(1045), picked = reviewerPick(codex))
    assertEquals(listOf("Claude Code", "Codex", "My agent", "(Gemini CLI)"), pull.listed(), "nothing is picked for a pull request")
    assertEquals("Who reviews PR #1045?" to "The review starts when you pick, in a thread of its own.", pull.title to pull.hint)
    assertEquals(listOf(null, null, null), pull.rows.take(3).map { it.note })
  }

  @Test
  fun `one that has to be set up first is under More agents, unless it is the picked one`() {
    val book = allReady + there("codex", signedIn = false)
    assertEquals(listOf("My agent", "Claude Code", "(Gemini CLI)"), choices(PickFor.Changes(4), book = book).listed())
    val picked = choices(PickFor.Changes(4), picked = reviewerPick(codex), book = book)
    assertEquals(listOf("(Codex)*", "My agent", "Claude Code", "(Gemini CLI)"), picked.listed())
    assertEquals("Codex is not signed in.", picked.rows[0].note)
    assertEquals(true to "1 needs sign-in", picked.more to picked.moreHint)
    // One that was not looked at yet can be picked: the start finds out.
    assertTrue("Codex" in choices(book = emptyMap()).listed())
    // Turned off in the pickers: not offered; where it is the reviewer already it stays.
    assertEquals(false, "Codex" in choices(off = setOf("codex")).listed())
    assertTrue("Codex*" in choices(off = setOf("codex"), picked = reviewerPick(codex)).listed())
  }

  @Test
  fun `a picked one that is gone stays listed, one whose command was changed can be picked again, and with nobody the picker says so`() {
    val pick = reviewerPick(mine("x"))
    val gone = choices(picked = pick, agents = listOf(claude, codex))
    assertEquals(listOf("None", "(My agent)*", "Codex", "Claude Code"), gone.listed())
    assertEquals("My agent is not in Settings any more.", gone.rows[1].note)
    val edited = mine("y")
    val changed = choices(picked = pick, agents = listOf(claude, codex, edited)).rows.single { it.name == "My agent" }
    assertEquals(PickerRow("custom:x", "My agent", reviewerPick(edited), true, true, "My agent was changed in Settings after you picked it. Pick it again."), changed)
    val nobody = choices(PickFor.Changes(4), agents = listOf(gemini))
    assertEquals("No agent is ready.", nobody.hint)
    assertEquals("none", nobody.moreHint)
  }

  @Test
  fun `Replay reviews Replay threads alone, and nothing else does`() {
    assertEquals(listOf("None*", "Replay"), choices(own = "replay").listed())
    assertEquals(false, choices(own = "replay").more)
    assertEquals(false, "Replay" in choices().listed())
  }

  // --- the row ------------------------------------------------------------------------------------------------------------

  private fun thread(reviewer: ReviewerPick? = null, agentId: String = "claude") = J3Thread("t", "T", "/x", agentId, null, ThreadState.IDLE, null, 0, 0, reviewer = reviewer)

  @Test
  fun `the row says one thing after the name - what is wrong, else that it reviews, else that it is the thread's own`() {
    val none = reviewerRow(thread(), null, null)!!
    assertEquals(listOf("Reviewer", "None", "", FactStyle.DIM, true, null), listOf(none.name, none.value, none.dim, none.style, none.arrow, none.agent))
    val can = ReviewFit.Can(codex, AgentIdentity("codex"))
    val picked = thread(reviewerPick(codex))
    val plain = reviewerRow(picked, can, null)!!
    assertEquals(listOf("Codex", "", "codex", false, null), listOf(plain.value, plain.dim, plain.agent, plain.warns, plain.link))
    val review = J3Thread("r", "Review: T", "/x", "codex", null, ThreadState.WORKING, null, 0, 0, reviewOf = ReviewOf("t", "T", ""))
    val runs = reviewerRow(picked, can, review)!!
    assertEquals(listOf("· reviewing", "Open", "r"), listOf(runs.dim, runs.link?.label, runs.link?.opens))
    // A review by the one that was picked before is not one of this one.
    assertEquals("", reviewerRow(picked, can, review.copy(agentId = "claude"))!!.dim)
    assertEquals("· this thread's agent", reviewerRow(picked.copy(agentId = "codex"), can, null)!!.dim)
    val words = mapOf(
      ReviewNo.SIGNED_OUT to "not signed in", ReviewNo.NOT_INSTALLED to "not installed", ReviewNo.TOO_OLD to "too old", ReviewNo.REMOVED to "removed", ReviewNo.NO_ASKING to "cannot review",
      ReviewNo.CHANGED to "changed", ReviewNo.NO_ANSWER to "not ready", ReviewNo.NO_ACP to "not ready", ReviewNo.NOT_SEEN to "not ready",
    )
    assertEquals(ReviewNo.entries.toSet(), words.keys)
    for ((why, said) in words) {
      val row = reviewerRow(picked.copy(agentId = "codex"), ReviewFit.No(why, "x"), review)!!
      assertEquals(listOf("Codex", "· $said", true, null), listOf(row.value, row.dim, row.warns, row.link), "$why")
    }
    assertEquals(null, reviewerRow(review, null, null), "a review is not reviewed again")
    assertEquals(null, runningReview(listOf(review.copy(state = ThreadState.IDLE)), "t"))
    assertEquals("r", runningReview(listOf(review), "t")?.id)
  }

  // --- the button ---------------------------------------------------------------------------------------------------------

  @Test
  fun reviewButton() {
    val pick = reviewerPick(codex)
    val can = ReviewFit.Can(codex, pick.agent)
    assertEquals(ReviewButton(false, "Nothing to review"), reviewButton(0, pick, can, "Branch vs main", open = false))
    assertEquals(ReviewButton(true, "Ask Codex to review 4 files (Branch vs main). Starts a read-only thread."), reviewButton(4, pick, can, "Branch vs main", open = false))
    assertEquals(ReviewButton(true, "Ask Codex to review 1 file (Uncommitted). Starts a read-only thread."), reviewButton(1, pick, null, "Uncommitted", open = false), "what was not looked at is no reason")
    assertEquals(ReviewButton(true, "Pick who reviews 4 files (Branch vs main)"), reviewButton(4, null, null, "Branch vs main", open = false))
    assertEquals(ReviewButton(true, "Codex is not signed in. Pick who reviews."), reviewButton(4, pick, ReviewFit.No(ReviewNo.SIGNED_OUT, "Codex is not signed in."), "Branch vs main", open = false))
    assertEquals(ReviewButton(true, "Open the review"), reviewButton(0, null, null, "Branch vs main", open = true), "a review that is open is opened whatever changed since")
    val odd = reviewButton(3, ReviewerPick(AgentIdentity("x"), "A\nB\u0000" + "n".repeat(500)), null, "s\n" + "c".repeat(500), open = false)
    assertTrue(odd.tooltip.none { it.isISOControl() } && odd.tooltip.length < 300, odd.tooltip)
  }

  @Test
  fun `what read-only promises is said by what holds the agent`() {
    val looks = " j3 compares the files before and after, and says when something changed. It does not see files that Git ignores."
    assertEquals("Codex runs in a sandbox that cannot write files, unless you allow it.$looks", readOnlyTip("codex", "Codex", PermissionMode.SUPERVISED))
    assertEquals("Claude Code is in its Plan mode and does not edit files. A command that it runs could still change one.$looks", readOnlyTip("claude", "Claude Code", PermissionMode.PLAN))
    assertEquals("Claude Code is in a mode in which it should ask you before it changes a file.$looks", readOnlyTip("claude", "Claude Code", PermissionMode.SUPERVISED))
    assertEquals("My agent is in a mode in which it should ask you before it changes a file.$looks", readOnlyTip("custom:x", "My agent", PermissionMode.PLAN))
  }

  @Test
  fun `the key that opened the picker does not pick, also while it is held, and the next press does`() {
    var now = 0L
    val held = OpeningKey(byKey = true) { now }
    repeat(20) { now += 500; assertEquals(false, held.down()) }
    assertEquals(false, held.up())
    assertEquals(true to true, held.down() to held.up())
    // It was let go before the picker had the keys.
    val gone = OpeningKey(byKey = true) { now }
    now += 5_000
    assertEquals(true to true, gone.down() to gone.up())
    val pressed = OpeningKey(byKey = false) { now }
    assertEquals(true to true, pressed.down() to pressed.up())
  }

  @Test
  fun `the picker stays inside the window`() {
    assertEquals(0, j3.ui.panel.pickerShift(left = 100, width = 300, right = 1392))
    assertEquals(-150, j3.ui.panel.pickerShift(left = 1242, width = 300, right = 1392))
    assertEquals(-40, j3.ui.panel.pickerShift(left = 40, width = 300, right = 200), "a window narrower than the picker: from its left edge")
  }
}
