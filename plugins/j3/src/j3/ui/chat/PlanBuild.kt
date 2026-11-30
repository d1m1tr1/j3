package j3.ui.chat

import j3.agents.AgentDefinition
import j3.permissions.PermissionMode
import j3.permissions.label
import j3.threads.TranscriptItem

/** Whether the Plan window has something to show for the thread in front: only for a thread that has a [plan]. */
fun planWindowAvailable(plan: ThreadPlan?): Boolean = plan != null

/** One way to approve a plan from the Plan window: the agent's own answer [choiceId], and the [mode] the thread is in after it. */
data class BuildChoice(val mode: PermissionMode, val choiceId: String)

/**
 * The mode an accepting answer that names none leaves a thread in, which is in [mode] and came to planning from
 * [modeBeforePlan]: the rule the thread itself goes by when the answer is given. A thread that plans goes back to
 * where it came from, Supervised when that is not known. One that is not in Plan mode for j3 stays where it is.
 */
fun modeAsBefore(mode: PermissionMode, modeBeforePlan: PermissionMode?): PermissionMode =
  if (mode != PermissionMode.PLAN) mode else modeBeforePlan?.takeIf { it != PermissionMode.PLAN } ?: PermissionMode.SUPERVISED

/**
 * The ways to approve [review] with a known mode afterwards: for each accepting answer the agent sent, the mode
 * [agent] says it leaves ([AgentDefinition.planOptionModes]), or, for an answer that means "as before"
 * ([AgentDefinition.planOptionsAsBefore]), [modeBefore], Supervised when there is none. One way for a mode: of two
 * answers the one the agent's definition names first, so never one that also empties the context while a plain one
 * is offered. In the order of the modes. An answer that is in neither list is no way: nobody knows what it allows.
 */
fun buildChoices(review: TranscriptItem.Permission, agent: AgentDefinition, modeBefore: PermissionMode?): List<BuildChoice> {
  val accepting = review.choices.filter { it.allows }.map { it.id }.toSet()
  val ways = LinkedHashMap<PermissionMode, String>()
  for ((id, mode) in agent.planOptionModes) if (id in accepting) ways.putIfAbsent(mode, id)
  val before = modeBefore?.takeIf { it != PermissionMode.PLAN } ?: PermissionMode.SUPERVISED
  for (id in review.choices.map { it.id }) if (id in accepting && id in agent.planOptionsAsBefore) ways.putIfAbsent(before, id)
  return PermissionMode.entries.mapNotNull { mode -> ways[mode]?.let { BuildChoice(mode, it) } }
}

/**
 * What the Plan window says for a way to build: the words the permissions button has for that mode, `Auto-accept edits`
 * and not the `Accept edits` of the older board. One mode has one name in j3.
 */
fun buildLabel(choice: BuildChoice): String = choice.mode.label

/** The way that is shown first: the mode from before when it is on offer, else Accept edits, else the first. */
fun defaultBuild(choices: List<BuildChoice>, modeBefore: PermissionMode?): BuildChoice? =
  choices.firstOrNull { it.mode == modeBefore } ?: choices.firstOrNull { it.mode == PermissionMode.AUTO_ACCEPT_EDITS } ?: choices.firstOrNull()

/** The foot of the Plan window. */
sealed interface PlanFoot {
  /** No review waits: nothing is drawn. */
  data object None : PlanFoot

  /** The agent's answers say which mode each leaves: `Permissions` with [choices], [chosen] first shown, and the button. */
  data class Choose(val choices: List<BuildChoice>, val chosen: BuildChoice) : PlanFoot

  /** The agent does not say what its answers allow: [line], and the button answers with [choiceId]. */
  data class Plain(val choiceId: String, val line: String) : PlanFoot

  /** No answer of the agent's that the button could give: [line] alone. */
  data class CardOnly(val line: String) : PlanFoot
}

const val PLAN_FOOT_UNKNOWN = "This agent does not say what its answers allow. After approval the thread asks for everything."
const val PLAN_FOOT_CARD = "Answer on the plan card."

/**
 * The foot of the Plan window for [plan] of a thread of [agent] that is in [mode] and came to planning from
 * [modeBeforePlan]. Only while the review of the plan waits. What the button then does is the answer of the card,
 * and the mode afterwards is the thread's own rule for that answer: nothing here writes a mode.
 */
fun planFoot(plan: ThreadPlan, agent: AgentDefinition, mode: PermissionMode, modeBeforePlan: PermissionMode?): PlanFoot {
  val review = plan.review?.takeIf { !it.resolved } ?: return PlanFoot.None
  val before = modeAsBefore(mode, modeBeforePlan)
  val choices = buildChoices(review, agent, before)
  defaultBuild(choices, before)?.let { return PlanFoot.Choose(choices, it) }
  val once = review.choices.firstOrNull { it.allows && it.once } ?: return PlanFoot.CardOnly(PLAN_FOOT_CARD)
  return PlanFoot.Plain(once.id, PLAN_FOOT_UNKNOWN)
}

/**
 * The note under the steps of [plan]: where the ticks come from, and what becomes of the plan. [saved] is the file
 * an approved plan was written to. Without [saves] nothing is said of a file that will be written: j3 says it only
 * when it does it.
 */
fun planNote(plan: ThreadPlan, saved: String?, saves: Boolean = true): String {
  val draft = plan.draft ?: return "Ticks fill in as the agent works."
  val ticks = if (plan.ticked) "Ticks fill in as the agent builds." else "This agent reports no steps of its own, so nothing is ticked."
  val file = when {
    draft.state == DraftState.APPROVED -> saved?.let { "Saved as $it." }
    saves -> "The plan is saved to docs/plans/ when you approve it."
    else -> null
  }
  return listOfNotNull(ticks, file).joinToString(" ")
}
