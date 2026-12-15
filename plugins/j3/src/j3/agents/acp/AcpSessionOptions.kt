package j3.agents.acp

import com.agentclientprotocol.model.SessionConfigOption
import com.agentclientprotocol.model.SessionConfigOptionCategory
import com.agentclientprotocol.model.SessionConfigSelectOptions
import com.agentclientprotocol.rpc.ACPJson
import j3.agents.KnownModels
import j3.agents.ModelChoice
import j3.agents.OPTIONS_NO_MODELS
import j3.agents.SessionOptions
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Path

/** The request that asks an agent for its session options without a session. The SDK has no type for it. */
internal const val SESSION_OPTIONS: String = "session/options"

/**
 * The params of [SESSION_OPTIONS]: the folder, and [meta] as `_meta` when it is given. There is no `sessionId`, so
 * the agent opens no session. There is no `mcpServers`: the request does not take them.
 */
internal fun sessionOptionsParams(cwd: Path, meta: JsonObject?): JsonObject = buildJsonObject {
  put("cwd", cwd.toString())
  if (meta != null) put("_meta", meta)
}

/**
 * What an answer to [SESSION_OPTIONS] gives. The model select is the one of category `model`, else the one with the
 * id `model`. The effort select is the one of category `thought_level`, else the one with the id `effort`. Each
 * option is read alone: an option that j3 cannot read is skipped. An answer with no model choice that j3 can keep
 * ([KnownModels.plain]) is not learned, so the session way is asked.
 */
internal fun sessionOptionsOf(result: JsonElement?): SessionOptions {
  val options = ((result as? JsonObject)?.get("configOptions") as? JsonArray).orEmpty()
  val selects = options.mapNotNull { option ->
    try {
      ACPJson.decodeFromJsonElement(SessionConfigOption.serializer(), option) as? SessionConfigOption.Select
    }
    catch (_: Exception) {
      null
    }
  }
  fun pick(category: SessionConfigOptionCategory, id: String) = selects.firstOrNull { it.category == category } ?: selects.firstOrNull { it.id.value == id }
  val model = pick(SessionConfigOptionCategory.MODEL, "model")
  val models = choicesOf(model)
  if (KnownModels.plain(models).isEmpty()) return SessionOptions.NotLearned(OPTIONS_NO_MODELS)
  return SessionOptions.Listed(models, choicesOf(pick(SessionConfigOptionCategory.THOUGHT_LEVEL, "effort")), model?.currentValue?.value)
}

/** The choices of a select option, its groups put in one list. */
internal fun choicesOf(option: SessionConfigOption.Select?): List<ModelChoice> = when (val options = option?.options) {
  is SessionConfigSelectOptions.Flat -> options.options
  is SessionConfigSelectOptions.Grouped -> options.groups.flatMap { it.options }
  null -> emptyList()
}.map { ModelChoice(it.value.value, it.name) }
