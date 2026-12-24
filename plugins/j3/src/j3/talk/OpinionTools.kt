package j3.talk

import j3.review.FINDINGS_MAX
import j3.review.FINDING_TITLE_MAX
import j3.review.FINDING_WHY_MAX
import j3.review.Finding
import j3.review.OpinionAnswer
import j3.review.OpinionAsk
import j3.review.Severity
import j3.ui.right.ChangeScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.nio.file.InvalidPathException
import java.nio.file.Path

internal const val TOOL_ASK_REVIEWER = "ask_reviewer"
internal const val TOOL_REPORT_FINDINGS = "report_findings"
internal val opinionToolNames = setOf(TOOL_ASK_REVIEWER, TOOL_REPORT_FINDINGS)

/**
 * Gate for the second opinion ([TOOL_ASK_REVIEWER], [TOOL_REPORT_FINDINGS]). Off until the strip with `Continue` (F3) is there too: the result
 * counts to the three times that an agent goes on by itself, and after them only that button or a message of the user gives it on.
 */
internal const val SECOND_OPINION_ENABLED = false

internal const val OPINION_FOCUS_MAX = 1_000
internal const val OPINION_UNAVAILABLE = "A second opinion is unavailable for this thread or turn."
internal const val FINDINGS_REFUSED = "This review reports to nobody. Write your findings as your answer."

private val REQUEST_ID = Regex("[A-Za-z0-9_-]{1,64}")
private val SCOPES = mapOf("uncommitted" to ChangeScope.UNCOMMITTED, "branch" to ChangeScope.BRANCH, "since_start" to ChangeScope.SINCE_START)

/** The scopes as the tool names them. */
internal val opinionScopes: Set<String> = SCOPES.keys

/** The call of `ask_reviewer` with [args]: what it asks for, or the one sentence that says what is wrong with it. */
internal fun opinionAsk(args: JsonObject): Pair<OpinionAsk?, String> {
  (args.keys - setOf("scope", "focus", "request_id")).let { if (it.isNotEmpty()) return null to "$TOOL_ASK_REVIEWER takes scope, focus and request_id. It names no agent: the user picks the reviewer." }
  fun text(name: String): String? = (args[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
  for (name in args.keys) if (text(name) == null) return null to "$name must be text."
  val scope = SCOPES[text("scope") ?: "uncommitted"] ?: return null to "scope must be one of ${SCOPES.keys.joinToString(", ")}."
  val focus = text("focus")?.trim()?.ifEmpty { null }
  if (focus != null && focus.length > OPINION_FOCUS_MAX) return null to "focus takes at most $OPINION_FOCUS_MAX characters."
  val id = text("request_id")
  if (id != null && !REQUEST_ID.matches(id)) return null to "request_id takes 1 to 64 letters, digits, - and _."
  return OpinionAsk(scope, focus, id) to ""
}

internal fun opinionReply(answer: OpinionAnswer): JsonObject = when (answer) {
  is OpinionAnswer.Asked -> toolResult(buildJsonObject {
    put("asked", true); put("review", answer.review); put("reviewer", answer.reviewer); put("files", answer.files)
    put("next", "The result comes as a message of j3. Do not poll for it: end your turn, or go on with other work.")
  }.toString(), false)
  is OpinionAnswer.Not -> toolResult(buildJsonObject { put("asked", false); put("why", answer.why); answer.review?.let { put("review", it) } }.toString(), false)
  is OpinionAnswer.Wrong -> toolResult(answer.why, true)
}

/**
 * The findings of a call of `report_findings` with [args], each text through [mask] and then cut; or what is wrong. A path that is not inside
 * [folder] is left out, and its finding stays. Reads the disk.
 */
internal fun findingsOf(args: JsonObject, folder: Path, mask: (String) -> String): Pair<List<Finding>?, String> {
  val list = args["findings"] as? JsonArray
  if (list == null || args.keys != setOf("findings")) return null to "Give findings: a list, empty when there is none."
  if (list.size > FINDINGS_MAX) return null to "At most $FINDINGS_MAX findings. Leave out the least important ones."
  val out = ArrayList<Finding>(list.size)
  for ((index, given) in list.withIndex()) {
    val at = "Finding ${index + 1}"
    val one = given as? JsonObject ?: return null to "$at is no object."
    (one.keys - FIELDS).firstOrNull()?.let { return null to "$at has a field that is not known. The fields are ${FIELDS.joinToString(", ")}." }
    fun text(name: String): String? = (one[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
    for (name in listOf("path", "why")) if (one[name] != null && one[name] !is JsonNull && text(name) == null) return null to "$at: $name must be text."
    val severity = Severity.entries.firstOrNull { it.word == text("severity") } ?: return null to "$at: severity must be high, medium or low."
    val title = text("title")?.let(mask)?.let { j3.git.lineOf(it, FINDING_TITLE_MAX) }?.takeIf { it.isNotBlank() } ?: return null to "$at needs a title."
    val number = one["line"]
    val line = if (number == null || number is JsonNull) null else (number as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it >= 1 } ?: return null to "$at: line must be a number from 1 on."
    val sure = one["sure"]
    val isSure = if (sure == null || sure is JsonNull) false else (sure as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return null to "$at: sure must be true or false."
    val path = text("path")?.let { insidePath(folder, it, mask) }
    out += Finding(severity, title, path, line.takeIf { path != null }, cutText(mask(text("why").orEmpty()).trim(), FINDING_WHY_MAX), isSure)
  }
  return out to ""
}

private val FIELDS = linkedSetOf("severity", "title", "path", "line", "why", "sure")

/** [path] from the top of [folder]; null when it is not in it, or cannot be shown. */
private fun insidePath(folder: Path, path: String, mask: (String) -> String): String? {
  if (path.isBlank() || path.length > PATH_MAX || path.any { it.isISOControl() } || mask(path) != path) return null
  return try { j3.ui.right.insideFolder(folder, path)?.relative?.takeIf { it.isNotEmpty() } } catch (_: InvalidPathException) { null }
}

private const val PATH_MAX = 1_024

/** The first [max] characters of [text], and never half of one. */
internal fun cutText(text: String, max: Int): String = if (text.length <= max) text else text.take(max).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }
