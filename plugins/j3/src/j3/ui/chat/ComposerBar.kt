package j3.ui.chat

import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.permissions.description
import j3.permissions.label
import j3.permissions.warning
import j3.sessions.ShownModes

/**
 * Whether Plan is on, for the switch `Normal | Plan`. Null when there is no switch: the agent offers no plan mode
 * and the thread is not in one. Plan is the permission mode [PermissionMode.PLAN], not a setting of its own.
 */
fun planSwitch(modes: ShownModes, current: PermissionMode): Boolean? =
  if (current == PermissionMode.PLAN) true else if (modes.entries.any { it.mode == PermissionMode.PLAN }) false else null

/**
 * The mode after the switch was pressed. Into Plan when the agent offers it ([offered]); else nothing changes. Out
 * of Plan to the mode the thread had before ([beforePlan]) when it is still offered, and to Supervised when it is
 * not known or not offered: never to a mode wider than the one from before.
 */
fun modeAfterToggle(current: PermissionMode, beforePlan: PermissionMode?, offered: List<PermissionMode>): PermissionMode = when {
  current != PermissionMode.PLAN -> if (PermissionMode.PLAN in offered) PermissionMode.PLAN else current
  beforePlan != null && beforePlan != PermissionMode.PLAN && beforePlan in offered -> beforePlan
  else -> PermissionMode.SUPERVISED
}

/** Whether Shift+Tab in the box presses the switch: there is one ([switch] is not null), and no menu is open, where Tab picks. */
fun shiftTabToggles(menuOpen: Boolean, switch: Boolean?): Boolean = !menuOpen && switch != null

/** The modes of the permissions button: [modes] without Plan, which the switch is for. In plan mode none of them is marked (-1). */
fun permissionEntries(modes: ShownModes): ShownModes {
  val kept = modes.entries.withIndex().filter { it.value.mode != PermissionMode.PLAN }
  return ShownModes(kept.map { it.value }, kept.indexOfFirst { it.index == modes.selected })
}

/** `Fable 5.2 · Xhigh`, `Fable 5.2`; the agent's name when no model is known. */
fun modelButtonLabel(agent: String, model: ModelChoice?, effort: ModelChoice?): String {
  val name = model?.label?.takeIf { it.isNotBlank() } ?: return agent
  return listOfNotNull(name, effort?.label?.takeIf { it.isNotBlank() }).joinToString(" · ")
}

/**
 * What the empty box says: what a message does now, and what can be typed. `/ commands` only for an agent that
 * offers some ([commands]), `$ skills` only for an agent whose skills j3 can read ([skills]). With a question open,
 * what is typed is a message of its own, which waits.
 */
fun placeholder(running: Boolean, canSteer: Boolean, question: Boolean, commands: Boolean, selection: Boolean = false, skills: Boolean = false): String {
  if (question) return "Answer above, or type a message to queue"
  // Lines of a file go with the message: the box says what to do with them. While a turn runs, what a message does comes first.
  if (selection && !running) return SELECTION_PLACEHOLDER
  val does = if (!running) "Ask for a change." else if (canSteer) "Steer or queue." else "Queue."
  return "$does @ files" + (if (skills) ", $ skills" else "") + if (commands) ", / commands" else ""
}

/**
 * What the empty box of a thread says: [placeholder], and while a question of one field that takes free text waits,
 * that the box answers it ([ownWordsPlaceholder]).
 */
fun boxPlaceholder(state: ChatState, selection: Boolean): String {
  val asked = state.question
  val own = asked != null && state.takesAnswers && answerButtons(state.permissionMode, state.modeBeforePlan, asked.fields.singleOrNull(), asked.fields.size).ownWords
  return if (own) ownWordsPlaceholder(state.permissionMode == j3.permissions.PermissionMode.PLAN)
         else placeholder(state.running, state.canSteer, asked != null, state.commands.isNotEmpty(), selection, state.skillsReader)
}

/** What the empty prompt of the form of a new thread says. `/ commands` only for an agent that lists some ([commands]). */
fun formPlaceholder(commands: Boolean, selection: Boolean = false, skills: Boolean = false): String =
  placeholder(running = false, canSteer = false, question = false, commands = commands, selection = selection, skills = skills)

/** What the empty box says while a selection of a file goes with the next message. */
const val SELECTION_PLACEHOLDER = "Ask about the selection, or for a change"

/** The one main button of the composer's row. */
enum class MainButton { SEND, QUEUE }

/**
 * What the right end of the composer's row has. One main button: [MainButton.SEND] while nothing runs,
 * [MainButton.QUEUE] while a turn runs, which is also what Enter does. [steer] is null when there is no Steer, else
 * whether it can be pressed. [stop] is there while a turn runs.
 */
data class ComposerControls(val main: MainButton, val mainEnabled: Boolean, val steer: Boolean?, val stop: Boolean)

/**
 * [ComposerControls] for a box that holds something to send or not ([content]: text, a chip or a review comment).
 * An empty box sends nothing, so its buttons are dim. A thread whose agent is gone ([missingAgent]) sends nothing.
 * A turn that waits for an approval is a turn that runs.
 */
fun composerControls(running: Boolean, content: Boolean, canSend: Boolean, canSteer: Boolean, missingAgent: Boolean): ComposerControls = ComposerControls(
  main = if (running) MainButton.QUEUE else MainButton.SEND,
  mainEnabled = content && !missingAgent && (running || canSend),
  steer = if (running && canSteer && !missingAgent) content else null,
  stop = running,
)

/** A line under the composer's box. */
data class ComposerNote(val text: String, val warning: Boolean)

/**
 * The lines under the box. Each is there only while it says something now: the warning of Full access for as long
 * as that mode is on, what a paste becomes while the box holds a chip, and that queued messages are not kept while
 * something is queued.
 */
fun composerNotes(mode: PermissionMode, queued: Int, chips: Int): List<ComposerNote> = listOfNotNull(
  mode.takeIf { it == PermissionMode.FULL_ACCESS }?.let { ComposerNote("${it.label}: ${it.warning}", warning = true) },
  ComposerNote(PASTE_HINT, warning = false).takeIf { chips > 0 },
  ComposerNote("Queued messages are not saved if j3 is closed.", warning = false).takeIf { queued > 0 },
)

/**
 * The tooltip of the permissions button: the warning of the mode in force, or what it lets through. An agent that is
 * in a mode of its own, which the list shows as a line that cannot be picked, is said to be: what the thread's
 * stored [mode] would say is not known to hold for it.
 */
fun permissionsTip(modes: ShownModes, mode: PermissionMode): String {
  val inForce = modes.entries.getOrNull(modes.selected)
  if (inForce != null && inForce.mode == null) return "Permissions: the agent is in a mode of its own (${inForce.label}). j3 does not know what it asks about."
  val said = inForce?.mode?.takeIf { mode != PermissionMode.PLAN } ?: mode
  return "Permissions: ${said.warning ?: said.description}"
}

/** Whether the box is so narrow, at [widthDp] wide, that the switch is drawn as one word: every control then keeps its place. */
fun composerCompact(widthDp: Int): Boolean = widthDp < COMPACT_BELOW

private const val COMPACT_BELOW = 420
