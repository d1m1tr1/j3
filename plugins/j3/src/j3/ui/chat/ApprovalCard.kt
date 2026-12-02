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
  /**
   * [detail] in runs: a character that is not drawn stands in it as its name ([visiblePieces]). [escaped] says the
   * request holds such a character: the card says so, and Enter does not answer it.
   */
  val pieces: List<Piece> = emptyList(), val escaped: Boolean = false,
  /** The allow rule j3 offers to keep for the command, with the button [ALWAYS_RULE_BUTTON]; null when it offers none. */
  val always: j3.permissions.rules.AlwaysRule? = null,
  /** Why the card asks when a project's rule made it ask: a line on the card. */
  val ruleNote: String? = null,
)

/** The words of the one-time allow of a card, as the board `Rules` draws it. */
const val APPROVE_ONCE = "Approve once"

/** The words of the first one-time refusal of a card, as the board `Rules` draws it. */
const val DENY_ONCE = "Deny"

/** The id of the button that keeps j3's allow rule for a command ([ApprovalCard.always]): no choice of the agent's. */
const val ALWAYS_RULE_BUTTON = "j3:always-rule"

/** The line of a card whose request holds a character that is not drawn. */
const val ESCAPED_NOTE = "This request holds characters that are not drawn. Each is shown by its number, as in ⟨U+00AD⟩."

/** The one-time allow [choiceId] of the request [key], as it stood at [revision]. */
data class EnterApproval(val key: String, val choiceId: String, val revision: Int = 0)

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
    if (planCard(request, tool) != null) null else approvalCard(request, tool, mode).enterChoice?.let { EnterApproval(request.key, it, request.revision) }
  }
  return OpenRequests(asked.size + (if (question) 1 else 0), enter)
}

/**
 * Whether the card of a request can be seen: all of it lies in the window of the list, what it is about and its
 * buttons. A card taller than the window never does. All four are places down the window, in the same measure, the
 * card's as it is laid out and not as it is cut off. A card or a window with no height was not measured, and is not seen.
 */
fun cardInView(cardTop: Int, cardBottom: Int, viewTop: Int, viewBottom: Int): Boolean =
  cardBottom > cardTop && viewBottom > viewTop && cardTop >= viewTop && cardBottom <= viewBottom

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
  // The words of the request itself, and what was announced when that is something else: both are shown then.
  val words = j3.threads.requestWords(item, tool)
  val said = if (words.differs) listOf("announced: ${words.announced}", "asked: ${words.asked}") else listOf(words.asked)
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
    else -> visible(question)
  }
  val whole = when {
    // Said in so many words: the heading the agent announced is not what it is asking for.
    mismatch -> (listOf("The request does not match what the agent announced (${tool!!.kind}).") + said + paths).joinToString("\n")
    // No tool call. With a heading of j3's own, all of the request's text is what it is about. Else its first line
    // is the heading, and the rest is what it is about.
    tool == null -> ((if (kind in NAMED_KINDS) lines else lines.drop(1)) + paths).joinToString("\n").ifBlank { null }
    // What the request says, and under it every file it names.
    else -> (said + paths).joinToString("\n")
  }
  // The words of the choices too: the agent wrote them, and a click answers by them.
  val escaped = !showsWhole(question) || (whole != null && !showsWhole(whole)) || item.choices.any { !showsWhole(it.label) }
  val pieces = whole?.let { visiblePieces(it) }.orEmpty()
  val detail = whole?.let { visible(it) }
  // Allow once, then the choice that keeps applying, then the refusals. The one-time allow is `Approve once` and the
  // first one-time refusal `Deny`, as the board `Rules` says them; every other label stays the agent's own, because what "always" covers is the agent's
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
  // Never for a request that says another thing than was announced, or that holds a character that is not drawn: it is read first.
  val enter = default?.id?.takeIf { !item.resolved && alone && one && !mismatch && tool != null && !words.differs && !escaped }
  // j3's own rule for the command, offered beside the one-time allow: never for a card a project's rule asked, never
  // for a request that says another thing than was announced, and only while it is open (rulings 6 and 7).
  val always = item.command?.takeIf {
    kind == "execute" && !item.resolved && default != null && tool != null && !mismatch && !words.differs && !escaped && item.rule?.kind != j3.permissions.rules.RuleKind.ASK
  }?.let { j3.permissions.rules.alwaysRule(it) }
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
    buttons = ordered.flatMap {
      val label = when (it) {
        default -> if (enter != null) "$APPROVE_ONCE ⏎" else APPROVE_ONCE
        decline -> DENY_ONCE
        else -> visible(it.label)
      }
      val button = ApprovalButton(it.id, label, primary = it == default, tip = visible(it.label))
      // As the board draws it: right after the one-time allow.
      if (it == default && always != null) j3.permissions.rules.alwaysButton(always).let { (words, tip) -> listOf(button, ApprovalButton(ALWAYS_RULE_BUTTON, words, primary = false, tip = tip)) }
      else listOf(button)
    },
    outcome = outcome,
    enterChoice = enter,
    pieces = pieces, escaped = escaped,
    always = always,
    ruleNote = item.rule?.let { j3.permissions.rules.askedByRule(it) }.takeIf { !item.resolved },
  )
}

