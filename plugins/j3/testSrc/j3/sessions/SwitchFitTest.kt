package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.permissions.PermissionMode
import j3.threads.J3Thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Which agent can take a thread over, and in which mode (rulings 7 and 15 of #82). */
class SwitchFitTest {
  private fun thread(mode: PermissionMode, review: Boolean = false) = J3Thread(
    "id", "Totals", "/repo", "claude", null, sessionId = null, createdAt = 0, updatedAt = 0, permissionMode = mode,
    reviewOf = if (review) j3.review.ReviewOf("reviewed", "Totals", "") else null,
  )
  private val claude = AgentDefinitions.claude
  private val codex = AgentDefinitions.codex
  private val own = AgentDefinition("custom:mine", "My agent", learnsModes = true) { error("not started") }
  private val openCode = AgentDefinition("opencode", "OpenCode", learnsModes = true) { error("not started") }

  @Test
  fun `Plan needs a Plan mode`() {
    assertEquals(SwitchFit.Refused("Codex has no Plan mode. Leave Plan to switch."), switchFit(thread(PermissionMode.PLAN), codex, null))
    assertEquals(SwitchFit.Refused("My agent has no Plan mode. Leave Plan to switch."), switchFit(thread(PermissionMode.PLAN), own, setOf(PermissionMode.SUPERVISED)))
    assertEquals(SwitchFit.Refused("My agent has no Plan mode. Leave Plan to switch."), switchFit(thread(PermissionMode.PLAN), own, null))
    assertEquals(SwitchFit.Fits(PermissionMode.PLAN), switchFit(thread(PermissionMode.PLAN), own, setOf(PermissionMode.PLAN)))
    assertEquals(SwitchFit.Fits(PermissionMode.PLAN), switchFit(thread(PermissionMode.PLAN), claude, null))
    // Also in a review: the Plan mode of the agent is what keeps it.
    assertEquals(SwitchFit.Fits(PermissionMode.PLAN), switchFit(thread(PermissionMode.PLAN, review = true), claude, null))
    assertEquals(SwitchFit.Refused("Codex has no Plan mode. Leave Plan to switch."), switchFit(thread(PermissionMode.PLAN, review = true), codex, null))
  }

  @Test
  fun `a read-only review needs an agent with a mode of its own that asks first`() {
    val review = thread(PermissionMode.SUPERVISED, review = true)
    val no = SwitchFit.Refused("This review is read-only. j3 cannot make My agent keep that.")
    assertEquals(SwitchFit.Fits(PermissionMode.SUPERVISED), switchFit(review, codex, null))
    // What j3 knows nothing of is not something it has.
    assertEquals(no, switchFit(review, own, null))
    assertEquals(no, switchFit(review, own, emptySet()))
    assertEquals(no, switchFit(review, own, setOf(PermissionMode.FULL_ACCESS)))
    assertEquals(SwitchFit.Fits(PermissionMode.SUPERVISED), switchFit(review, own, setOf(PermissionMode.SUPERVISED)))
  }

  @Test
  fun `an added agent that j3 knows nothing of may take a Supervised thread, and a built-in one without an asking mode may not`() {
    for (known in listOf(null, emptySet(), setOf(PermissionMode.FULL_ACCESS))) assertEquals(SwitchFit.Fits(PermissionMode.SUPERVISED), switchFit(thread(PermissionMode.SUPERVISED), own, known))
    val free = AgentDefinition("free", "Free", modeIds = mapOf(PermissionMode.FULL_ACCESS to "all")) { error("not started") }
    assertEquals(SwitchFit.Refused("Free has no mode that asks first."), switchFit(thread(PermissionMode.SUPERVISED), free, null))
    assertEquals(SwitchFit.Refused("Free has no mode that asks first."), switchFit(thread(PermissionMode.AUTO), free, null))
  }

  @Test
  fun `Auto becomes Supervised, with the words of the Mode row`() {
    assertEquals(SwitchFit.Fits(PermissionMode.SUPERVISED, "Auto becomes Supervised. OpenCode has no Auto."), switchFit(thread(PermissionMode.AUTO), openCode, null))
    assertEquals(SwitchFit.Fits(PermissionMode.AUTO), switchFit(thread(PermissionMode.AUTO), codex, null))
  }

  @Test
  fun `no mode ever becomes a looser one, and a mode that both have stays`() {
    val known = listOf(null, emptySet(), PermissionMode.entries.toSet())
    for (mode in PermissionMode.entries) for (review in listOf(false, true)) for (to in AgentDefinitions.all() + own + openCode) for (seen in known) {
      val fit = switchFit(thread(mode, review), to, seen)
      if (fit !is SwitchFit.Fits) continue
      assertTrue(fit.mode <= mode, "$mode became ${fit.mode} for ${to.name}")
      // A review has the modes Plan and Supervised only.
      if (!review) assertEquals(fit.mode == mode, fit.note == null, "$mode for ${to.name}: $fit")
      if (!review && mode in to.modes) assertEquals(mode, fit.mode)
    }
  }
}
