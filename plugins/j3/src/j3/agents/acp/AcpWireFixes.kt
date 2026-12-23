package j3.agents.acp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Repairs one known disagreement between agents and the protocol library before the library sees the message.
 *
 * The adapters of Claude and Codex (also 0.119.2 and 2.17.0) announce `agentCapabilities.auth.status` as an object (`{}`), the way newer protocol
 * drafts spell a capability; the protocol library (0.34.0) expects a boolean there and rejects the whole `initialize`
 * answer. An object means "supported", so it is rewritten to `true`. Every other message is returned unchanged, as the
 * same string instance.
 */
fun normaliseIncoming(line: String): String {
  if (line.contains("\"session/request_permission\"")) return knownOptionKinds(line)
  if (!line.contains("\"agentCapabilities\"")) return line
  val message = try {
    Json.parseToJsonElement(line) as? JsonObject ?: return line
  }
  catch (_: Exception) {
    return line
  }
  val result = message["result"] as? JsonObject ?: return line
  val capabilities = result["agentCapabilities"] as? JsonObject ?: return line
  val auth = capabilities["auth"] as? JsonObject ?: return line
  if (auth["status"] !is JsonObject) return line
  val fixedAuth = JsonObject(auth + ("status" to JsonPrimitive(true)))
  val fixedCapabilities = JsonObject(capabilities + ("auth" to fixedAuth))
  val fixedResult = JsonObject(result + ("agentCapabilities" to fixedCapabilities))
  return Json.encodeToString(JsonElement.serializer(), JsonObject(message + ("result" to fixedResult)))
}

/** The kinds of a permission option the protocol library knows. */
private val OPTION_KINDS = setOf("allow_once", "allow_always", "reject_once", "reject_always")

/**
 * A permission request whose options include one of a kind the protocol library does not know: the library would
 * reject the whole request, and the turn would fail. Such an option is kept with its id and label, as a choice that
 * does not allow: j3 never picks it for the user, and the user can still pick it. Any other line is returned as it is.
 */
private fun knownOptionKinds(line: String): String {
  val message = try { Json.parseToJsonElement(line) as? JsonObject } catch (_: Exception) { null } ?: return line
  val params = message["params"] as? JsonObject ?: return line
  val options = params["options"] as? kotlinx.serialization.json.JsonArray ?: return line
  var changed = false
  val fixed = options.map { option ->
    val kind = ((option as? JsonObject)?.get("kind") as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (option is JsonObject && kind != null && kind !in OPTION_KINDS) {
      changed = true
      JsonObject(option + ("kind" to JsonPrimitive("reject_once")))
    }
    else option
  }
  if (!changed) return line
  return Json.encodeToString(JsonElement.serializer(), JsonObject(message + ("params" to JsonObject(params + ("options" to kotlinx.serialization.json.JsonArray(fixed))))))
}
