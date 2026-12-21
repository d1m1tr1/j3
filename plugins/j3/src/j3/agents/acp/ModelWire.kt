package j3.agents.acp

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.model.SessionConfigId
import com.agentclientprotocol.model.SessionConfigOption
import com.agentclientprotocol.model.SessionConfigOptionCategory
import com.agentclientprotocol.model.SessionNotification
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.SetSessionConfigOptionResponse
import com.agentclientprotocol.rpc.ACPJson
import com.agentclientprotocol.rpc.JsonRpcMessage
import com.agentclientprotocol.rpc.JsonRpcNotification
import com.agentclientprotocol.rpc.JsonRpcRequest
import com.agentclientprotocol.rpc.JsonRpcResponse
import com.agentclientprotocol.rpc.JsonRpcSuccessResponse
import com.agentclientprotocol.rpc.RequestId
import com.intellij.openapi.diagnostic.Logger
import j3.agents.ModelsListed
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val LOG = Logger.getInstance(ModelWire::class.java)

private const val SET_OPTION = "session/set_config_option"
private const val SET_MODEL = "session/set_model"
private val OPENS_SESSION = setOf("session/new", "session/resume")

/** How many config updates are kept that come before the session is known. Those of its subagents are among them. */
private const val EARLY_MAX = 64

/**
 * What the agent of one connection says of its models and its effort levels, in the order of the wire. The protocol
 * library gives the updates of a turn later than the answers to requests, so the order is read from the frames.
 *
 * While a pick of the user is on its way, a report waits for the answer. The answer holds the newer state.
 */
@OptIn(UnstableApi::class)
internal class ModelWire(private val inTurn: () -> Boolean) {
  private val lock = Any()

  /** The option that holds the models; null when the agent has a model list instead. An update can change it. */
  @Volatile
  var modelOption: SessionConfigId? = null
    private set

  /** The option that holds the effort levels; null when there is none. An update can change it. */
  @Volatile
  var effortOption: SessionConfigId? = null
    private set

  /** The start took the models from a model list: an option merely called "model" does not replace it. */
  private var startedWithList = false

  /** Whether the session takes options. The library refuses an option when the start announced none. */
  private var takesOptions = false

  private var sessionId: String? = null

  /** The request that opens the session. An update before its answer is older than the state in the answer. */
  private var opening: RequestId? = null

  /** The updates that came before [started]. */
  private val early = ArrayDeque<SessionNotification>()

  /** The agent's state now. */
  private var last: ModelsListed? = null

  /** The picks that went out. */
  @Volatile
  private var picks = 0L

  /** What the user picked: the [value] of the config option [option], or of the model list when that is null. */
  private class Pick(val option: String?, val value: String?)

  /** The picks with no answer yet. */
  private val waiting = HashMap<RequestId, Pick>()

  private val listed = Channel<ModelsListed>(4, BufferOverflow.DROP_OLDEST)

  /** The state each time it changed, and after each pick that the agent answered. */
  val news: Flow<ModelsListed> = listed.receiveAsFlow()

  /** The session [id] is open with the state [state]. The updates that came meanwhile are read now. */
  fun started(id: String, state: ModelsListed, model: SessionConfigId?, effort: SessionConfigId?, takesOptions: Boolean, withList: Boolean) {
    synchronized(lock) {
      sessionId = id
      last = state
      modelOption = model
      effortOption = effort
      this.takesOptions = takesOptions
      startedWithList = withList
      val updates = early.filter { it.sessionId.value == id }
      early.clear()
      for (update in updates) reported((update.update as SessionUpdate.ConfigOptionUpdate).configOptions)
    }
  }

  /** A [message] goes to the agent. */
  fun sent(message: JsonRpcMessage) {
    if (message !is JsonRpcRequest) return
    synchronized(lock) {
      when (message.method.name) {
        in OPENS_SESSION -> opening = message.id
        SET_OPTION -> picked(message.id, Pick(word(message.params, "configId"), word(message.params, "value")))
        SET_MODEL -> picked(message.id, Pick(null, word(message.params, "modelId")))
      }
    }
  }

  private fun picked(id: RequestId, pick: Pick) {
    picks++
    waiting[id] = pick
  }

  /** A [message] came from the agent. It does not wait, and it does not throw. */
  fun received(message: JsonRpcMessage) {
    try {
      when (message) {
        is JsonRpcNotification -> update(message)
        is JsonRpcResponse -> answered(message)
        else -> {}
      }
    }
    catch (e: Exception) {
      LOG.info("j3 agent models: a message was not read: ${errorForLog(e)}")
    }
  }

