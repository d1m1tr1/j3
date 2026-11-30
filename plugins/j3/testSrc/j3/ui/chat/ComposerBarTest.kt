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
  fun `the switch is there for an agent with a plan mode and says whether Plan is on, and an agent without one has no switch`() {
    assertEquals(false, planSwitch(all, PermissionMode.SUPERVISED))
    assertEquals(true, planSwitch(all.copy(selected = 0), PermissionMode.PLAN))
    assertNull(planSwitch(modes(PermissionMode.SUPERVISED, PermissionMode.FULL_ACCESS), PermissionMode.SUPERVISED))
    assertNull(planSwitch(modes(null), PermissionMode.SUPERVISED))
    // A thread that is in plan mode can always leave it.
    assertEquals(true, planSwitch(modes(PermissionMode.SUPERVISED), PermissionMode.PLAN))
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
  fun `Shift-Tab is for the switch only when there is one and no menu is open`() {
    assertEquals(true, shiftTabToggles(menuOpen = false, switch = false))
    assertEquals(true, shiftTabToggles(menuOpen = false, switch = true))
    assertEquals(false, shiftTabToggles(menuOpen = true, switch = false))
    assertEquals(false, shiftTabToggles(menuOpen = false, switch = null))
  }

  @Test
  fun `the permissions button lists the modes without Plan, and the mode in force stays the one that is marked`() {
    assertEquals(modes(PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.AUTO, PermissionMode.FULL_ACCESS, selected = 0), permissionEntries(all))
    assertEquals(3, permissionEntries(all.copy(selected = 4)).selected)
    // In plan mode none of them is in force.
    assertEquals(-1, permissionEntries(all.copy(selected = 0)).selected)
    // The line that only says where the agent is stays.
    assertEquals(modes(null, PermissionMode.SUPERVISED, selected = 0), permissionEntries(modes(null, PermissionMode.SUPERVISED, selected = 0)))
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
    assertEquals("Steer or queue. @ files, / commands", placeholder(running = true, canSteer = true, question = false, commands = true))
    assertEquals("Queue. @ files, / commands", placeholder(running = true, canSteer = false, question = false, commands = true))
    assertEquals("Queue. @ files", placeholder(running = true, canSteer = false, question = false, commands = false))
    assertEquals("Answer above, or type a message to queue", placeholder(running = true, canSteer = true, question = true, commands = true))
    // Lines of a file go with the next message: the box says what to do with them, as its board does. Not over what a message does while a turn runs.
    assertEquals("Ask about the selection, or for a change", placeholder(running = false, canSteer = false, question = false, commands = true, selection = true))
    assertEquals("Ask about the selection, or for a change", formPlaceholder(commands = false, selection = true))
    assertEquals("Steer or queue. @ files", placeholder(running = true, canSteer = true, question = false, commands = false, selection = true))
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
  fun `the row has one main button - Send while nothing runs, Queue while a turn runs, dim with an empty box`() {
    // Idle and empty, idle with text.
    assertEquals(ComposerControls(MainButton.SEND, mainEnabled = false, steer = null, stop = false), controls(running = false, content = false))
    assertEquals(ComposerControls(MainButton.SEND, mainEnabled = true, steer = null, stop = false), controls(running = false, content = true))
    // Running, running with text. Waiting for an approval is a running turn.
    assertEquals(ComposerControls(MainButton.QUEUE, mainEnabled = false, steer = false, stop = true), controls(running = true, content = false))
    assertEquals(ComposerControls(MainButton.QUEUE, mainEnabled = true, steer = true, stop = true), controls(running = true, content = true))
    // An agent that takes no message in the middle of a turn has no Steer.
    assertEquals(ComposerControls(MainButton.QUEUE, mainEnabled = true, steer = null, stop = true), controls(running = true, content = true, canSteer = false))
    // Nobody would answer: nothing is sent, and a turn that still runs can be stopped.
    assertEquals(ComposerControls(MainButton.SEND, mainEnabled = false, steer = null, stop = false), controls(running = false, content = true, missingAgent = true))
    assertEquals(ComposerControls(MainButton.QUEUE, mainEnabled = false, steer = null, stop = true), controls(running = true, content = true, missingAgent = true))
    assertEquals(ComposerControls(MainButton.SEND, mainEnabled = false, steer = null, stop = false), controls(running = false, content = true, canSend = false))
  }

  @Test
  fun `a note is under the box only while it says something`() {
    assertEquals(emptyList<ComposerNote>(), composerNotes(PermissionMode.AUTO, queued = 0, chips = 0))
    assertEquals(emptyList<ComposerNote>(), composerNotes(PermissionMode.SUPERVISED, queued = 0, chips = 0))
    assertEquals(listOf(ComposerNote("Full access: The agent will not ask before changing files or running commands.", warning = true)), composerNotes(PermissionMode.FULL_ACCESS, queued = 0, chips = 0))
    assertEquals(
      listOf(ComposerNote("Full access: The agent will not ask before changing files or running commands.", warning = true),
             ComposerNote("Pastes over 20 lines become a text chip. Images and copied files become attachments.", warning = false),
             ComposerNote("Queued messages are not saved if j3 is closed.", warning = false)),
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

  @Test
  fun `in a very narrow box the switch is one word, so that every control keeps its place`() {
    assertEquals(false, composerCompact(widthDp = 705))
    assertEquals(false, composerCompact(widthDp = 420))
    assertEquals(true, composerCompact(widthDp = 419))
    assertEquals(true, composerCompact(widthDp = 200))
  }
}
