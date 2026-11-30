package j3.ui.windows

import j3.agents.AgentDefinitions
import j3.agents.PermissionChoice
import j3.agents.PlanEntry
import j3.agents.ToolStatus
import j3.permissions.PermissionMode
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.ui.chat.BuildChoice
import j3.ui.chat.PlanFoot
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PlanWindowTest {
  private val approve = PermissionChoice("exit-plan-default", "Yes, approve edits by hand", allows = true, once = true)
  private val edits = PermissionChoice("exit-plan-accept-edits", "Yes, and accept edits", allows = true, once = true)
  private val keep = PermissionChoice("keep-planning", "Keep planning", allows = false, once = true)
  private fun review(chosen: String? = null, resolved: Boolean = false): List<TranscriptItem> = listOf(
    TranscriptItem.ToolCall("tool-1", "Ready to code?", "switch_mode", ToolStatus.PENDING, output = "## Plan: drop files\n\n1. One\n2. Two", startedAt = 1_000),
    TranscriptItem.Permission("review-1", "tool-1", "Ready to code?", listOf(approve, edits, keep), chosen, resolved, kind = "switch_mode"),
  )
  private val user = TranscriptItem.UserMessage("u1", "plan it")
  private val steps = TranscriptItem.Plan("t1-plan", listOf(PlanEntry("TransferHandler on the composer", true), PlanEntry("Route through `attach()`", false)))

  @Test
  fun `the window holds the plan of the thread in front, and nothing with no thread or no plan`() = withTempHome {
    val store = ThreadStore()
    val made = store.create("/repo", AgentDefinitions.replay.id, null, "Drop files")
    store.update(made.id) { it.copy(permissionMode = PermissionMode.PLAN, modeBeforePlan = PermissionMode.AUTO_ACCEPT_EDITS) }
    val thread = store.get(made.id)!!
    // No thread in front; a thread that has no plan.
    assertNull(planFront(null, listOf(user) + review(), AgentDefinitions.replay))
    assertNull(planFront(thread, listOf(user), AgentDefinitions.replay))
    // An open review with the agent's own steps: the header counts them, and the foot offers the agent's ways, the mode from before first.
    val front = planFront(thread, listOf(user, steps) + review(), AgentDefinitions.replay)!!
    assertEquals(thread.id to "draft 1 · 1 of 2", front.threadId to front.header)
    assertEquals("Ticks fill in as the agent builds.", front.note)
    assertEquals(
      PlanFoot.Choose(listOf(BuildChoice(PermissionMode.SUPERVISED, "exit-plan-default"), BuildChoice(PermissionMode.AUTO_ACCEPT_EDITS, "exit-plan-accept-edits")), BuildChoice(PermissionMode.AUTO_ACCEPT_EDITS, "exit-plan-accept-edits")),
      front.foot,
    )
    // Steps read from the text: nothing is ticked, and the note says why.
    val fromText = planFront(thread, listOf(user) + review(), AgentDefinitions.replay)!!
    assertEquals("draft 1 · 0 of 2" to "This agent reports no steps of its own, so nothing is ticked.", fromText.header to fromText.note)
    // Approved: the steps stay, the foot goes.
    val approved = planFront(thread, listOf(user, steps) + review("exit-plan-default", resolved = true), AgentDefinitions.replay)!!
    assertEquals(PlanFoot.None to "draft 1 · 1 of 2", approved.foot to approved.header)
    // A review that a rewind cut is no plan: the window is not on its stripe.
    assertNull(planFront(thread, listOf(user) + review() + TranscriptItem.Cut("cut-1", "u1", 9_000), AgentDefinitions.replay))
    // A step list alone, of an agent that is not planning: no draft, no foot.
    val working = planFront(thread.copy(permissionMode = PermissionMode.SUPERVISED, modeBeforePlan = null), listOf(user, steps), AgentDefinitions.replay)!!
    assertEquals(Triple("1 of 2", "Ticks fill in as the agent works.", PlanFoot.None), Triple(working.header, working.note, working.foot))
    // An agent j3 has no definition of says nothing about its answers.
    assertEquals(PlanFoot.Plain("exit-plan-default", "This agent does not say what its answers allow. After approval the thread asks for everything."), planFront(thread, listOf(user) + review(), null)!!.foot)
  }

  @Test
  fun `the path in the note is in the font of code, and the full stop after it is not`() {
    fun mono(note: String) = noteText(note).let { text -> text.spanStyles.map { text.text.substring(it.start, it.end) } }
    assertEquals(listOf("docs/plans/"), mono("Ticks fill in as the agent builds. The plan is saved to docs/plans/ when you approve it."))
    assertEquals(listOf("docs/plans/2026-11-28-drop-files.md"), mono("Ticks fill in as the agent builds. Saved as docs/plans/2026-11-28-drop-files.md."))
    assertEquals(emptyList<String>(), mono("Ticks fill in as the agent works."))
    assertEquals("Saved as docs/plans/a.md.", noteText("Saved as docs/plans/a.md.").text)
  }

  @Test
  fun `what the window holds is shown, and can be approved, only for the thread whose tab is in front`() = withTempHome {
    val store = ThreadStore()
    val thread = store.create("/repo", AgentDefinitions.replay.id, null, "Drop files").let { made -> store.update(made.id) { it.copy(permissionMode = PermissionMode.PLAN) }; store.get(made.id)!! }
    val held = planFront(thread, listOf(user) + review(), AgentDefinitions.replay)!!
    assertEquals(held, frontFor(thread.id, held))
    // Another thread came to the front, a file, or nothing: what was read for the thread before is not this one's, also for the moment before the new one is read.
    assertNull(frontFor("another-thread", held))
    assertNull(frontFor(null, held))
    assertNull(frontFor(thread.id, null))
  }
}
