package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.agents.replay.ReplayShape
import j3.permissions.PermissionMode
import j3.permissions.label
import j3.settings.NewThreadDefaults
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Board `DefaultMode`: the mode of a new thread, and Auto by default. */
class DefaultModeTest {
  private val learning = AgentDefinition("learning", "Antigravity", learnsModes = true) { scope -> ReplayAgent.connect(scope, shape = ReplayShape.NO_MODES) }

  @Test
  fun `P15D - an agent j3 learns at its first session has Supervised, Auto-accept edits and Full access from the first message`() {
    assertEquals(listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.FULL_ACCESS), learning.modes)
    val shown = shownModes(learning, emptyList(), reported = null, stored = PermissionMode.AUTO_ACCEPT_EDITS)
    assertEquals(
      listOf(
        ModeEntry("Supervised", PermissionMode.SUPERVISED), ModeEntry("Auto-accept edits", PermissionMode.AUTO_ACCEPT_EDITS), ModeEntry("Full access", PermissionMode.FULL_ACCESS),
        ModeEntry("Auto", null, note = "Antigravity has not said it reviews its own actions"),
      ),
      shown.entries,
    )
    assertEquals(1, shown.selected)
    // Once a session says the agent has an Auto of its own, Auto can be picked.
    val reported = ReportedModes(mapOf(PermissionMode.SUPERVISED to "default", PermissionMode.AUTO to "auto"), mapOf("default" to "Default", "auto" to "Auto"), "auto")
    val after = shownModes(learning, emptyList(), reported, stored = PermissionMode.AUTO)
    assertEquals(listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.AUTO, PermissionMode.FULL_ACCESS), after.entries.map { it.mode })
    assertEquals(PermissionMode.AUTO, after.entries[after.selected].mode)
  }

  @Test
  fun `P15D - the default is Auto, and an agent without Auto starts in Auto-accept edits`() {
    assertEquals(PermissionMode.AUTO, NewThreadDefaults().permissionMode)
    val learningModes = listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.FULL_ACCESS)
    fun start(chosen: NewThreadDefaults, modes: List<PermissionMode>) =
      j3.ui.chat.newThreadDefaults(emptyList(), null, setOf("replay"), isScratch = { false }, chosen = chosen, modesOf = { modes }).permissionMode
    assertEquals(PermissionMode.AUTO, start(NewThreadDefaults(), PermissionMode.entries))
    assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, start(NewThreadDefaults(), learningModes))
    assertEquals(PermissionMode.SUPERVISED, start(NewThreadDefaults(permissionMode = PermissionMode.FULL_ACCESS, permissionModeChosen = true), listOf(PermissionMode.SUPERVISED)))
    // Start in Plan keeps the chosen mode for after the plan.
    assertEquals(PermissionMode.PLAN, start(NewThreadDefaults(startInPlan = true), PermissionMode.entries))
  }

  @Test
  fun `P15D - settings that never chose a mode get Auto, a mode the user chose stays`() {
    assertEquals(PermissionMode.AUTO, j3.settings.migrated(NewThreadDefaults(permissionMode = PermissionMode.SUPERVISED)).permissionMode, "a Supervised that was never chosen is the old default")
    assertEquals(PermissionMode.SUPERVISED, j3.settings.migrated(NewThreadDefaults(permissionMode = PermissionMode.SUPERVISED, permissionModeChosen = true)).permissionMode)
    assertEquals(PermissionMode.FULL_ACCESS, j3.settings.migrated(NewThreadDefaults(permissionMode = PermissionMode.FULL_ACCESS)).permissionMode, "anything but the old default was chosen")
    assertEquals(listOf("Supervised", "Auto-accept edits", "Auto", "Full access"), j3.settings.DEFAULT_MODE_TABS.map { it.label })
    assertEquals("Where the agent has no Auto of its own, a new thread starts in Auto-accept edits.", j3.settings.DEFAULT_MODE_NOTE)
  }

  @Test
  fun `P15D - Full access and Auto-accept edits are j3's own answers for such an agent - the turn runs and j3 answers`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "learning", null, "Shape").id
      store.update(id) { it.copy(permissionMode = PermissionMode.FULL_ACCESS) }
      val session = ThreadSession(id, store, learning, background)
      session.send("showcase")
      val errors = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().filter { it.isError }.map { it.text }
      assertEquals(emptyList<String>(), errors)
      assertEquals(PermissionMode.FULL_ACCESS, store.get(id)?.permissionMode)
      val asked = store.transcript(id).filterIsInstance<TranscriptItem.Permission>()
      assertTrue(asked.isNotEmpty() && asked.all { it.automatic }, "j3 answered for the user: ${asked.map { it.automatic }}")
      assertEquals(ThreadState.IDLE, store.get(id)?.state)
      // Picked before the first message: taken.
      val other = store.create("/tmp", "learning", null, "Shape").id
      val second = ThreadSession(other, store, learning, background)
      second.selectPermissionMode(PermissionMode.AUTO_ACCEPT_EDITS)
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, store.get(other)?.permissionMode)
    }
  }

  @Test
  fun `shownModes offers Plan only when a session reported it`() {
    val withPlan = ReportedModes(
      mapOf(
        PermissionMode.SUPERVISED to "default",
        PermissionMode.AUTO_ACCEPT_EDITS to "accept-edits",
        PermissionMode.AUTO to "auto",
        PermissionMode.PLAN to "plan",
      ),
      mapOf("default" to "Default", "accept-edits" to "Accept edits", "auto" to "Auto", "plan" to "Plan"),
      current = "plan",
    )
    val shown = shownModes(learning, learning.modes, withPlan, PermissionMode.PLAN)
    assertTrue(shown.entries.any { it.mode == PermissionMode.PLAN })
    assertEquals(PermissionMode.PLAN, shown.entries[shown.selected].mode)

    val withoutPlan = ReportedModes(
      mapOf(PermissionMode.SUPERVISED to "default"),
      mapOf("default" to "Default"),
      current = "default",
    )
    val hidden = shownModes(learning, learning.modes, withoutPlan, PermissionMode.SUPERVISED)
    assertTrue(hidden.entries.none { it.mode == PermissionMode.PLAN })
  }
}
