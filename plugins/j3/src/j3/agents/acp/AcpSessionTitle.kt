package j3.agents.acp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Checks a raw ACP `initialize` response result for `agentCapabilities.sessionCapabilities.title` (any non-null value,
 * typically `{}`). ACP library 0.34.0 drops this capability field, so we inspect the raw JSON frame (#99).
 */
internal fun supportsSessionTitle(result: JsonElement?): Boolean {
  val root = result as? JsonObject ?: return false
  val agentCaps = root["agentCapabilities"] as? JsonObject ?: return false
  val sessionCaps = agentCaps["sessionCapabilities"] as? JsonObject ?: return false
  val title = sessionCaps["title"] ?: return false
  return title is JsonObject
}

internal fun supportsSessionTitleJson(json: String): Boolean =
  runCatching { supportsSessionTitle(Json.parseToJsonElement(json)) }.getOrDefault(false)
