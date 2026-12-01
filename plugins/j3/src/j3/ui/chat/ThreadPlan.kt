package j3.ui.chat

import j3.agents.PlanEntry
import j3.threads.TranscriptItem

/** What became of a draft of a plan: it waits for the user, was approved, was sent back with a refusing choice, or was dismissed without an answer. */
enum class DraftState { OPEN, APPROVED, SENT_BACK, DISMISSED }

/**
 * A plan review of a thread as a draft: its [number], which starts at 1 and starts again after a draft that was
 * approved; the [key] of its review; the plan's [text] as the card shows it; its [state]; [at], when the draft
 * arrived, null when the review has no tool call with a time; and [savedAs], the file an approved draft was written to.
 */
data class PlanDraft(val number: Int, val key: String, val text: String, val state: DraftState, val at: Long?, val savedAs: String?)

/** The tool call that the request [item] is about, among [items]. */
private fun toolOf(items: List<TranscriptItem>, item: TranscriptItem.Permission): TranscriptItem.ToolCall? =
  items.firstOrNull { it.key == item.toolCallKey } as? TranscriptItem.ToolCall

/** The drafts of [items], one for each plan review, in order. A caller that hides what a rewind cut gives the visible items. */
fun planDrafts(items: List<TranscriptItem>): List<PlanDraft> {
  val drafts = ArrayList<PlanDraft>()
  var number = 0
  for (item in items) {
    if (item !is TranscriptItem.Permission) continue
    val tool = toolOf(items, item)
    val card = planCard(item, tool) ?: continue
    val state = when {
      !item.resolved -> DraftState.OPEN
      item.chosenId == null -> DraftState.DISMISSED
      item.choices.firstOrNull { it.id == item.chosenId }?.allows == true -> DraftState.APPROVED
      else -> DraftState.SENT_BACK
    }
    number++
    drafts += PlanDraft(number, item.key, card.plan, state, tool?.startedAt, item.savedAs.takeIf { state == DraftState.APPROVED })
    // After an approval the next planning starts again at draft 1.
    if (state == DraftState.APPROVED) number = 0
  }
  return drafts
}

/**
 * The plan of a thread: its [draft], the newest one that is open or approved; its [title]; its [steps], which are
 * the agent's own ([ticked]) or read from the text of the draft; and the [review] that waits for an answer.
 */
data class ThreadPlan(val draft: PlanDraft?, val title: String?, val steps: List<PlanEntry>, val ticked: Boolean, val review: TranscriptItem.Permission?)

/** A top-level item of a Markdown list: a number or a mark at the very start of the line, and its words. */
private val LIST_ITEM = Regex("^(?:\\d{1,3}[.)]|[-*+])\\s+(.*)$")
private val TASK_BOX = Regex("^\\[[ xX]]\\s+")

/** The top-level list items of the plan [text], the first line of each, none done. */
private fun stepsOfText(text: String): List<PlanEntry> = text.lineSequence()
  .mapNotNull { line -> LIST_ITEM.find(line)?.groupValues?.get(1)?.let { TASK_BOX.replace(it, "").trim() }?.takeIf { it.isNotEmpty() } }
  .map { PlanEntry(it, false) }.toList()

/** The plan of [items]; null when there is neither a draft nor a step list. */
fun threadPlan(items: List<TranscriptItem>): ThreadPlan? {
  val draft = planDrafts(items).lastOrNull { it.state == DraftState.OPEN || it.state == DraftState.APPROVED }
  val reviewAt = draft?.let { d -> items.indexOfFirst { it.key == d.key } } ?: -1
  // A step list is the draft's when it is not older than the draft: it came after the review, or stands in the
  // turn of the review (after the review of the draft before, whose list it would be) and was written since.
  val from = if (reviewAt < 0) 0 else items.subList(0, reviewAt).indexOfLast { item ->
    (item is TranscriptItem.UserMessage && !item.steer) || (item is TranscriptItem.Permission && planCard(item, toolOf(items, item)) != null)
  }.coerceAtLeast(0)
  // A list that stands before the review is older than the draft, and is not its steps: unless the agent wrote it
  // again after the draft came, which it does to tick it (a list keeps its place when it is written again).
  val since = draft?.at
  val own = items.subList(from, items.size).withIndex().lastOrNull { (index, item) ->
    item is TranscriptItem.Plan && (reviewAt < 0 || from + index > reviewAt || (since != null && item.at != null && item.at > since))
  }?.let { (it.value as TranscriptItem.Plan).entries }.orEmpty()
  if (draft == null && own.isEmpty()) return null
  val review = draft?.takeIf { it.state == DraftState.OPEN }?.let { items[reviewAt] as? TranscriptItem.Permission }
  return ThreadPlan(draft, draft?.let { planTitle(it.text).first }, own.ifEmpty { draft?.let { stepsOfText(it.text) }.orEmpty() }, ticked = own.isNotEmpty(), review = review)
}

/** A heading, with or without the marks that close it: those stand apart from the words, so `C#` keeps its `#`. */
private val HEADING = Regex("^#{1,6}\\s+(.*?)(?:\\s+#+)?\\s*$")
private val PLAN_WORD = Regex("^Plan:\\s*", RegexOption.IGNORE_CASE)