  private fun update(message: JsonRpcNotification) {
    val params = message.params as? JsonObject ?: return
    if (message.method.name != "session/update" || word(params["update"], "sessionUpdate") != "config_option_update") return
    val update = ACPJson.decodeFromJsonElement(SessionNotification.serializer(), params)
    val options = (update.update as? SessionUpdate.ConfigOptionUpdate)?.configOptions ?: return
    synchronized(lock) {
      if (sessionId == null) {
        if (early.size == EARLY_MAX) early.removeFirst()
        early.addLast(update)
      }
      // An update of another session is of a subagent.
      else if (update.sessionId.value == sessionId) reported(options)
    }
  }

  private fun answered(message: JsonRpcResponse) {
    synchronized(lock) {
      if (message.id == opening) {
        opening = null
        if (message is JsonRpcSuccessResponse) early.clear()
      }
      val pick = waiting.remove(message.id) ?: return
      if (message is JsonRpcSuccessResponse) {
        // The pick first, then what the answer names: an answer can leave the picked option out.
        if (pick.value != null) {
          if (pick.option == null || pick.option == modelOption?.value) last = last?.copy(currentModelId = pick.value)
          else if (pick.option == effortOption?.value) last = last?.copy(currentEffortId = pick.value)
        }
        if (pick.option != null) {
          val options = try { ACPJson.decodeFromJsonElement(SetSessionConfigOptionResponse.serializer(), message.result).configOptions } catch (_: Exception) { emptyList() }
          state(options, last.takeUnless { pick.option == modelOption?.value })?.let { last = it }
        }
      }
      // Said also when nothing changed: a report from before the pick can have been dropped as older than it.
      if (waiting.isEmpty()) tell()
    }
  }

  /** The agent reported [options] by itself. Under [lock]. */
  private fun reported(options: List<SessionConfigOption>) {
    val before = last
    val now = state(options) ?: return
    last = now
    // Ids and names are the agent's own words: they are not logged.
    LOG.info("j3 agent models: a config update came: model changed=${now.currentModelId != before?.currentModelId} listed before=${before?.models?.any { it.id == now.currentModelId }} " +
             "effort changed=${now.currentEffortId != before?.currentEffortId} lists changed=${now.models != before?.models || now.efforts != before?.efforts} " +
             "in a turn=${inTurn()} a pick waits=${waiting.isNotEmpty()}")
    if (waiting.isEmpty() && now != before) tell()
  }

  private fun tell() {
    val now = last ?: return
    val at = picks
    listed.trySend(now.copy().also { it.outdated = { picks != at } })
  }

  /**
   * The state that [options] give, with what they do not name as it was; null when they name neither models nor
   * efforts. The option of the models is the one of the start (by its id), else one the agent marks as the model one,
   * and when the start had no model list, one called "model"; the effort option the same way. An option that now
   * holds the models is the one a pick goes to from then on. [ran] is the state in which the agent ran its model
   * before; null when the user picked another one. Under [lock].
   */
  private fun state(options: List<SessionConfigOption>, ran: ModelsListed? = last): ModelsListed? {
    val selects = options.filterIsInstance<SessionConfigOption.Select>()
    val model = modelOption?.let { id -> selects.firstOrNull { it.id == id } }
                ?: selects.firstOrNull { it.category == SessionConfigOptionCategory.MODEL }
                ?: selects.firstOrNull { it.id.value == "model" }.takeIf { !startedWithList }
    val effort = effortOption?.let { id -> selects.firstOrNull { it.id == id } }
                 ?: selects.firstOrNull { it.category == SessionConfigOptionCategory.THOUGHT_LEVEL }
                 ?: selects.firstOrNull { it.id.value == "effort" }
    if (model == null && effort == null) return null
    if (takesOptions) {
      if (model != null) {
        modelOption = model.id
        startedWithList = false
      }
      if (effort != null) effortOption = effort.id
    }
    val before = last
    // An update holds every option of the session. One with another model and no effort is of a model without levels.
    // With the same model it leaves the effort out, and the effort stays as it was.
    val noLevels = effort == null && model != null && model.currentValue.value != ran?.currentModelId
    return ModelsListed(
      if (model != null) choicesOf(model) else before?.models, if (model != null) model.currentValue.value else before?.currentModelId,
      if (effort != null) choicesOf(effort) else if (noLevels) emptyList() else before?.efforts,
      if (effort != null) effort.currentValue.value else if (noLevels) null else before?.currentEffortId,
    )
  }

  private fun word(of: Any?, name: String): String? = ((of as? JsonObject)?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
