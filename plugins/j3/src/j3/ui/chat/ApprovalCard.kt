package j3.ui.chat

import j3.permissions.PermissionMode
import j3.permissions.isPlanReview
import j3.permissions.label
import j3.threads.TranscriptItem

/** One choice on an approval card. [primary] marks the one drawn as the default. */
data class ApprovalButton(
  val id: String, val label: String, val primary: Boolean,
  /** What the agent calls this choice: the button's tooltip. */
  val tip: String = label,
)

/**
 * A permission request as the chat shows it. While it is open: what is being asked, why this mode asks, what exactly
 * it is about, and the choices. Once answered, [outcome] is the one line left of it.
 */
data class ApprovalCard(
  val heading: String, val modeNote: String, val detail: String?, val buttons: List<ApprovalButton>, val outcome: String?,
  /**
   * The choice the Enter key picks: the one-time allow of a request for one command or one edit, when no other
   * request is open. Null for every other request: its buttons are pressed by hand. Never a choice that keeps applying.
   */
  val enterChoice: String? = null,
)

/** The one-time allow [choiceId] of the request [key]. */
data class EnterApproval(val key: String, val choiceId: String)

/** How many requests wait for the user, and the one Enter is for, when there is one: see [ApprovalCard.enterChoice]. */
data class OpenRequests(val count: Int, val enter: EnterApproval?)

/**
 * The requests of [items] that wait: approvals that are not answered, and the agent's question ([question]). Enter
 * is for the one approval of a turn that runs, when nothing else waits and it is no plan review. A request that a
 * turn left behind when it was cut off ([running] is false) is answered by hand.
 */
fun openRequests(items: List<TranscriptItem>, running: Boolean, question: Boolean, mode: PermissionMode): OpenRequests {
  val asked = items.filter { it is TranscriptItem.Permission && !it.resolved }.map { it as TranscriptItem.Permission }
  val enter = asked.singleOrNull()?.takeIf { running && !question }?.let { request ->
    val tool = items.firstOrNull { it.key == request.toolCallKey } as? TranscriptItem.ToolCall
    if (planCard(request, tool) != null) null else approvalCard(request, tool, mode).enterChoice?.let { EnterApproval(request.key, it) }
  }
  return OpenRequests(asked.size + (if (question) 1 else 0), enter)
}

/**
 * Whether the card of a request can be seen: all of it lies in the window of the list. A card taller than the window
 * counts when its end, where the buttons are, is in the window and the card fills the window above them. All four
 * are places down the window, in the same measure. A card or a window with no height was not measured, and is not seen.
 */
fun cardInView(cardTop: Int, cardBottom: Int, viewTop: Int, viewBottom: Int): Boolean {
  if (cardBottom <= cardTop || viewBottom <= viewTop || cardBottom > viewBottom) return false
  return cardTop >= viewTop || (cardBottom - cardTop > viewBottom - viewTop && cardBottom - viewTop >= (viewBottom - viewTop) / 2)
}

/**
 * Where the card of the request Enter is for, and the list it is in, were last drawn: the top and the bottom of
 * each, down the window. Written while they are drawn and read when a key is pressed, on the UI thread only. A
 * card that is not drawn, as one that was scrolled away, has no place.
 */
class ApprovalSight {
  var card: Pair<Int, Int>? = null
  var view: Pair<Int, Int>? = null

  /** Whether the card can be seen at this moment: see [cardInView]. */
  fun seen(): Boolean {
    val card = card ?: return false
    val view = view ?: return false
    return cardInView(card.first, card.second, view.first, view.second)
  }
}

/**
 * The time [enterApproves] goes by: how long the card has been seen ([seenSince]: in the list's window, in the window
 * that has the focus) or the box left alone ([quietSince]), whichever is shorter. -1 while the card is not seen.
 */
fun enterQuietMs(now: Long, seenSince: Long?, quietSince: Long): Long = if (seenSince == null) -1 else minOf(now - seenSince, now - quietSince)

/** How long a card must have been on show, and the box left alone, before Enter approves. */
const val ENTER_APPROVES_AFTER_MS = 1_000L

/**
 * Whether a press of Enter in the message box approves the open request. Only when nothing could be meant to be
 * sent or picked: the box is empty ([boxEmpty]) and holds no chip ([chips]: attachments and review comments), no
 * menu is open, exactly one request is open and it has a one-time allow for Enter ([oneTimeAllow]: see
 * [ApprovalCard.enterChoice]). [shownForMs] is [enterQuietMs]: how long the card has been seen and the box has been
 * empty and untouched, whichever is shorter: a press just after the card appeared, or just after a message was sent, was not
 * meant for the card. [repeat] is a key that is held down. In every other case Enter does what it did before.
 */
fun enterApproves(boxEmpty: Boolean, chips: Int, menuOpen: Boolean, openRequests: Int, shownForMs: Long, repeat: Boolean, oneTimeAllow: Boolean = true): Boolean =
  boxEmpty && chips == 0 && !menuOpen && openRequests == 1 && oneTimeAllow && shownForMs >= ENTER_APPROVES_AFTER_MS && !repeat

fun approvalCard(item: TranscriptItem.Permission, tool: TranscriptItem.ToolCall?, mode: PermissionMode, alone: Boolean = true): ApprovalCard {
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
  // Allow once, then the choice that keeps applying, then the refusals. The one-time allow is `Approve` and the first
  // one-time refusal `Decline`; every other label stays the agent's own, because what "always" covers is the agent's
  // rule and not j3's. With no one-time allow nothing is renamed: j3 does not say what the agent's choices mean then.
  val ordered = item.choices.filter { it.allows && it.once } + item.choices.filter { it.allows && !it.once } + item.choices.filter { !it.allows }
  val default = item.choices.firstOrNull { it.allows && it.once }
  val decline = item.choices.firstOrNull { !it.allows && it.once }?.takeIf { default != null }
  val one = when (kind) {
    "execute" -> true
    // Exactly one file that is named: an edit that does not say what it is for may be for many.
    "edit" -> paths.distinct().size == 1
    else -> false
  }
  val enter = default?.id?.takeIf { !item.resolved && alone && one && !mismatch && tool != null }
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
    buttons = ordered.map {
      val label = when (it) {
        default -> if (enter != null) "Approve ⏎" else "Approve"
        decline -> "Decline"
        else -> it.label
      }
      ApprovalButton(it.id, label, primary = it == default, tip = it.label)
    },
    outcome = outcome,
    enterChoice = enter,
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
