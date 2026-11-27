package j3.ui.chat

import j3.permissions.PermissionMode
import j3.permissions.isPlanReview
import j3.permissions.label
import j3.threads.TranscriptItem

/** One choice on an approval card. [primary] marks the one drawn as the default. */
data class ApprovalButton(val id: String, val label: String, val primary: Boolean)

/**
 * A permission request as the chat shows it. While it is open: what is being asked, why this mode asks, what exactly
 * it is about, and the choices. Once answered, [outcome] is the one line left of it.
 */
data class ApprovalCard(val heading: String, val modeNote: String, val detail: String?, val buttons: List<ApprovalButton>, val outcome: String?)

fun approvalCard(item: TranscriptItem.Permission, tool: TranscriptItem.ToolCall?, mode: PermissionMode): ApprovalCard {
  val lines = item.title.lines()
  val question = lines.first()
  // What j3 judged the request to be, when the transcript says; older ones only have the announced tool call.
  val kind = item.kind ?: tool?.kind
  val paths = item.paths.ifEmpty { tool?.paths.orEmpty() }
  val mismatch = tool != null && (item.kindMismatch || (item.kind != null && item.kind != tool.kind))
  val heading = when (kind) {
    "execute" -> "Run a command?"
    "edit" -> "Edit a file?"
    "delete" -> "Delete a file?"
    "move" -> "Move a file?"
    "read" -> "Read a file?"
    else -> question
  }
  val detail = when {
    // Said in so many words: the heading the agent announced is not what it is asking for.
    mismatch -> (listOf("The request does not match what the agent announced (${tool!!.kind}).") + paths.ifEmpty { listOf(tool.title) }).joinToString("\n")
    tool == null -> (lines.drop(1) + paths).joinToString("\n").ifBlank { null }
    kind in FILE_KINDS && paths.isNotEmpty() -> paths.joinToString("\n")
    // A command, or anything else: what the agent called it, and under it every file the request names.
    else -> (listOf(tool.title) + paths).joinToString("\n")
  }
  // Allow once, then the choice that keeps applying, then the refusals; the labels stay the agent's own, because what
  // "always" covers is the agent's rule and not j3's.
  val ordered = item.choices.filter { it.allows && it.once } + item.choices.filter { it.allows && !it.once } + item.choices.filter { !it.allows }
  val default = item.choices.firstOrNull { it.allows && it.once }
  val chosen = item.choices.firstOrNull { it.id == item.chosenId }
  val outcome = when {
    !item.resolved -> null
    item.chosenId == null -> "Dismissed"
    chosen == null -> "Answered"
    !chosen.allows -> "Rejected"
    // The mode it was answered in, not the one the thread happens to be in now.
    item.automatic -> "Allowed automatically" + (item.mode?.let { " · ${it.label}" } ?: "")
    chosen.once -> "Allowed"
    else -> "Allowed · ${chosen.label}"
  }
  return ApprovalCard(
    heading = heading,
    modeNote = when (mode) {
      PermissionMode.PLAN -> "Plan · asks for everything"
      PermissionMode.SUPERVISED -> "Supervised · asks for everything"
      PermissionMode.AUTO_ACCEPT_EDITS -> "Auto-accept edits · asks for commands, and for edits outside this thread's folder"
      PermissionMode.AUTO -> "Auto · the agent decided to ask about this"
      PermissionMode.FULL_ACCESS -> "Full access"
    },
    detail = detail,
    buttons = ordered.map { ApprovalButton(it.id, it.label, primary = it == default) },
    outcome = outcome,
  )
}

/**
 * A plan review as the chat shows it: the agent's plan and the agent's own choices. [outcome] is the one line left
 * of it once it is answered.
 */
data class PlanCard(val heading: String, val plan: String, val buttons: List<ApprovalButton>, val outcome: String?)

/**
 * The plan card for a plan review; null for any other request. It offers exactly the agent's choices under the
 * agent's labels: the one-time allow first, the other allows in the agent's order, the refusals last. The default
 * button is the one-time allow and never a choice that keeps applying.
 */
fun planCard(item: TranscriptItem.Permission, tool: TranscriptItem.ToolCall?): PlanCard? {
  if (!isPlanReview(item.kind) && !isPlanReview(tool?.kind)) return null
  val default = item.choices.firstOrNull { it.allows && it.once }
  val ordered = listOfNotNull(default) + item.choices.filter { it.allows && it != default } + item.choices.filter { !it.allows }
  val chosen = item.choices.firstOrNull { it.id == item.chosenId }
  return PlanCard(
    heading = "The agent proposes a plan",
    // The plan is the text of the tool call. A request without a tool call has only its own words after the question.
    plan = if (tool != null) tool.output.orEmpty() else item.title.lines().drop(1).joinToString("\n"),
    buttons = ordered.map { ApprovalButton(it.id, it.label, primary = it == default) },
    outcome = when {
      !item.resolved -> null
      item.chosenId == null -> "Dismissed"
      else -> chosen?.label ?: "Answered"
    },
  )
}

private val FILE_KINDS = setOf("edit", "delete", "move", "read")
