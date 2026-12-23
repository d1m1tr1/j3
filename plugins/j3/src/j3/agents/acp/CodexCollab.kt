package j3.agents.acp

import j3.agents.ToolStatus
import j3.threads.SeenCall
import j3.threads.isLaunchReceipt
import j3.threads.plainLine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class ChildState {
  PENDING, RUNNING, COMPLETED, INTERRUPTED, ERRORED, SHUTDOWN, NOT_FOUND;

  val ended: Boolean get() = this != PENDING && this != RUNNING
}

internal data class ChildSeen(val id: String, val state: ChildState?, val message: String?)
internal data class CollabCall(val spawn: Boolean, val children: List<ChildSeen>, val prompt: String?, val model: String?)
internal data class ChildActivity(val id: String, val name: String, val kind: String, val ended: ChildState?)

internal fun codexCall(id: String, title: String?, kind: String?, status: ToolStatus?, rawInput: JsonElement?, fresh: Boolean = false): SeenCall =
  SeenCall(id, title, kind, status, codexCollab(title, kind, rawInput),
           if (kind == null || kind == "other") codexActivity(title, rawInput) else null, toolCommand(rawInput)?.let(::withoutShell), fresh)

private val childId = Regex("[a-zA-Z0-9_-]{1,64}")
private val collaboration = setOf("spawnAgent", "wait", "sendInput", "resumeAgent", "closeAgent")
private val activityNames = mapOf(
  "Start subagent" to "start", "Interact with subagent" to "interact",
  "Interrupt subagent" to "interrupt", "Complete subagent" to "complete",
)
private val states = mapOf(
  "pendingInit" to ChildState.PENDING, "running" to ChildState.RUNNING, "completed" to ChildState.COMPLETED,
  "interrupted" to ChildState.INTERRUPTED, "errored" to ChildState.ERRORED, "shutdown" to ChildState.SHUTDOWN,
  "notFound" to ChildState.NOT_FOUND,
)

private fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun String.cut(limit: Int): String = if (length <= limit) this else take(if (this[limit - 1].isHighSurrogate()) limit - 1 else limit)

internal fun childAnswer(message: String?): String? = message?.cut(100_000)?.takeUnless(::isLaunchReceipt)

/** A collaboration call can name several children. Only a receiver can be a new child. */
internal fun codexCollab(title: String?, kind: String?, rawInput: JsonElement?): CollabCall? {
  if (title !in collaboration || (kind != null && kind != "other") || rawInput !is JsonObject) return null
  val receivers = rawInput["receiverThreadIds"] as? JsonArray ?: return null
  val reported = rawInput["agentsStates"] as? JsonObject
  val children = receivers.asSequence().mapNotNull { it.text()?.takeIf(childId::matches) }.distinct().take(200).map { id ->
    val entry = reported?.get(id)
    val fields = entry as? JsonObject
    val state = states[entry.text() ?: fields?.get("status").text() ?: fields?.get("state").text()]
    val answer = if (state?.ended == true) childAnswer(fields?.get("message").text()) else null
    ChildSeen(id, state, answer)
  }.toList()
  if (children.isEmpty()) return null
  val model = rawInput["model"].text()?.takeIf { it.length <= 100 && it.isNotBlank() && plainLine(it) == it }?.trim()
  return CollabCall(title == "spawnAgent", children, childWords(null, rawInput["prompt"].text()).ifEmpty { null }, model)
}

/** The activity title and the field from the adapter must agree. */
internal fun codexActivity(title: String?, rawInput: JsonElement?): ChildActivity? {
  if (title == null || rawInput !is JsonObject) return null
  val id = rawInput["agentThreadId"].text()?.takeIf(childId::matches) ?: return null
  val (prefix, kind) = activityNames.entries.firstOrNull { title == it.key || title.startsWith(it.key + " ") } ?: return null
  val expected = if (kind == "complete") "completed" else kind + "ed"
  if (rawInput["activityKind"].text() != expected) return null
  return ChildActivity(id, childWords(title.removePrefix(prefix), null), kind, if (kind == "complete") ChildState.COMPLETED else null)
}

internal fun childWords(activityName: String?, prompt: String?): String {
  fun line(text: String?) = plainLine(text.orEmpty().lineSequence().first().trim().cut(80)).trim()
  return line(activityName).ifEmpty { line(prompt) }
}
