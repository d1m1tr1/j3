package j3.ui.chat

import j3.permissions.PermissionMode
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
  val heading = when (tool?.kind) {
    "execute" -> "Run a command?"
    "edit" -> "Edit a file?"
    "delete" -> "Delete a file?"
    "move" -> "Move a file?"
    "read" -> "Read a file?"
    else -> question
  }
  val detail = when {
    tool == null -> lines.drop(1).joinToString("\n").ifBlank { null }
    tool.kind in FILE_KINDS && tool.paths.isNotEmpty() -> tool.paths.joinToString("\n")
    else -> tool.title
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
    item.automatic -> "Allowed automatically · ${mode.label}"
    chosen.once -> "Allowed"
    else -> "Allowed · ${chosen.label}"
  }
  return ApprovalCard(
    heading = heading,
    modeNote = when (mode) {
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

private val FILE_KINDS = setOf("edit", "delete", "move", "read")
