package j3.ui.chat

import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.PermissionChoice
import j3.agents.PlanEntry
import j3.permissions.PermissionMode
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlanBuildTest {
  private fun review(vararg choices: PermissionChoice, resolved: Boolean = false) =
    TranscriptItem.Permission("review-1", "tool-1", "Ready to code?", choices.toList(), resolved = resolved, kind = "switch_mode")
  private fun allow(id: String, once: Boolean = true) = PermissionChoice(id, "label of $id", allows = true, once = once)
  private fun refuse(id: String) = PermissionChoice(id, "label of $id", allows = false)
  private fun draft(state: DraftState = DraftState.OPEN) = PlanDraft(1, "review-1", "1. One\n2. Two", state, 1_000, null)
  private fun plan(draft: PlanDraft?, ticked: Boolean, review: TranscriptItem.Permission? = null, steps: Int = 2) =
    ThreadPlan(draft, null, (1..steps).map { PlanEntry("step $it", false) }, ticked, review)

  private val replayAnswers = arrayOf(allow("exit-plan-default"), allow("exit-plan-accept-edits"), refuse("keep-planning"))

  /** The adapter's answers to "Ready to code?", in the order it sends them: the ones that also clear the context first. */
  private val claudeAnswers = arrayOf(
    allow("exit-plan-clear-bypass"), allow("exit-plan-clear-auto"), allow("exit-plan-clear-accept-edits"),
    allow("exit-plan-bypass"), allow("exit-plan-auto"), allow("exit-plan-accept-edits"), allow("exit-plan-default"), refuse("keep-planning"),
  )

  @Test
  fun `the window is on offer only for a thread that has a plan`() {
    assertFalse(planWindowAvailable(null))
    assertTrue(planWindowAvailable(plan(draft(), ticked = false)))
    // A step list of an agent that is not planning is a plan too.
    assertTrue(planWindowAvailable(plan(null, ticked = true)))
  }

  @Test
  fun `the ways to build are the agent's accepting answers, one for a mode, in the order of the modes`() {
    val replay = buildChoices(review(*replayAnswers), AgentDefinitions.replay, PermissionMode.AUTO)
    assertEquals(listOf(BuildChoice(PermissionMode.SUPERVISED, "exit-plan-default"), BuildChoice(PermissionMode.AUTO_ACCEPT_EDITS, "exit-plan-accept-edits")), replay)
    // Claude's seven: four modes, and never an answer that also empties the context.
    val claude = buildChoices(review(*claudeAnswers), AgentDefinitions.claude, null)
    assertEquals(
      listOf(
        BuildChoice(PermissionMode.SUPERVISED, "exit-plan-default"), BuildChoice(PermissionMode.AUTO_ACCEPT_EDITS, "exit-plan-accept-edits"),
        BuildChoice(PermissionMode.AUTO, "exit-plan-auto"), BuildChoice(PermissionMode.FULL_ACCESS, "exit-plan-bypass"),
      ),
      claude,
    )
    // An answer the agent did not send is no way, and a refusing answer of a known name is none.
    assertEquals(listOf(BuildChoice(PermissionMode.AUTO, "exit-plan-clear-auto")), buildChoices(review(allow("exit-plan-clear-auto"), refuse("exit-plan-default")), AgentDefinitions.claude, null))
    // Codex names no mode: it goes on as before planning, in Supervised when nothing is known from before.
    assertEquals(listOf(BuildChoice(PermissionMode.AUTO_ACCEPT_EDITS, "implement_plan")), buildChoices(review(allow("implement_plan"), refuse("stay")), AgentDefinitions.codex, PermissionMode.AUTO_ACCEPT_EDITS))
    assertEquals(listOf(BuildChoice(PermissionMode.SUPERVISED, "implement_plan")), buildChoices(review(allow("implement_plan"), refuse("stay")), AgentDefinitions.codex, null))
    assertEquals(listOf(BuildChoice(PermissionMode.SUPERVISED, "implement_plan")), buildChoices(review(allow("implement_plan")), AgentDefinitions.codex, PermissionMode.PLAN))
    // An answer nobody knows is no way to build in a mode.
    assertEquals(emptyList<BuildChoice>(), buildChoices(review(allow("go"), refuse("no")), AgentDefinitions.replay, PermissionMode.AUTO))
    assertEquals(emptyList<BuildChoice>(), buildChoices(review(allow("exit-plan-default")), AgentDefinition("custom:x", "X") { error("not started") }, null))
  }

  @Test
  fun `the mode an answer that names none leaves is the one the thread's own rule gives`() {
    // A thread that plans goes back to where it came from; one that does not, as Codex's never does for j3, stays where it is.
    assertEquals(PermissionMode.AUTO, modeAsBefore(PermissionMode.PLAN, PermissionMode.AUTO))
    assertEquals(PermissionMode.SUPERVISED, modeAsBefore(PermissionMode.PLAN, null))
    assertEquals(PermissionMode.SUPERVISED, modeAsBefore(PermissionMode.PLAN, PermissionMode.PLAN))
    assertEquals(PermissionMode.FULL_ACCESS, modeAsBefore(PermissionMode.FULL_ACCESS, null))
    assertEquals(PermissionMode.AUTO, modeAsBefore(PermissionMode.AUTO, PermissionMode.SUPERVISED))
  }

  @Test
  fun `the way shown first is the mode from before, else Accept edits, else the first`() {
    val four = buildChoices(review(*claudeAnswers), AgentDefinitions.claude, null)
    assertEquals(PermissionMode.AUTO, defaultBuild(four, PermissionMode.AUTO)?.mode)
    assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, defaultBuild(four, null)?.mode)
    assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, defaultBuild(four, PermissionMode.PLAN)?.mode)
    val two = listOf(BuildChoice(PermissionMode.SUPERVISED, "a"), BuildChoice(PermissionMode.FULL_ACCESS, "b"))
    assertEquals(BuildChoice(PermissionMode.SUPERVISED, "a"), defaultBuild(two, PermissionMode.AUTO))
    assertNull(defaultBuild(emptyList(), PermissionMode.AUTO))
  }

  @Test
  fun `the foot of the window - a chooser, a plain button, a pointer to the card, or nothing`() {
    val open = review(*replayAnswers)
    assertEquals(
      PlanFoot.Choose(listOf(BuildChoice(PermissionMode.SUPERVISED, "exit-plan-default"), BuildChoice(PermissionMode.AUTO_ACCEPT_EDITS, "exit-plan-accept-edits")), BuildChoice(PermissionMode.AUTO_ACCEPT_EDITS, "exit-plan-accept-edits")),
      planFoot(plan(draft(), ticked = true, review = open), AgentDefinitions.replay, PermissionMode.PLAN, PermissionMode.AUTO_ACCEPT_EDITS),
    )
    // Codex's thread is not in Plan for j3: the one way is the mode it is in.
    assertEquals(
      PlanFoot.Choose(listOf(BuildChoice(PermissionMode.AUTO, "implement_plan")), BuildChoice(PermissionMode.AUTO, "implement_plan")),
      planFoot(plan(draft(), ticked = false, review = review(allow("implement_plan"), refuse("stay"))), AgentDefinitions.codex, PermissionMode.AUTO, null),
    )
    // A custom agent: its accepting answers are in neither map. The button gives the one-time accepting answer, and the line says what follows.
    val custom = AgentDefinition("custom:x", "X") { error("not started") }
    assertEquals(
      PlanFoot.Plain("yes-once", "This agent does not say what its answers allow. After approval the thread asks for everything."),
      planFoot(plan(draft(), ticked = false, review = review(allow("yes-always", once = false), allow("yes-once"), refuse("no"))), custom, PermissionMode.PLAN, null),
    )
    // No one-time accepting answer at all: no button.
    assertEquals(PlanFoot.CardOnly("Answer on the plan card."), planFoot(plan(draft(), ticked = false, review = review(refuse("no"))), custom, PermissionMode.PLAN, null))
    assertEquals(PlanFoot.CardOnly("Answer on the plan card."), planFoot(plan(draft(), ticked = false, review = review(allow("yes-always", once = false))), custom, PermissionMode.PLAN, null))
    // No review waits: the agent only lists steps, the draft is approved, or its request is answered by now.
    assertEquals(PlanFoot.None, planFoot(plan(null, ticked = true), AgentDefinitions.replay, PermissionMode.SUPERVISED, null))
    assertEquals(PlanFoot.None, planFoot(plan(draft(DraftState.APPROVED), ticked = true), AgentDefinitions.replay, PermissionMode.SUPERVISED, null))
    assertEquals(PlanFoot.None, planFoot(plan(draft(), ticked = true, review = review(*replayAnswers, resolved = true)), AgentDefinitions.replay, PermissionMode.PLAN, null))
  }

  @Test
  fun `the note says where the ticks come from, and what becomes of the plan`() {
    val open = review(*replayAnswers)
    assertEquals("Ticks fill in as the agent builds. The plan is saved to docs/plans/ when you approve it.", planNote(plan(draft(), ticked = true, review = open), null))
    assertEquals("This agent reports no steps of its own, so nothing is ticked. The plan is saved to docs/plans/ when you approve it.", planNote(plan(draft(), ticked = false, review = open), null))
    // Approved: where it was saved, after the sentence that applies.
    assertEquals("Ticks fill in as the agent builds. Saved as docs/plans/2026-11-28-drop-files.md.", planNote(plan(draft(DraftState.APPROVED), ticked = true), "docs/plans/2026-11-28-drop-files.md"))
    assertEquals("This agent reports no steps of its own, so nothing is ticked. Saved as docs/plans/a.md.", planNote(plan(draft(DraftState.APPROVED), ticked = false), "docs/plans/a.md"))
    // Approved and not saved: nothing is said of a file.
    assertEquals("Ticks fill in as the agent builds.", planNote(plan(draft(DraftState.APPROVED), ticked = true), null))
    // A step list outside planning.
    assertEquals("Ticks fill in as the agent works.", planNote(plan(null, ticked = true), null))
    // While j3 does not save a plan, the note does not say that it will.
    assertEquals("Ticks fill in as the agent builds.", planNote(plan(draft(), ticked = true, review = open), null, saves = false))
    assertEquals("This agent reports no steps of its own, so nothing is ticked.", planNote(plan(draft(), ticked = false, review = open), null, saves = false))
    // A draft with no steps at all, of either kind.
    assertEquals("This agent reports no steps of its own, so nothing is ticked.", planNote(plan(draft(), ticked = false, review = open, steps = 0), null, saves = false))
  }

  @Test
  fun `a way to build is named as the permissions button names its mode`() {
    assertEquals(listOf("Supervised", "Auto-accept edits", "Auto", "Full access"),
                 listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.AUTO, PermissionMode.FULL_ACCESS).map { buildLabel(BuildChoice(it, "x")) })
  }
}
