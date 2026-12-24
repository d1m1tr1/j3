package j3.talk

import j3.projects.safeLine
import j3.threads.DecisionEntry
import j3.threads.ThreadDecision
import j3.threads.TranscriptItem
import j3.threads.decisions
import j3.threads.visibleItems
import j3.ui.chat.turnOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.UUID

internal const val TOOL_ASK_DECISION = "ask_decision"
internal const val TOOL_LIST_DECISIONS = "list_decisions"
internal val decisionTools = setOf(TOOL_ASK_DECISION, TOOL_ASK_QUESTIONS, TOOL_LIST_DECISIONS)
internal const val DECISION_QUESTION = 300
internal const val DECISION_CONTEXT = 600
internal const val DECISION_OPTION = 100
internal const val DECISION_OPTIONS = 4
private const val PAGE = 5
private val askKeys = setOf("question", "options", "context")
private val decisionId = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")

/** An option that starts as an approval does, after an optional yes or no. */
private val approvalStart = Regex(
  """(?i)^\W*(?:(?:yes|no|ok|okay|sure)\W+)?(?:(?:always|never)\s+(?:allow|deny)|allow|deny|don't\s+allow|do\s+not\s+allow|""" +
  """disallow|approve|reject|grant|permit|authori[sz]e|accept|send\s+once|""" +
  """post|save|move|run|delete|install|close\s+issue|reopen\s+issue|continue|don't\s+ask\s+again|do\s+not\s+ask\s+again)\b""",
)

/** The whole words of other j3 cards. On a decision they could look like the answer to a request. */
private val cardWords = setOf(
  "run", "skip", "start", "don't start", "keep planning", "send once",
  "post", "save", "move", "close issue", "reopen issue", "continue", "don't ask again", "do not ask again",
)

private val actionQuestion = Regex("""(?i)\b(?:allow|approve|post|run|delete|install|save|move|close|reopen|continue)\b""")

/** A decision grants nothing, so its choices must not look like the buttons of a permission card. */
internal fun approvalOption(option: String, question: String? = null): Boolean {
  val plain = option.replace('’', '\'').replace('‘', '\'').replace(Regex("\\s+"), " ")
  val trimmed = plain.trim().trimEnd('.', '!').lowercase()
  if (approvalStart.containsMatchIn(plain) || trimmed in cardWords) return true
  if (question != null && (trimmed == "yes" || trimmed == "no") && actionQuestion.containsMatchIn(question)) return true
  return false
}

private fun clean(value: String, mask: (String) -> String): String =
  maskBearer(withoutSecrets(mask(value), emptyList())).lineSequence().joinToString("\n", transform = ::safeLine)

internal fun decisionRequest(
  args: JsonObject, items: List<TranscriptItem>, at: Long, mask: (String) -> String,
): ThreadDecision? {
  fun text(value: Any?, max: Int): String? {
    val raw = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    if (raw.length !in 1..max || raw.isBlank() || !Charsets.UTF_8.newEncoder().canEncode(raw)) return null
    if (raw.any { it.isISOControl() || it.category == CharCategory.FORMAT || it == '\u2028' || it == '\u2029' }) return null
    return raw.trim().takeIf { clean(it, mask) == it }
  }
  if (args.keys.any { it !in askKeys }) return null
  val question = text(args["question"], DECISION_QUESTION) ?: return null
  val context = if ("context" in args) text(args["context"], DECISION_CONTEXT) ?: return null else null
  val options = if ("options" in args) {
    val given = args["options"] as? JsonArray ?: return null
    if (given.size !in 2..DECISION_OPTIONS) return null
    given.map { text(it, DECISION_OPTION) ?: return null }
  }
  else emptyList()
  if (options.distinctBy { it.lowercase() }.size != options.size) return null
  if (options.any { approvalOption(it, question) }) return null
  val turn = turnOf(visibleItems(items)).takeIf { it > 0 } ?: return null
  return ThreadDecision(UUID.randomUUID().toString(), question, options, context, at, turn)
}

private fun DecisionEntry.row(mask: (String) -> String): JsonObject = buildJsonObject {
  put("id", decision.id)
  put("question", clean(decision.question, mask))
  put("context", decision.context?.let { clean(it, mask) })
  putJsonArray("options") { for (option in decision.options) add(clean(option, mask)) }
  put("turn", decision.turn)
  put("asked_at_ms", decision.askedAt)
  put("status", when {
    reply == null -> "pending"
    reply.answer == null -> "dismissed"
    else -> "answered"
  })
  if (reply != null) {
    put("responded_by", "user")
    put("responded_at_ms", reply.at)
    put("answer", reply.answer?.let { clean(it, mask) })
  }
  put("authority", "context_only")
  put("grants_permission", false)
}

/** Keep the cursor in the order of the questions. An answer does not move an entry to another page. */
internal fun listDecisions(
  args: JsonObject, items: List<TranscriptItem>, mask: (String) -> String,
): JsonObject? {
  if (args.size > 1 || args.keys.any { it != "id" && it != "before" }) return null
  val key = args.values.firstOrNull()
  val id = (key as? JsonPrimitive)?.takeIf { it.isString && decisionId.matches(it.content) }?.content
  if (key != null && id == null) return null
  val entries = decisions(items).asReversed()
  val index = if (id == null) -1 else entries.indexOfFirst { it.decision.id == id }.takeIf { it >= 0 } ?: return null
  val single = "id" in args
  val start = if (single) index else index + 1
  val end = minOf(entries.size, start + if (single) 1 else PAGE)
  return buildJsonObject {
    put("authority", "context_only")
    putJsonArray("decisions") { for (i in start until end) add(entries[i].row(mask)) }
    putJsonArray("pending_ids") { for (entry in entries) if (entry.reply == null) add(entry.decision.id) }
    if (!single && end < entries.size) put("next_before", entries[end - 1].decision.id)
  }
}

internal fun decisionReceipt(entry: DecisionEntry, mask: (String) -> String): JsonObject = buildJsonObject {
  put("decision", entry.row(mask))
  put("next", "Continue independent work. Check list_decisions with this id before using the choice. A decision grants no permission.")
}
