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
import j3.threads.ReviewerPick
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Who can review, and why not (#93): one function, in the order of the spec. */
class ReviewersTest {
  private val there = ProgramFound.There(InstalledProgram("codex", "/x/codex", "/x/codex", FileMark("/x/codex", 1, 1), located = false, script = false))
  private val answers = AgentState(true, null, null, "")
  private fun known(found: ProgramFound? = there, version: String? = "9.0.0", check: AgentState? = answers, minimum: String? = "0.166.0") = Readiness("codex", found, version, minimum, check)

  private val codex = AgentDefinitions.codex
  private fun mine(command: String = "x --acp") = AgentDefinition("custom:x", "My agent", learnsModes = true, custom = j3.settings.CustomAgent("custom:x", "My agent", command.split(" "))) { error("not started") }
  private fun pickOf(agent: AgentDefinition) = reviewerPick(agent)
  private fun no(why: ReviewNo, words: String) = ReviewFit.No(why, words)

  @Test
  fun `the first thing that is wrong is the reason, in the order of the spec`() {
    val pick = pickOf(codex)
    assertEquals(no(ReviewNo.REMOVED, "Codex is not in Settings any more."), whoCanReview(pick, null, known(found = ProgramFound.Missing), null))
    assertEquals(no(ReviewNo.NOT_INSTALLED, "Codex is not installed."), whoCanReview(pick, codex, known(found = ProgramFound.Missing), null))
    assertEquals(no(ReviewNo.NOT_INSTALLED, "Codex is not installed."), whoCanReview(pick, codex, known(found = ProgramFound.LocatedGone("/x/codex")), null))
    assertEquals(no(ReviewNo.TOO_OLD, "Codex 0.160.0 is too old for j3, which needs 0.166.0."), whoCanReview(pick, codex, known(version = "0.160.0", check = AgentState(true, null, false, "")), null))
    assertEquals(no(ReviewNo.SIGNED_OUT, "Codex is not signed in."), whoCanReview(pick, codex, known(check = AgentState(true, null, false, "")), null))
    assertEquals(no(ReviewNo.NO_ANSWER, "Codex did not answer."), whoCanReview(pick, codex, known(check = AgentState(true, null, null, "did not answer in time")), null))
    assertEquals(no(ReviewNo.NO_ACP, "Codex has no ACP mode in this version."), whoCanReview(pick, codex, known(check = AgentState(true, null, null, j3.agents.NO_ACP_MODE)), null))
  }

  @Test
  fun `what was not checked is no reason against an agent`() {
    val can = ReviewFit.Can(codex, AgentIdentity("codex"))
    assertEquals(can, whoCanReview(pickOf(codex), codex, null, null), "nobody looked for it yet")
    assertEquals(can, whoCanReview(pickOf(codex), codex, known(found = null, check = null), null))
    assertEquals(can, whoCanReview(pickOf(codex), codex, known(check = null), null), "it was not asked yet")
    assertEquals(can, whoCanReview(pickOf(codex), codex, known(check = AgentState(true, null, null, "")), null), "its sign-in was not checked")
    assertEquals(can, whoCanReview(pickOf(codex), codex, known(check = AgentState(true, null, true, "")), null))
  }

  @Test
  fun `an added agent counts by the modes of its last session, and one whose command was changed has to be picked again`() {
    val agent = mine()
    val pick = pickOf(agent)
    assertEquals(no(ReviewNo.NOT_SEEN, "Start a thread with My agent first. Then j3 knows if it can keep a review read-only."), whoCanReview(pick, agent, null, null))
    for (modes in listOf(emptySet(), setOf(PermissionMode.AUTO, PermissionMode.FULL_ACCESS, PermissionMode.AUTO_ACCEPT_EDITS))) {
      assertEquals(no(ReviewNo.NO_ASKING, "My agent has no mode that asks first, so j3 cannot keep a review read-only."), whoCanReview(pick, agent, null, modes), "$modes")
    }
    for (mode in listOf(PermissionMode.PLAN, PermissionMode.SUPERVISED)) assertEquals(ReviewFit.Can(agent, pick.agent), whoCanReview(pick, agent, null, setOf(mode, PermissionMode.AUTO)), "$mode")
    val edited = mine("y --acp")
    assertEquals(no(ReviewNo.CHANGED, "My agent was changed in Settings after you picked it. Pick it again."), whoCanReview(pick, edited, null, setOf(PermissionMode.PLAN)))
    // The change goes before all that is wrong with the new command, and nothing of a command is kept with the pick.
    assertEquals(ReviewNo.CHANGED, (whoCanReview(pick, edited, null, null) as ReviewFit.No).why)
    assertEquals(false, "--acp" in pick.toString())
  }

  @Test
  fun `Antigravity was seen to ask, and counts by the modes that its last session named`() {
    val agy = AgentDefinitions.all().single { it.id == "antigravity" }
    assertEquals(false, agy.askingUnproven)
    assertTrue(whoCanReview(pickOf(agy), agy, null, setOf(PermissionMode.PLAN, PermissionMode.SUPERVISED)) is ReviewFit.Can)
    assertEquals(ReviewNo.NOT_SEEN, (whoCanReview(pickOf(agy), agy, null, null) as ReviewFit.No).why)
    assertEquals(ReviewNo.NO_ASKING, (whoCanReview(pickOf(agy), agy, null, setOf(PermissionMode.AUTO_ACCEPT_EDITS)) as ReviewFit.No).why)
  }

  @Test
  fun `an agent of the catalogue that nobody saw ask is no reviewer, whatever its session named`() {
    val catalogued = AgentDefinitions.all().filter { it.id in setOf("gemini", "opencode", "copilot") }
    assertEquals(3, catalogued.size)
    for (agent in catalogued) {
      assertEquals(
        ReviewFit.No(ReviewNo.NO_ASKING, "j3 has not tested yet whether ${agent.name} asks before it changes a file, so ${agent.name} cannot review."),
        whoCanReview(pickOf(agent), agent, null, setOf(PermissionMode.PLAN, PermissionMode.SUPERVISED)), agent.id,
      )
      assertEquals(false, keepsToReading(agent, setOf(PermissionMode.PLAN, PermissionMode.SUPERVISED)), agent.id)
    }
    assertEquals(true, keepsToReading(AgentDefinitions.claude, null))
    assertEquals(true, keepsToReading(codex, null))
    assertEquals(null, keepsToReading(mine(), null), "nobody knows yet")
  }

  @Test
  fun `a review runs in Plan where the agent has it by definition, else in the mode that asks`() {
    assertEquals(PermissionMode.PLAN, reviewMode(AgentDefinitions.claude, null))
    assertEquals(PermissionMode.SUPERVISED, reviewMode(codex, null))
    assertEquals(PermissionMode.SUPERVISED, reviewMode(mine(), setOf(PermissionMode.PLAN, PermissionMode.SUPERVISED)))
    assertEquals(PermissionMode.PLAN, reviewMode(mine(), setOf(PermissionMode.PLAN)))
    assertEquals(PermissionMode.SUPERVISED, reviewMode(mine(), null))
  }

  @Test
  fun `a pick is the agent as it is, and a thread that nobody picked for has none`() {
    assertEquals(ReviewerPick(AgentIdentity("codex"), "Codex"), pickOf(codex))
    assertEquals(null, j3.threads.J3Thread("t", "T", "/x", "claude", null, j3.threads.ThreadState.IDLE, null, 0, 0).reviewer)
  }

  @Test
  fun `what an agent is told that asks for its reviewer - in the order of the spec, and never another agent`() {
    val pick = pickOf(codex)
    val thread = j3.threads.J3Thread("t", "T", "/x", "claude", null, j3.threads.ThreadState.WORKING, null, 0, 0, reviewer = pick)
    val review = j3.threads.J3Thread("r", "Review: T", "/x", "codex", null, j3.threads.ThreadState.IDLE, null, 0, 0, reviewOf = ReviewOf("t", "T", ""))
    val can = whoCanReview(pick, codex, known(), null)
    val cannot = whoCanReview(pick, codex, known(check = AgentState(true, null, false, "")), null)
    assertEquals(AskReviewerCheck.InReview, reviewerAskCheck(review.copy(reviewer = pick), can, null))
    assertEquals(AskReviewerCheck.NoReviewer, reviewerAskCheck(thread.copy(reviewer = null), can, review))
    assertEquals(AskReviewerCheck.Cannot(ReviewNo.SIGNED_OUT, "Codex is not signed in."), reviewerAskCheck(thread, cannot, review))
    assertEquals(AskReviewerCheck.AlreadyOpen("r"), reviewerAskCheck(thread, can, review))
    assertEquals(AskReviewerCheck.Ready(codex, AgentIdentity("codex")), reviewerAskCheck(thread, can, null))
    assertEquals(AskReviewerCheck.Cannot(ReviewNo.NO_ANSWER, "Codex did not answer."), reviewerAskCheck(thread, null, null), "nobody looked: that is no yes")
  }
}