/**
 * A plan review as the chat shows it: the chip with its draft number, the agent's plan and the agent's own
 * choices. [outcome] is what is left of it, after the chip, once it is answered.
 */
data class PlanCard(
  /** The chip of the card: `Plan · draft 1`. */
  val chip: String,
  /** The title of the plan, when its first line is a heading, and the rest of it: see [planTitle]. */
  val title: String?, val body: String,
  /** The whole plan as the agent sent it, for Copy. */
  val plan: String, val buttons: List<ApprovalButton>, val outcome: String?,
  /** The plan or a choice holds a character that is not drawn: it stands in [plan] as its number, and the card says so. */
  val escaped: Boolean = false,
)

/**
 * The plan card for a plan review; null for any other request. It offers exactly the agent's choices under the
 * agent's labels: the one-time allow first, the other allows in the agent's order, the refusals last. The default
 * button is the one-time allow and never a choice that keeps applying.
 */
fun planCard(item: TranscriptItem.Permission, tool: TranscriptItem.ToolCall?, draft: Int? = null): PlanCard? {
  if (!isPlanReview(item.kind) && !isPlanReview(tool?.kind)) return null
  val default = item.choices.firstOrNull { it.allows && it.once }
  val ordered = listOfNotNull(default) + item.choices.filter { it.allows && it != default } + item.choices.filter { !it.allows }
  val chosen = item.choices.firstOrNull { it.id == item.chosenId }
  val plan = planText(item, tool)
  // A character that is not drawn stands in the plan as its number. A tab stays: it is the indent of code.
  val shown = visible(plan, tabs = true)
  val (title, body) = planTitle(shown)
  return PlanCard(
    chip = planChip(draft), title = title, body = body,
    plan = shown,
    escaped = !showsWhole(plan, tabs = true) || item.choices.any { !showsWhole(it.label) },
    buttons = ordered.map { ApprovalButton(it.id, visible(it.label), primary = it == default) },
    outcome = when {
      !item.resolved -> null
      item.chosenId == null -> "Dismissed"
      else -> chosen?.label ?: "Answered"
    },
  )
}

/**
 * The plan of the review [item] as the agent sent it: the text of its [tool] call. A request without a tool call
 * has only its own words after the question.
 */
fun planText(item: TranscriptItem.Permission, tool: TranscriptItem.ToolCall?): String =
  if (tool != null) tool.output.orEmpty() else item.title.lines().drop(1).joinToString("\n")

/** The kinds of request that j3 has a heading of its own for. */
private val NAMED_KINDS = setOf("execute", "edit", "delete", "move", "read")