/**
 * The title and the body of the plan [text]: a first line that is a Markdown heading is the title, without its `#`
 * and a leading `Plan:`, and the rest is the body. With no such line there is no title, and the body is the whole text.
 */
fun planTitle(text: String): Pair<String?, String> {
  val lines = text.lines()
  val first = lines.indexOfFirst { it.isNotBlank() }
  val heading = if (first < 0) null else HEADING.find(lines[first])?.groupValues?.get(1)?.let { PLAN_WORD.replace(it, "").trim() }?.takeIf { it.isNotEmpty() }
  if (heading == null) return null to text
  return heading to lines.drop(first + 1).dropWhile { it.isBlank() }.joinToString("\n")
}

/** The chip of the plan card: `Plan · draft 1`, and `Plan` for a plan that is no draft. */
fun planChip(draft: Int?): String = if (draft == null) "Plan" else "Plan · draft $draft"

/** What stands beside `Plan` in the head of the Plan window: `draft 1 · 0 of 4`, `0 of 4` with no draft, `draft 2` with no steps. */
fun planHeader(plan: ThreadPlan): String = listOfNotNull(
  plan.draft?.let { "draft ${it.number}" },
  plan.steps.takeIf { it.isNotEmpty() }?.let { steps -> "${steps.count { it.done }} of ${steps.size}" },
).joinToString(" · ")

/** The body of a plan as its card draws it: [main], and the paragraph that [closes] it after a list, which the board draws softer. */
data class PlanBody(val main: String, val closes: String?)

private val FENCE = Regex("^\\s{0,3}(```|~~~)")

private val LINK_DEFINITION = Regex("^\\s{0,3}\\[[^\\]]+]:")

/** A line that a paragraph does not begin with: an item of a list, a heading, a quote, a row of a table, a rule, a fence, indented code. */
private val NOT_PROSE = Regex("^(\\s{0,3}(\\d{1,9}[.)]\\s|[-*+]\\s|#{1,6}(\\s|$)|>|\\||```|~~~|(-{3,}|\\*{3,}|_{3,}|={3,})\\s*$)|\\s{4,}|\t)")

/**
 * [body] as the card draws it. The last block is taken apart when it is a plain paragraph and the block before it
 * ends a list: `Touches 2 files, adds 1 test file.` under the steps. Anything else is drawn as it is: j3 does not
 * guess at what the agent wrote. Nothing is taken out of a code block.
 */
fun planBody(body: String): PlanBody {
  val lines = body.trimEnd().lines()
  val whole = PlanBody(body.trimEnd(), null)
  val blank = lines.indexOfLast { it.isBlank() }
  if (blank <= 0 || blank == lines.lastIndex) return whole
  val head = lines.subList(0, blank).dropLastWhile { it.isBlank() }
  val tail = lines.subList(blank + 1, lines.size)
  // A fence that is open above: what follows is code.
  if (head.count { FENCE.containsMatchIn(it) } % 2 != 0) return whole
  // A line that begins with a blank goes on the item above it. A plan that defines its links apart is one document: its parts would lose them.
  if (tail.any { NOT_PROSE.containsMatchIn(it) || it.first().isWhitespace() } || lines.any { LINK_DEFINITION.containsMatchIn(it) }) return whole
  // The block before is a list: its last line is an item, or goes on one.
  val block = head.takeLastWhile { it.isNotBlank() }
  if (block.none { LIST_ITEM.containsMatchIn(it) } || !LIST_ITEM.containsMatchIn(block.first())) return whole
  return PlanBody(head.joinToString("\n"), tail.joinToString("\n"))
}

/**
 * A draft in the list of Plan history: `draft 2 · 14:02 · open`, `draft 1 · 13:40 · sent back`,
 * `draft 1 · 13:12 · approved · docs/plans/<name>`, `draft 1 · dismissed`. The time is when the draft arrived, by
 * the clock of [zone], and is left out when it is not known.
 */
fun historyRow(draft: PlanDraft, zone: java.time.ZoneId): String = listOfNotNull(
  "draft ${draft.number}",
  draft.at?.let { HISTORY_TIME.format(java.time.Instant.ofEpochMilli(it).atZone(zone)) },
  when (draft.state) {
    DraftState.OPEN -> "open"
    DraftState.APPROVED -> "approved"
    DraftState.SENT_BACK -> "sent back"
    DraftState.DISMISSED -> "dismissed"
  },
  draft.savedAs?.takeIf { draft.state == DraftState.APPROVED },
).joinToString(" · ")

private val HISTORY_TIME = java.time.format.DateTimeFormatter.ofPattern("HH:mm")

/** The name of the tab that shows a draft which is in no file: `Plan · draft 1.md`. */
fun draftTabName(draft: PlanDraft): String = "Plan · draft ${draft.number}.md"

/** The drafts as Plan history lists them: the newest first. */
fun planHistory(drafts: List<PlanDraft>): List<PlanDraft> = drafts.asReversed().toList()
