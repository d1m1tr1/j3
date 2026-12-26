package j3.ui.chat

import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.permissions.label
import j3.sessions.ModeEntry
import j3.sessions.ShownModes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ComposerBarTest {
  private fun modes(vararg modes: PermissionMode?, selected: Int = 0) = ShownModes(modes.map { ModeEntry(it?.label ?: "Agent's own mode", it) }, selected)
  private val all = modes(PermissionMode.PLAN, PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.AUTO, PermissionMode.FULL_ACCESS, selected = 1)

  @Test
  fun `Plan can be pressed for an agent with a plan mode, and a thread in plan mode can always leave it`() {
    assertEquals(true, planAvailable(all, PermissionMode.SUPERVISED))
    assertEquals(true, planAvailable(all.copy(selected = 0), PermissionMode.PLAN))
    assertEquals(false, planAvailable(modes(PermissionMode.SUPERVISED, PermissionMode.FULL_ACCESS), PermissionMode.SUPERVISED))
    assertEquals(false, planAvailable(modes(null), PermissionMode.SUPERVISED))
    assertEquals(true, planAvailable(modes(PermissionMode.SUPERVISED), PermissionMode.PLAN))
  }

  @Test
  fun `the switch goes to Plan, and back to the mode from before, never to a wider one`() {
    val offered = listOf(PermissionMode.PLAN, PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.AUTO)
    assertEquals(PermissionMode.PLAN, modeAfterToggle(PermissionMode.AUTO, null, offered))
    assertEquals(PermissionMode.AUTO, modeAfterToggle(PermissionMode.PLAN, PermissionMode.AUTO, offered))
    assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, modeAfterToggle(PermissionMode.PLAN, PermissionMode.AUTO_ACCEPT_EDITS, offered))
    // The mode from before is not known, is no longer on offer, or is Plan itself: back to asking for everything.
    assertEquals(PermissionMode.SUPERVISED, modeAfterToggle(PermissionMode.PLAN, null, offered))
    assertEquals(PermissionMode.SUPERVISED, modeAfterToggle(PermissionMode.PLAN, PermissionMode.FULL_ACCESS, offered))
    assertEquals(PermissionMode.SUPERVISED, modeAfterToggle(PermissionMode.PLAN, PermissionMode.PLAN, offered))
    // An agent with no plan mode: the key does nothing.
    assertEquals(PermissionMode.AUTO, modeAfterToggle(PermissionMode.AUTO, null, listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO)))
  }

  @Test
  fun `Shift-Tab presses Plan only when Plan is available and no menu is open`() {
    assertEquals(true, shiftTabToggles(menuOpen = false, planAvailable = true))
    assertEquals(false, shiftTabToggles(menuOpen = true, planAvailable = true))
    assertEquals(false, shiftTabToggles(menuOpen = false, planAvailable = false))
  }

  @Test
  fun `the menu has Plan for an agent with static modes that include it, and not for one without`() {
    val withPlan = j3.agents.AgentDefinition("a", "A", modeIds = mapOf(PermissionMode.PLAN to "plan", PermissionMode.SUPERVISED to "default")) { error("not connected") }
    val shown = j3.sessions.shownModes(withPlan, emptyList(), null, PermissionMode.SUPERVISED)
    val entries = permissionEntries(shown)
    assertEquals(true, entries.entries.any { it.mode == PermissionMode.PLAN })
    assertEquals(true, planAvailable(entries, PermissionMode.SUPERVISED))
    val without = j3.agents.AgentDefinition("b", "B", modeIds = mapOf(PermissionMode.SUPERVISED to "default")) { error("not connected") }
    val none = permissionEntries(j3.sessions.shownModes(without, emptyList(), null, PermissionMode.SUPERVISED))
    assertEquals(false, none.entries.any { it.mode == PermissionMode.PLAN })
    assertEquals(false, shiftTabToggles(menuOpen = false, planAvailable = planAvailable(none, PermissionMode.SUPERVISED)))
  }

  @Test
  fun `an agent that learns its modes has no Plan entry, and Shift-Tab does nothing`() {
    val learning = j3.agents.AgentDefinition("c", "C", learnsModes = true) { error("not connected") }
    val reported = j3.sessions.ReportedModes(mapOf(PermissionMode.SUPERVISED to "default"), mapOf("default" to "Default"), "default")
    for (given in listOf(null, reported)) {
      val shown = permissionEntries(j3.sessions.shownModes(learning, emptyList(), given, PermissionMode.SUPERVISED))
      assertEquals(false, shown.entries.any { it.mode == PermissionMode.PLAN })
      assertEquals(false, shiftTabToggles(menuOpen = false, planAvailable = planAvailable(shown, PermissionMode.SUPERVISED)))
    }
  }

  @Test
  fun `a thread in plan mode whose list holds no Plan still reads Plan, and Shift-Tab and the menu leave it`() {
    val learning = j3.agents.AgentDefinition("c", "C", learnsModes = true) { error("not connected") }
    val shown = permissionEntries(j3.sessions.shownModes(learning, emptyList(), null, PermissionMode.PLAN))
    assertEquals(false, shown.entries.any { it.mode == PermissionMode.PLAN })
    assertEquals("Plan", modeButtonLabel(shown, PermissionMode.PLAN))
    assertEquals(true, shiftTabToggles(menuOpen = false, planAvailable = planAvailable(shown, PermissionMode.PLAN)))
    val offered = shown.entries.mapNotNull { it.mode }
    assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, modeAfterToggle(PermissionMode.PLAN, PermissionMode.AUTO_ACCEPT_EDITS, offered))
    // Another mode of the menu is picked as any mode is, and Plan is left.
    assertEquals(true, PermissionMode.SUPERVISED in offered)
  }

  @Test
  fun `the mode button reads Plan in plan mode, and the label of the mode in force otherwise`() {
    assertEquals("Plan", modeButtonLabel(all.copy(selected = 0), PermissionMode.PLAN))
    assertEquals("Plan", modeButtonLabel(modes(PermissionMode.SUPERVISED, selected = 0), PermissionMode.PLAN))
    assertEquals(PermissionMode.SUPERVISED.label, modeButtonLabel(all, PermissionMode.SUPERVISED))
    assertEquals("Agent's own mode", modeButtonLabel(modes(null, PermissionMode.SUPERVISED, selected = 0), PermissionMode.SUPERVISED))
  }

  @Test
  fun `the round button is Send while idle, Stop with an empty box, and Queue with text`() {
    assertEquals(RoundAction.SEND, roundAction(running = false, hasText = false))
    assertEquals(RoundAction.SEND, roundAction(running = false, hasText = true))
    assertEquals(RoundAction.STOP, roundAction(running = true, hasText = false))
    assertEquals(RoundAction.QUEUE, roundAction(running = true, hasText = true))
  }

  @Test
  fun `the hint says what a message does while a turn runs`() {
    assertEquals("Queue a message. ⌘↵ steers now", composerHint(running = true, mac = true))
    assertEquals("Queue a message. Ctrl+Enter steers now", composerHint(running = true, mac = false))
    assertEquals(listOf("⌘⏎", "Ctrl+Enter", "⌘.", "Ctrl+."), listOf(commandKey("⏎", true), commandKey("⏎", false), commandKey(".", true), commandKey(".", false)))
    assertEquals("Ask for a change.", composerHint(running = false))
  }

  @Test
  fun `the model button says the model and the effort, and the agent when no model is known`() {
    assertEquals("Fable 5.2 · Xhigh", modelButtonLabel("Claude Code", ModelChoice("f", "Fable 5.2"), ModelChoice("x", "Xhigh")))
    assertEquals("Fable 5.2", modelButtonLabel("Claude Code", ModelChoice("f", "Fable 5.2"), null))
    assertEquals("Claude Code", modelButtonLabel("Claude Code", null, null))
    assertEquals("Claude Code", modelButtonLabel("Claude Code", ModelChoice("f", " "), ModelChoice("x", "Xhigh")))
  }

  @Test
  fun `the empty box says what a message does now and what can be typed`() {
    assertEquals("Ask for a change. @ files, / commands", placeholder(running = false, canSteer = false, question = false, commands = true))
    assertEquals("Ask for a change. @ files", placeholder(running = false, canSteer = true, question = false, commands = false))
    assertEquals("Queue a message. ⌘↵ steers now", placeholder(running = true, canSteer = true, question = false, commands = true))
    assertEquals("Queue a message.", placeholder(running = true, canSteer = false, question = false, commands = true))
    assertEquals("Queue a message.", placeholder(running = true, canSteer = false, question = false, commands = false))
    assertEquals("Answer above, or type a message to queue", placeholder(running = true, canSteer = true, question = true, commands = true))
    // Lines of a file go with the next message: the box says what to do with them, as its board does. Not over what a message does while a turn runs.
    assertEquals("Ask about the selection, or for a change", placeholder(running = false, canSteer = false, question = false, commands = true, selection = true))
    assertEquals("Ask about the selection, or for a change", formPlaceholder(commands = false, selection = true))
    assertEquals("Queue a message. ⌘↵ steers now", placeholder(running = true, canSteer = true, question = false, commands = false, selection = true))
    assertEquals("Answer above, or type a message to queue", placeholder(running = false, canSteer = false, question = true, commands = false, selection = true))
    assertEquals("Ask for a change. @ files", formPlaceholder(commands = false))
  }

  @Test
  fun `the empty prompt of the form says what to type, and names the commands only for an agent that lists some`() {
    assertEquals("Ask for a change. @ files, / commands", formPlaceholder(commands = true))
    assertEquals("Ask for a change. @ files", formPlaceholder(commands = false))
  }

  private fun controls(running: Boolean, content: Boolean, canSteer: Boolean = true, canSend: Boolean = !running, missingAgent: Boolean = false) =
    composerControls(running, content, canSend, canSteer, missingAgent)

  @Test
  fun `the round button shows Send, Stop or Queue by state, and the Stop icon button shows only before Queue`() {
    assertEquals(ComposerControls(RoundAction.SEND, roundEnabled = false, steer = null, stop = false), controls(running = false, content = false))
    assertEquals(ComposerControls(RoundAction.SEND, roundEnabled = true, steer = null, stop = false), controls(running = false, content = true))
    // Running with an empty box: the round button is Stop, so there is no second one. Waiting for an approval is a running turn.
    assertEquals(ComposerControls(RoundAction.STOP, roundEnabled = true, steer = false, stop = false), controls(running = true, content = false))
    assertEquals(ComposerControls(RoundAction.QUEUE, roundEnabled = true, steer = true, stop = true), controls(running = true, content = true))
    // An agent that takes no message in the middle of a turn has no Steer.
    assertEquals(ComposerControls(RoundAction.QUEUE, roundEnabled = true, steer = null, stop = true), controls(running = true, content = true, canSteer = false))
    // Nobody would answer: nothing is sent, and a turn that still runs can be stopped.
    assertEquals(ComposerControls(RoundAction.SEND, roundEnabled = false, steer = null, stop = false), controls(running = false, content = true, missingAgent = true))
    assertEquals(ComposerControls(RoundAction.QUEUE, roundEnabled = false, steer = null, stop = true), controls(running = true, content = true, missingAgent = true))
    assertEquals(ComposerControls(RoundAction.STOP, roundEnabled = true, steer = null, stop = false), controls(running = true, content = false, missingAgent = true))
    assertEquals(ComposerControls(RoundAction.SEND, roundEnabled = false, steer = null, stop = false), controls(running = false, content = true, canSend = false))
  }

  @Test
  fun `a note is under the box only while it says something`() {
    assertEquals(emptyList<ComposerNote>(), composerNotes(PermissionMode.AUTO, queued = 0, chips = 0))
    assertEquals(emptyList<ComposerNote>(), composerNotes(PermissionMode.SUPERVISED, queued = 0, chips = 0))
    assertEquals(listOf(ComposerNote("Full access: The agent will not ask before changing files or running commands.", warning = true)), composerNotes(PermissionMode.FULL_ACCESS, queued = 0, chips = 0))
    assertEquals(
      listOf(ComposerNote("Full access: The agent will not ask before changing files or running commands.", warning = true),
             ComposerNote("Pastes over 20 lines become a text chip. Images and copied files become attachments.", warning = false),
             ComposerNote("Quitting or restarting j3 discards queued messages.", warning = true)),
      composerNotes(PermissionMode.FULL_ACCESS, queued = 2, chips = 1),
    )
  }

  @Test
  fun `the tooltip of the permissions button says the mode's warning, or what it lets through`() {
    assertEquals("Permissions: Asks before every edit and command", permissionsTip(modes(PermissionMode.SUPERVISED, PermissionMode.AUTO, selected = 0), PermissionMode.SUPERVISED))
    assertEquals("Permissions: The agent decides for itself what to ask about.", permissionsTip(modes(PermissionMode.SUPERVISED, PermissionMode.AUTO, selected = 1), PermissionMode.AUTO))
    // An agent that is in a mode of its own: j3 does not say of it what the thread's stored mode would say.
    assertEquals("Permissions: the agent is in a mode of its own (Agent's own mode). j3 does not know what it asks about.",
                 permissionsTip(modes(null, PermissionMode.SUPERVISED, selected = 0), PermissionMode.SUPERVISED))
    // In plan mode no line of the list is the one in force: the mode itself is said.
    assertEquals("Permissions: Reads and proposes; changes nothing until you accept", permissionsTip(all.copy(selected = 0), PermissionMode.PLAN))
  }
}
