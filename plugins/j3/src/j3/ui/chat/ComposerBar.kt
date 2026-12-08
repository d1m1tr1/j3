package j3.ui.chat

import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.permissions.description
import j3.permissions.label
import j3.permissions.warning
import j3.sessions.ModeEntry
import j3.sessions.ReportedModes
import j3.sessions.ShownModes

/**
 * Whether Plan can be pressed, from the menu or with Shift+Tab. The agent offers it, or the thread is in plan mode
 * already and so can leave it. Plan is the permission mode [PermissionMode.PLAN], not a setting of its own.
 */
fun planAvailable(modes: ShownModes, current: PermissionMode): Boolean =
  current == PermissionMode.PLAN || modes.entries.any { it.mode == PermissionMode.PLAN }

/**
 * The mode after Plan was toggled. Into Plan when the agent offers it ([offered]); else nothing changes. Out
 * of Plan to the mode the thread had before ([beforePlan]) when it is still offered, and to Supervised when it is
 * not known or not offered: never to a mode wider than the one from before.
 */
fun modeAfterToggle(current: PermissionMode, beforePlan: PermissionMode?, offered: List<PermissionMode>): PermissionMode = when {
  current != PermissionMode.PLAN -> if (PermissionMode.PLAN in offered) PermissionMode.PLAN else current
  beforePlan != null && beforePlan != PermissionMode.PLAN && beforePlan in offered -> beforePlan
  else -> PermissionMode.SUPERVISED
}

/** Whether Shift+Tab in the box toggles Plan: Plan is [planAvailable], and no menu is open, where Tab picks. */
fun shiftTabToggles(menuOpen: Boolean, planAvailable: Boolean): Boolean = !menuOpen && planAvailable

/**
 * The modes of the mode menu: [modes] with Plan in it. An agent that [reported] a plan mode of its own in its
 * session has Plan, though [shownModes] leaves Plan out for it. Plan then comes first, in the place of the line that
 * only says where the agent is when the thread [current]ly plans. Before the session says so, Plan is not added.
 */
fun permissionEntries(modes: ShownModes, reported: ReportedModes?, current: PermissionMode): ShownModes {
  if (reported == null || PermissionMode.PLAN !in reported.ids || modes.entries.any { it.mode == PermissionMode.PLAN }) return modes
  val plan = ModeEntry(PermissionMode.PLAN.label, PermissionMode.PLAN)
  val lead = modes.entries.firstOrNull()?.takeIf { it.mode == null }
  if (lead == null) return ShownModes(listOf(plan) + modes.entries, if (current == PermissionMode.PLAN) 0 else modes.selected + 1)
  // The line that says where the agent is stays unless it is in Plan: then Plan is the mode in force.
  if (current == PermissionMode.PLAN && modes.selected == 0) return ShownModes(listOf(plan) + modes.entries.drop(1), 0)
  return ShownModes(listOf(lead, plan) + modes.entries.drop(1), modes.selected.let { if (it == 0) 0 else it + 1 })
}

/** The label of the mode button: `Plan` in plan mode, else the label of the mode in force in [modes]. */
fun modeButtonLabel(modes: ShownModes, current: PermissionMode): String =
  if (current == PermissionMode.PLAN) PermissionMode.PLAN.label else modes.entries.getOrNull(modes.selected)?.label ?: current.label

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
  // While a turn runs, the box says only what a message does.
  if (running) return if (canSteer) composerHint(running = true) else QUEUE_HINT
  return "${composerHint(running = false)} @ files" + (if (skills) ", $ skills" else "") + if (commands) ", / commands" else ""
}

/** The first words of the empty box: while a turn is [running] a message queues, and the key for Steer is named. */
fun composerHint(running: Boolean): String = if (running) "Queue a message. ⌘↵ steers now" else "Ask for a change."

private const val QUEUE_HINT = "Queue a message."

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

/** What the round button of the composer's row does. */
enum class RoundAction { SEND, STOP, QUEUE }

/**
 * The round button: [RoundAction.SEND] while nothing [running]. While a turn runs it is [RoundAction.STOP] for an
 * empty box and [RoundAction.QUEUE] when the box [hasText]. Queue is also what Enter does.
 */
fun roundAction(running: Boolean, hasText: Boolean): RoundAction = when {
  !running -> RoundAction.SEND
  hasText -> RoundAction.QUEUE
  else -> RoundAction.STOP
}

/**
 * What the right end of the composer's row has. The [round] button and whether it can be pressed ([roundEnabled]).
 * [steer] is null when there is no Steer, else whether it can be pressed. [stop] is the Stop icon button before
 * Queue: Stop is the round button itself when the box is empty.
 */
data class ComposerControls(val round: RoundAction, val roundEnabled: Boolean, val steer: Boolean?, val stop: Boolean)

/**
 * [ComposerControls] for a box that holds something to send or not ([content]: text, a chip or a review comment).
 * An empty box sends nothing, so Send and Queue are dim. A thread whose agent is gone ([missingAgent]) sends nothing.
 * A turn that waits for an approval is a turn that runs.
 */
fun composerControls(running: Boolean, content: Boolean, canSend: Boolean, canSteer: Boolean, missingAgent: Boolean): ComposerControls {
  val round = roundAction(running, content)
  return ComposerControls(
    round = round,
    roundEnabled = if (round == RoundAction.STOP) true else content && !missingAgent && (running || canSend),
    steer = if (running && canSteer && !missingAgent) content else null,
    stop = round == RoundAction.QUEUE,
  )
}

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
