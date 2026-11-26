package j3.agents.acp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Repairs one known disagreement between agents and the protocol library before the library sees the message.
 *
 * The Claude adapter (0.112.0) announces `agentCapabilities.auth.status` as an object (`{}`), the way newer protocol
 * drafts spell a capability; the protocol library (0.34.0) expects a boolean there and rejects the whole `initialize`
 * answer. An object means "supported", so it is rewritten to `true`. Every other message is returned unchanged, as the
 * same string instance.
 */
fun normaliseIncoming(line: String): String {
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
