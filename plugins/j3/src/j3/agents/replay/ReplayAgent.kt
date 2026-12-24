package j3.agents.replay

import com.agentclientprotocol.agent.Agent
import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.agent.AgentInfo
import com.agentclientprotocol.agent.AgentSession
import com.agentclientprotocol.agent.AgentSupport
import com.agentclientprotocol.agent.client
import com.agentclientprotocol.client.ClientInfo
import com.agentclientprotocol.common.Event
import com.agentclientprotocol.common.SessionCreationParameters
import com.agentclientprotocol.model.AcpMethod
import com.agentclientprotocol.model.AgentCapabilities
import com.agentclientprotocol.model.PromptRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import com.agentclientprotocol.model.AvailableCommand
import com.agentclientprotocol.model.AvailableCommandInput
import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.CreateElicitationRequest
import com.agentclientprotocol.model.ElicitationAction
import com.agentclientprotocol.model.ElicitationContentValue
import com.agentclientprotocol.model.ElicitationMode
import com.agentclientprotocol.model.ElicitationScope
import com.agentclientprotocol.model.ModelId
import com.agentclientprotocol.model.ModelInfo
import com.agentclientprotocol.model.PermissionOption
import com.agentclientprotocol.model.PermissionOptionId
import com.agentclientprotocol.model.PermissionOptionKind
import com.agentclientprotocol.model.PromptCapabilities
import com.agentclientprotocol.model.PromptResponse
import com.agentclientprotocol.model.RequestPermissionOutcome
import com.agentclientprotocol.model.SessionCapabilities
import com.agentclientprotocol.model.SessionResumeCapabilities
import com.agentclientprotocol.model.SessionConfigId
import com.agentclientprotocol.model.SessionConfigOption
import com.agentclientprotocol.model.SessionConfigOptionCategory
import com.agentclientprotocol.model.SessionConfigOptionValue
import com.agentclientprotocol.model.SessionConfigSelectOption
import com.agentclientprotocol.model.SessionConfigSelectOptions
import com.agentclientprotocol.model.SessionConfigValueId
import com.agentclientprotocol.model.SessionId
import com.agentclientprotocol.model.SessionMode
import com.agentclientprotocol.model.SessionModeId
import com.agentclientprotocol.model.SetSessionModeResponse
import com.agentclientprotocol.model.SetSessionConfigOptionResponse
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.SetSessionModelResponse
import com.agentclientprotocol.model.StopReason
import com.agentclientprotocol.model.ToolCallContent
import com.agentclientprotocol.model.ToolCallId
import com.agentclientprotocol.model.ToolCallStatus
import com.agentclientprotocol.model.ToolKind
import com.agentclientprotocol.model.ToolCallLocation
import com.agentclientprotocol.protocol.Protocol
import com.agentclientprotocol.transport.StdioTransport
import j3.agents.AgentConnection
import j3.agents.acp.AcpAgentConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.json.JsonElement
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * An agent that plays recorded turns instead of calling a model, so the chat can be exercised for free.
 * It is a real protocol agent running inside the app: its messages are encoded, sent over an in-memory pipe and
 * decoded by the same [AcpAgentConnection] that talks to real agents.
 */
/** A shape an agent can have, which Replay then plays: what such an agent does not offer, or how it fails. */
enum class ReplayShape {
  NO_MODES, NO_MODELS, NO_USAGE, NO_RESUME, UNKNOWN_OPTION_KIND, EXIT_DURING_INITIALIZE, AUTH_REQUIRED, AUTH_REQUIRED_AT_START, ONE_MODEL_THEN_LIST,
  /** Replay answers `session/options` with its model and effort selects. Without this shape it has no such call. */
  OPTIONS,
  /** Replay answers `session/options` with its modes only, as Codex does for a client it turns the options off for. */
  OPTIONS_NO_MODELS,
}

object ReplayAgent {
  /** Sessions this agent still "remembers": session id to the number of prompts it has seen. Lives as long as the app. */
  internal val remembered = ConcurrentHashMap<String, AtomicInteger>()

  /** Makes the agent lose a session, the way a real one does when its history is gone. */
  fun forget(sessionId: String) {
    remembered.remove(sessionId)
  }

  /** What the user's side last answered to a question of a session: `accept`, `decline` or `cancel`. For tests. */
  internal val questionOutcomes = ConcurrentHashMap<String, String>()

  /** For tests: the mode Replay was in when the answer to its question arrived, by session. */
  internal val questionModes = ConcurrentHashMap<String, String>()

  /** For tests: records the mode switches a session is asked for, and holds each one until it is released. The session does not say which mode it is in then. */
  internal class ModeProbe {
    val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    val reached = kotlinx.coroutines.CompletableDeferred<Unit>()
    val release = kotlinx.coroutines.CompletableDeferred<Unit>()

    /** Set to have each switch fail with these words, as an agent's own error has them. */
    @Volatile var refusal: String? = null
  }

  /** By session id. Empty outside tests. */
  internal val modeProbes = ConcurrentHashMap<String, ModeProbe>()

  /** For tests: told of each tool server a session of Replay is given. Null outside tests: Replay keeps no session's secret beyond the session. */
  @Volatile internal var onTools: ((com.agentclientprotocol.model.McpServer.Stdio) -> Unit)? = null

  private const val STEERING = "_session/steering"

  /** The methods whose params [lastRequests] keeps. */
  private val RECORDED = setOf("initialize", "session/new", "session/resume", "session/options")

  /** What [lastRequests] keeps in place of the value of `mcpServers`. */
  internal const val REDACTED: String = "<redacted>"

  /**
   * For tests: the params of the last request of each method in [RECORDED] that a Replay agent got, by method. It
   * keeps [REDACTED] in place of the value of `mcpServers`: their environment holds a session's secret.
   */
  internal val lastRequests = ConcurrentHashMap<String, JsonObject>()

  /** For tests: the params of the last request of [method] that a Replay agent got. Null when it got none. */
  internal fun lastParams(method: String): JsonObject? = lastRequests[method]

  /** Keeps the params of [line] in [lastRequests] when it is a request of a method in [RECORDED]. */
  private fun record(line: String) {
    // A cheap look first: a prompt line can be long, and it is not parsed for nothing.
    if (RECORDED.none { "\"$it\"" in line }) return
    val message = try { kotlinx.serialization.json.Json.parseToJsonElement(line) as? JsonObject } catch (_: Exception) { null } ?: return
    val method = (message["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it in RECORDED } ?: return
    val params = message["params"] as? JsonObject ?: JsonObject(emptyMap())
    lastRequests[method] = JsonObject(if ("mcpServers" in params) params + ("mcpServers" to JsonPrimitive(REDACTED)) else params)
  }

  /** Replay's answer to `session/options` for [shape]; null when Replay has no such call. */
  private fun optionsAnswer(shape: ReplayShape?): JsonElement? {
    val modes = buildJsonObject {
      put("currentModeId", "auto")
      put("availableModes", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("id", "auto"); put("name", "Auto") }) })
    }
    return when (shape) {
      ReplayShape.OPTIONS -> buildJsonObject {
        put("modes", modes)
        put("configOptions", com.agentclientprotocol.rpc.ACPJson.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(SessionConfigOption.serializer()), REPLAY_OPTIONS))
      }
      ReplayShape.OPTIONS_NO_MODELS -> buildJsonObject { put("modes", modes) }
      else -> null
    }
  }

  /** The model and effort selects of [ReplayShape.OPTIONS], as a session of Replay offers them at its start. */
  private val REPLAY_OPTIONS = listOf(
    SessionConfigOption.Select(
      id = SessionConfigId("model"), name = "Model", category = SessionConfigOptionCategory.MODEL, currentValue = SessionConfigValueId(FAST),
      options = SessionConfigSelectOptions.Flat(listOf(SessionConfigSelectOption(SessionConfigValueId(FAST), "Replay Fast"), SessionConfigSelectOption(SessionConfigValueId(SLOW), "Replay Slow"))),
    ),
    SessionConfigOption.Select(
      id = SessionConfigId("effort"), name = "Effort", category = SessionConfigOptionCategory.THOUGHT_LEVEL, currentValue = SessionConfigValueId("low"),
      options = SessionConfigSelectOptions.Flat(listOf(SessionConfigSelectOption(SessionConfigValueId("low"), "Low"), SessionConfigSelectOption(SessionConfigValueId("high"), "High"))),
    ),
  )

  /** The option Replay adds for [ReplayShape.UNKNOWN_OPTION_KIND], as the library writes it before its kind is changed. */
  private val LATER_ON_WIRE = Regex("\"optionId\"\\s*:\\s*\"later\"\\s*,\\s*\"name\"\\s*:\\s*\"Ask me later\"\\s*,\\s*\"kind\"\\s*:\\s*\"reject_once\"")
  const val FAST = "replay-fast"
  const val SLOW = "replay-slow"

  /** [modelsAsConfigOption] makes the agent offer its models the way Claude's adapter does, as a config option. */
  fun connect(scope: CoroutineScope, modelsAsConfigOption: Boolean = false, shape: ReplayShape? = null): AgentConnection = AcpAgentConnection(scope) { connectionScope ->
    val clientToAgent = Channel<String>(Channel.UNLIMITED)
    val agentToClient = Channel<String>(Channel.UNLIMITED)
    if (shape == ReplayShape.EXIT_DURING_INITIALIZE) {
      // As a program that ends once it was greeted: it reads the greeting, answers nothing, and its output ends.
      connectionScope.launch(Dispatchers.IO) {
        clientToAgent.receive()
        agentToClient.close()
      }
      return@AcpAgentConnection StdioTransport(connectionScope, Dispatchers.IO, agentToClient.receiveAsFlow(), clientToAgent::send, "j3-replay-client")
    }
    // An option of a kind the protocol does not name: it travels as the agent wrote it.
    val toClient: suspend (String) -> Unit = if (shape != ReplayShape.UNKNOWN_OPTION_KIND) agentToClient::send
                                             else { line -> agentToClient.send(line.replace(LATER_ON_WIRE, "\"optionId\":\"later\",\"name\":\"Ask me later\",\"kind\":\"ask_later\"")) }
    val agentTransport = StdioTransport(connectionScope, Dispatchers.IO, clientToAgent.receiveAsFlow().onEach(::record), toClient, "j3-replay-agent")
    val agentProtocol = Protocol(connectionScope, agentTransport)
    val support = ReplaySupport(modelsAsConfigOption, shape, connectionScope)
    Agent(agentProtocol, support)
    // Steering is an extension of the protocol, as in the real adapters: a request the library has no method for.
    agentProtocol.setRequestHandlerRaw(AcpMethod.AcpRequestResponseMethod(STEERING, PromptRequest.serializer(), PromptResponse.serializer())) { request ->
      val params = request.params as? JsonObject
      val session = ((params?.get("sessionId") as? JsonPrimitive)?.content)?.let { support.sessions[it] }
      val text = (params?.get("prompt") as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.content }.joinToString(" ")
      buildJsonObject { put("outcome", if (session != null && session.steer(text)) "injected" else "promptRequired") }
    }
    optionsAnswer(shape)?.let { answer ->
      // Also an extension: the library has no method for it. A raw handler does not use the two serializers.
      agentProtocol.setRequestHandlerRaw(AcpMethod.AcpRequestResponseMethod("session/options", PromptRequest.serializer(), PromptResponse.serializer())) { answer }
    }
    agentProtocol.start()
    // Read as a real agent's lines are ([j3.agents.acp.normaliseIncoming]).
    StdioTransport(connectionScope, Dispatchers.IO, agentToClient.receiveAsFlow().map { j3.agents.acp.normaliseIncoming(it) }, clientToAgent::send, "j3-replay-client")
  }
}

private class ReplaySupport(
  private val modelsAsConfigOption: Boolean, private val shape: ReplayShape?,
  /** The scope of the connection: the work that a session does with no prompt runs in it, and ends with it. */
  private val scope: CoroutineScope,
) : AgentSupport {
  /** The sessions of this connection, by id, for requests that name one. */
  val sessions = ConcurrentHashMap<String, ReplaySession>()

  @OptIn(UnstableApi::class)
  override suspend fun initialize(clientInfo: ClientInfo): AgentInfo =
    // Announced the way the real adapters announce it.
    AgentInfo(_meta = buildJsonObject { putJsonObject("steering") { put("supported", true) } }, capabilities = AgentCapabilities(promptCapabilities = PromptCapabilities(image = true, embeddedContext = true),
                                                                                                                                        sessionCapabilities = if (shape == ReplayShape.NO_RESUME) SessionCapabilities() else SessionCapabilities(resume = SessionResumeCapabilities())))

  override suspend fun createSession(sessionParameters: SessionCreationParameters): AgentSession {
    if (shape == ReplayShape.AUTH_REQUIRED_AT_START) throw com.agentclientprotocol.protocol.JsonRpcException(j3.agents.AUTH_REQUIRED_CODE, "Authentication required")
    val id = "replay-" + UUID.randomUUID()
    ReplayAgent.remembered[id] = AtomicInteger()
    return ReplaySession(SessionId(id), modelsAsConfigOption, sessionParameters.cwd, shape, toolsOf(sessionParameters), scope).also { sessions[id] = it }
  }

  @UnstableApi
  override suspend fun resumeSession(sessionId: SessionId, sessionParameters: SessionCreationParameters): AgentSession {
    check(ReplayAgent.remembered.containsKey(sessionId.value)) { "Session ${sessionId.value} is not known." }
    return ReplaySession(sessionId, modelsAsConfigOption, sessionParameters.cwd, shape, toolsOf(sessionParameters), scope).also { sessions[sessionId.value] = it }
  }

  /** The stdio tool server the session was given, as it came over the protocol; null for none. */
  private fun toolsOf(parameters: SessionCreationParameters): com.agentclientprotocol.model.McpServer.Stdio? =
    parameters.mcpServers.filterIsInstance<com.agentclientprotocol.model.McpServer.Stdio>().firstOrNull()?.also { server -> ReplayAgent.onTools?.invoke(server) }
}

private class ReplaySession(
  override val sessionId: SessionId, private val modelsAsConfigOption: Boolean, private val cwd: String, private val shape: ReplayShape? = null,
  /** The stdio tool server of the session: Replay starts it, as an agent does, for a `talk:` line. */
  private val tools: com.agentclientprotocol.model.McpServer.Stdio? = null,
  /** The scope of the connection, for the work of a [ReplayStep.Later]. Null: such a step does nothing. */
  private val scope: CoroutineScope? = null,
) : AgentSession {
  /** Scenarios name files relative to the project; agents must send absolute paths, so they are placed under the session's folder. */
  private fun absolute(path: String) = if (path.startsWith("/")) path else cwd.trimEnd('/') + "/" + path

  private fun absolute(content: List<ToolCallContent>?) = content?.map { if (it is ToolCallContent.Diff) it.copy(path = absolute(it.path)) else it }

  private fun absolute(update: SessionUpdate): SessionUpdate = when (update) {
    is SessionUpdate.ToolCall -> update.copy(locations = update.locations.map { it.copy(path = absolute(it.path)) }, content = absolute(update.content).orEmpty())
    is SessionUpdate.ToolCallUpdate -> update.copy(locations = update.locations?.map { it.copy(path = absolute(it.path)) }, content = absolute(update.content))
    else -> update
  }

  /** Like real agents, Replay says which commands it has as soon as the session exists, before any prompt. */
  override suspend fun postInitialize() {
    currentCoroutineContext().client.notify(SessionUpdate.AvailableCommandsUpdate(listOf(
      AvailableCommand("compact", "Summarise the conversation to free up context", AvailableCommandInput.Unstructured("what to keep")),
      AvailableCommand("clear", "Start over with an empty conversation"),
      AvailableCommand("usage", "Show what this account has used"),
    )))
    if (shape == ReplayShape.ONE_MODEL_THEN_LIST) {
      kotlinx.coroutines.delay(200)
      offered = modelInfos
      currentCoroutineContext().client.notify(SessionUpdate.ConfigOptionUpdate(configOptions))
    }
  }

  @Volatile
  private var model = ReplayAgent.FAST

  @Volatile
  private var cancelled = false

  @Volatile
  private var mode = "auto"

  @Volatile
  private var effort = "low"

  /** Like Claude's adapter, Replay starts in a mode where it would decide for itself, and offers one that asks. */
  override val availableModes: List<SessionMode> = if (shape == ReplayShape.NO_MODES) emptyList() else listOf(
    SessionMode(SessionModeId("auto"), "Auto"), SessionMode(SessionModeId("ask"), "Ask"),
    SessionMode(SessionModeId("edits"), "Accept edits"), SessionMode(SessionModeId("plan"), "Plan"),
  )

  override val defaultMode: SessionModeId = SessionModeId("auto")

  override suspend fun setMode(modeId: SessionModeId, _meta: JsonElement?): SetSessionModeResponse {
    ReplayAgent.modeProbes[sessionId.value]?.let { probe ->
      probe.asked += modeId.value
      probe.reached.complete(Unit)
      probe.release.await()
      probe.refusal?.let { error(it) }
    }
    mode = modeId.value
    // The real ones say themselves which mode they are in now (tried on 2026-12-24), and a review waits for that.
    if (!ReplayAgent.modeProbes.containsKey(sessionId.value)) currentCoroutineContext().client.notify(SessionUpdate.CurrentModeUpdate(modeId))
    return SetSessionModeResponse()
  }

  private val modelInfos = listOf(ModelInfo(ModelId(ReplayAgent.FAST), "Replay Fast"), ModelInfo(ModelId(ReplayAgent.SLOW), "Replay Slow"))

  /** As an agent that lists one model at `session/new` and its whole list a moment later ([ReplayShape.ONE_MODEL_THEN_LIST]). */
  private val asOption = modelsAsConfigOption || shape == ReplayShape.ONE_MODEL_THEN_LIST

  /** The models the option offers now: one of them until [postInitialize] has sent the whole list, for that shape. */
  @Volatile
  private var offered: List<ModelInfo> = if (shape == ReplayShape.ONE_MODEL_THEN_LIST) modelInfos.take(1) else modelInfos

  override val availableModels: List<ModelInfo> = if (asOption || shape == ReplayShape.NO_MODELS) emptyList() else modelInfos

  override val defaultModel: ModelId = ModelId(ReplayAgent.FAST)

  override suspend fun setModel(modelId: ModelId, _meta: JsonElement?): SetSessionModelResponse {
    model = checked(modelId.value)
    return SetSessionModelResponse()
  }

  /** The model [id] when Replay runs it: one of its list, or another `replay-` model, which it does not list. It refuses any other. */
  private fun checked(id: String): String =
    if (id.startsWith("replay-")) id
    else throw com.agentclientprotocol.protocol.JsonRpcException(-32602, "Invalid value for config option model: $id. Model '$id' not found")

  /** What the model option holds: the list, and the model that runs when the list lacks it, as Claude's adapter does. */
  private fun rows(): List<ModelInfo> = if (offered.any { it.modelId.value == model }) offered else offered + ModelInfo(ModelId(model), model)

  override val configOptions: List<SessionConfigOption>
    get() = if (!asOption || shape == ReplayShape.NO_MODELS) emptyList() else listOf(
      SessionConfigOption.Select(
        id = SessionConfigId("model"),
        name = "Model",
        category = SessionConfigOptionCategory.MODEL,
        currentValue = SessionConfigValueId(model),
        options = SessionConfigSelectOptions.Flat(rows().map { SessionConfigSelectOption(SessionConfigValueId(it.modelId.value), it.name) }),
      ),
      SessionConfigOption.Select(
        id = SessionConfigId("effort"),
        name = "Effort",
        category = SessionConfigOptionCategory.THOUGHT_LEVEL,
        currentValue = SessionConfigValueId(effort),
        options = SessionConfigSelectOptions.Flat(listOf(
          SessionConfigSelectOption(SessionConfigValueId("low"), "Low"),
          SessionConfigSelectOption(SessionConfigValueId("high"), "High"),
        )),
      ),
    )

  override suspend fun setConfigOption(configId: SessionConfigId, value: SessionConfigOptionValue, _meta: JsonElement?): SetSessionConfigOptionResponse {
    if (configId.value == "model" && value is SessionConfigOptionValue.StringValue) model = checked(value.value)
    if (configId.value == "effort" && value is SessionConfigOptionValue.StringValue) effort = value.value
    return SetSessionConfigOptionResponse(configOptions = configOptions)
  }

  private val steerLock = Any()
  private var playing = false
  private val steered = ArrayList<String>()

  /** Takes [text] into the turn that is running; false when none is, and then nothing is kept of it. */
  fun steer(text: String): Boolean = synchronized(steerLock) {
    if (playing) steered += text
    playing
  }

  /** What was steered in since the last look, echoed as the agent's next words. [last] ends the turn for steering. */
  private suspend fun FlowCollector<Event>.echoSteered(last: Boolean = false) {
    val texts = synchronized(steerLock) {
      if (last) playing = false
      steered.toList().also { steered.clear() }
    }
    for (text in texts) emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text("[steered: $text] "))))
  }

  override suspend fun prompt(content: List<ContentBlock>, _meta: JsonElement?): Flow<Event> = flow {
    // As Antigravity answers a message before its user signed in.
    if (shape == ReplayShape.AUTH_REQUIRED) throw com.agentclientprotocol.protocol.JsonRpcException(j3.agents.AUTH_REQUIRED_CODE, "Authentication required")
    cancelled = false
    val heard = content.filterIsInstance<ContentBlock.Text>().joinToString(" ") { it.text }
    // A conversation handed over by j3 comes before the message itself: the message is what picks the scenario.
    // And so does what j3 says of the thread's notes ([ReplayTalk.withoutNotes]).
    // Quotes first: nothing a quoted line says is a line of j3's, also not the end of a conversation handed over.
    val unquoted = heard.lines().filterNot { it.startsWith(">") || it.startsWith(j3.sessions.QUOTE_START) }.joinToString("\n")
    // The project's rules stand first of all, between their two marks.
    val unruled = if (unquoted.startsWith(j3.permissions.rules.RULES_PREFACE_FIRST)) unquoted.substringAfter(j3.permissions.rules.RULES_PREFACE_LAST + "\n\n", "") else unquoted
    // j3's note about a thread this thread started: the turn ends, and the agent says nothing.
    if (ReplayTalk.isNote(heard)) {
      emit(Event.PromptResponseEvent(PromptResponse(StopReason.END_TURN)))
      return@flow
    }
    // A message of another thread, as j3 hands it over: its own text picks the scenario.
    val from = ReplayTalk.received(heard)
    val prompt = from?.second ?: unruled.substringAfterLast(j3.sessions.HANDOFF_END).let(ReplayTalk::withoutNotes)
    val seen = ReplayAgent.remembered.getOrPut(sessionId.value) { AtomicInteger() }.incrementAndGet()
    val talk = prompt.trim().lines().filter { it.isNotBlank() }
    if (talk.isNotEmpty() && (prompt.trim() == "talk-back" || talk.all { it.trim().startsWith("talk:") })) {
      synchronized(steerLock) { playing = true }
      val finished = try {
        playTalk(talk, from?.first)
      }
      finally {
        echoSteered(last = true)
      }
      emit(Event.PromptResponseEvent(PromptResponse(if (finished) StopReason.END_TURN else StopReason.CANCELLED)))
      return@flow
    }
    if (prompt.trim() == "count") {
      // Says how many prompts this session has seen, so a test can tell a resumed session from a new one.
      emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text(seen.toString()))))
      emit(Event.PromptResponseEvent(PromptResponse(StopReason.END_TURN)))
      return@flow
    }
    if (prompt.trim() == "echo") {
      // Says back everything it was sent, so a test can see what reached the agent beside the message.
      emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text(heard))))
      emit(Event.PromptResponseEvent(PromptResponse(StopReason.END_TURN)))
      return@flow
    }
    if (prompt.trim() == "attached") {
      // Says what the message was made of, block by block, so a test can see what reached the agent.
      val parts = content.joinToString(", ") { block ->
        when (block) {
          is ContentBlock.Text -> "text"
          is ContentBlock.Image -> "image ${block.mimeType} ${java.util.Base64.getDecoder().decode(block.data).size} bytes"
          is ContentBlock.ResourceLink -> "file ${block.name} ${block.uri}"
          else -> "other"
        }
      }
      emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text(parts))))
      emit(Event.PromptResponseEvent(PromptResponse(StopReason.END_TURN)))
      return@flow
    }
    if (prompt.trim() == "commands" || prompt.trim() == "no-commands") {
      // Sends its command list again, changed, the way an agent does when its commands change during a session.
      val commands = if (prompt.trim() == "no-commands") emptyList() else listOf(
        AvailableCommand("compact", "Summarise the conversation to free up context"),
        AvailableCommand("review", "Review the changes in this folder"),
      )
      emit(Event.SessionUpdateEvent(SessionUpdate.AvailableCommandsUpdate(commands)))
      emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text("${commands.size} commands"))))
      emit(Event.PromptResponseEvent(PromptResponse(StopReason.END_TURN)))
      return@flow
    }
    if (prompt.trim() == "usage") {
      // Reports usage the way a real agent does: as an update beside the answer, with the limit in Claude's form.
      val limit = kotlinx.serialization.json.Json.parseToJsonElement(
        """{"_claude/rateLimit":{"status":"allowed","rateLimitType":"five_hour","resetsAt":1800007800,"utilization":0.42}}""")
      // An agent that reports no usage answers in words alone.
      if (shape != ReplayShape.NO_USAGE) emit(Event.SessionUpdateEvent(SessionUpdate.UsageUpdate(24_300, 200_000, com.agentclientprotocol.model.Cost(0.42, "USD"), limit)))
      emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text("**5-hour limit** — 42%"))))
      emit(Event.PromptResponseEvent(PromptResponse(StopReason.END_TURN)))
      return@flow
    }
    if (prompt.trim() == "limit") {
      // Stopped by the account's limit, the way Claude's adapter tells it: a rejected window that resets in two
      // minutes, beside the answer, and a turn that ends as a refusal.
      val resets = System.currentTimeMillis() / 1000 + 120
      val limit = kotlinx.serialization.json.Json.parseToJsonElement(
        """{"_claude/rateLimit":{"status":"rejected","rateLimitType":"five_hour","resetsAt":$resets,"utilization":1.0}}""")
      emit(Event.SessionUpdateEvent(SessionUpdate.UsageUpdate(180_000, 200_000, com.agentclientprotocol.model.Cost(1.87, "USD"), limit)))
      emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text("You have reached your 5-hour limit."))))
      emit(Event.PromptResponseEvent(PromptResponse(StopReason.REFUSAL)))
      return@flow
    }
    if (prompt.trim().startsWith("/model ")) {
      // As a `/model` typed in Claude Code: the session switches, and the client is told in a config update.
      model = checked(prompt.trim().removePrefix("/model ").trim())
      if (asOption) emit(Event.SessionUpdateEvent(SessionUpdate.ConfigOptionUpdate(configOptions)))
      emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text("Set model to $model"))))
      emit(Event.PromptResponseEvent(PromptResponse(StopReason.END_TURN)))
      return@flow
    }
    if (prompt.trim() in setOf("model", "mode", "effort", "pwd")) {
      // Says which model, mode, effort or folder the session has, so a test can see what reached the agent.
      val answer = when (prompt.trim()) { "model" -> model; "mode" -> mode; "pwd" -> cwd; else -> effort }
      emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text(answer))))
      emit(Event.PromptResponseEvent(PromptResponse(StopReason.END_TURN)))
      return@flow
    }
    synchronized(steerLock) { playing = true }
    val finished = try {
      play(ReplayScenarios.byPrompt(prompt))
    }
    finally {
      // A message taken in the turn's last moment is still answered within the turn.
      echoSteered(last = true)
    }
    emit(Event.PromptResponseEvent(PromptResponse(if (finished) StopReason.END_TURN else StopReason.CANCELLED)))
  }

  /**
   * Calls j3's tools as the [lines] say, each as a tool call of its own: `talk: <tool> <arguments as JSON>`, or
   * `talk-back`, which sends `talk-back` to the thread called [fromTitle] (the one whose message this turn answers).
   * False when the turn was cancelled part-way.
   */
  private suspend fun FlowCollector<Event>.playTalk(lines: List<String>, fromTitle: String?): Boolean {
    val server = tools
    if (server == null) {
      emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text("j3 gave this session no tools."))))
      return true
    }
    for (line in lines) {
      if (cancelled) return false
      val call = if (line.trim() == "talk-back") {
        val list = kotlinx.coroutines.withContext(Dispatchers.IO) { ReplayTalk.call(server, j3.talk.TOOL_LIST, JsonObject(emptyMap())) }.first
        val to = fromTitle?.let { ReplayTalk.idOf(list, it) }
        if (to == null) null else j3.talk.TOOL_SEND to buildJsonObject { put("to", to); put("text", "talk-back") }
      }
      else ReplayTalk.parse(line)
      if (call == null) {
        emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text("No thread to answer. "))))
        continue
      }
      val id = ToolCallId("talk-${UUID.randomUUID()}")
      emit(Event.SessionUpdateEvent(SessionUpdate.ToolCall(id, "j3 · ${call.first}", ToolKind.OTHER, ToolCallStatus.IN_PROGRESS)))
      val (reply, failed) = kotlinx.coroutines.withContext(Dispatchers.IO) { ReplayTalk.call(server, call.first, call.second) }
      emit(Event.SessionUpdateEvent(SessionUpdate.ToolCallUpdate(
        id, status = if (failed) ToolCallStatus.FAILED else ToolCallStatus.COMPLETED, content = listOf(ToolCallContent.Content(ContentBlock.Text(reply))),
      )))
    }
    emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text("Done."))))
    return true
  }

  /** Sends the request of [step] through [client] and waits for the answer. True when the answer allows the call. */
  private suspend fun asks(client: com.agentclientprotocol.common.ClientSessionOperations, step: ReplayStep.Ask): Boolean {
    val response = client.requestPermissions(
      SessionUpdate.ToolCallUpdate(
        ToolCallId(step.toolCallId), title = step.title, kind = step.kind, rawInput = step.rawInput,
        locations = step.locations.takeIf { it.isNotEmpty() }?.map { ToolCallLocation(absolute(it)) },
        _meta = step.parent?.let { ReplayScenarios.claudeMeta(null, it) },
      ),
      listOf(
        // Listed first, as real agents do: j3 must not pick it when approving on the user's behalf.
        PermissionOption(PermissionOptionId("always"), "Always allow", PermissionOptionKind.ALLOW_ALWAYS),
        PermissionOption(PermissionOptionId("allow"), "Allow", PermissionOptionKind.ALLOW_ONCE),
        PermissionOption(PermissionOptionId("reject"), "Reject", PermissionOptionKind.REJECT_ONCE),
      ) + if (shape != ReplayShape.UNKNOWN_OPTION_KIND) emptyList() else listOf(PermissionOption(PermissionOptionId("later"), "Ask me later", PermissionOptionKind.REJECT_ONCE)),
    )
    val outcome = response.outcome
    return outcome is RequestPermissionOutcome.Selected && outcome.optionId.value in setOf("allow", "always")
  }

  /**
   * Plays [steps] with no prompt open: each update and each request goes through [client]. It stops after a Stop.
   * Only [ReplayStep.Send] and [ReplayStep.Ask] are played.
   */
  private suspend fun playLater(client: com.agentclientprotocol.common.ClientSessionOperations, steps: List<ReplayStep>) {
    for (step in steps) {
      if (cancelled) return
      when (step) {
        is ReplayStep.Send -> client.notify(absolute(step.update))
        is ReplayStep.Ask -> playLater(client, if (asks(client, step)) step.allowed else step.refused)
        // Later still: after the steps before it, in order.
        is ReplayStep.Later -> {
          delay(step.afterMs)
          playLater(client, step.steps)
        }
        else -> {}
      }
    }
  }

  /** Returns false when the turn was cancelled part-way. */
  @OptIn(UnstableApi::class)
  private suspend fun FlowCollector<Event>.play(steps: List<ReplayStep>): Boolean {
    for (step in steps) {
      if (cancelled) return false
      if (model == ReplayAgent.SLOW) delay(40)
      echoSteered()
      when (step) {
        is ReplayStep.Send -> emit(Event.SessionUpdateEvent(absolute(step.update)))
        is ReplayStep.Ask -> {
          // What the agent says of the tool call while its request is open goes out beside the request.
          val client = currentCoroutineContext().client
          val late = if (step.meanwhile.isEmpty()) null else CoroutineScope(currentCoroutineContext()).launch {
            delay(step.meanwhileAfterMs)
            for (update in step.meanwhile) client.notify(absolute(update))
          }
          val allowed = try {
            asks(client, step)
          }
          finally {
            late?.cancel()
          }
          if (!play(if (allowed) step.allowed else step.refused)) return false
        }
        is ReplayStep.Later -> {
          // The client of the prompt is taken now: it sends after the result of the prompt also.
          val client = currentCoroutineContext().client
          scope?.launch {
            delay(step.afterMs)
            playLater(client, step.steps)
          }
        }
        is ReplayStep.Hold -> {
          val until = System.nanoTime() + step.ms * 1_000_000
          while (System.nanoTime() < until) {
            if (cancelled) return false
            echoSteered()
            delay(50)
          }
        }
        is ReplayStep.PlanReview -> {
          if (mode != "plan") {
            emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text("No plan to review: this thread is not in Plan mode."))))
            continue
          }
          val id = ToolCallId(step.toolCallId)
          if (!step.unannounced) emit(Event.SessionUpdateEvent(SessionUpdate.ToolCall(
            id, "Ready to code?", ToolKind.SWITCH_MODE, ToolCallStatus.PENDING, content = listOf(ToolCallContent.Content(ContentBlock.Text(step.plan))),
          )))
          val response = currentCoroutineContext().client.requestPermissions(
            SessionUpdate.ToolCallUpdate(
              id, title = "Ready to code?", kind = ToolKind.SWITCH_MODE,
              rawInput = if (step.unannounced) buildJsonObject { put("plan", step.plan) } else null,
            ),
            listOf(
              // The lasting choice is listed first: the card must still not make it the default.
              PermissionOption(PermissionOptionId("exit-plan-accept-edits"), "Yes, accept edits", PermissionOptionKind.ALLOW_ALWAYS),
              PermissionOption(PermissionOptionId("exit-plan-default"), "Yes, approve edits by hand", PermissionOptionKind.ALLOW_ONCE),
              PermissionOption(PermissionOptionId("keep-planning"), "Keep planning", PermissionOptionKind.REJECT_ONCE),
            ),
          )
          val chosen = (response.outcome as? RequestPermissionOutcome.Selected)?.optionId?.value
          val next = when (chosen) { "exit-plan-default" -> "ask"; "exit-plan-accept-edits" -> "edits"; else -> null }
          val then = when {
            next != null -> {
              mode = next
              listOf(SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.COMPLETED), SessionUpdate.CurrentModeUpdate(SessionModeId(next)),
                     SessionUpdate.AgentMessageChunk(ContentBlock.Text("Going ahead in $next mode.")))
            }
            chosen != null -> listOf(SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.FAILED), SessionUpdate.AgentMessageChunk(ContentBlock.Text("Still planning.")))
            // Dismissed: nothing was decided.
            else -> emptyList()
          }
          for (update in then) emit(Event.SessionUpdateEvent(update))
        }
        is ReplayStep.Question -> {
          val request = CreateElicitationRequest(ElicitationScope.Session(sessionId), ElicitationMode.Form(step.schema), step.message)
          val action = currentCoroutineContext().client.createElicitation(request).action
          ReplayAgent.questionModes[sessionId.value] = mode
          ReplayAgent.questionOutcomes[sessionId.value] = when (action) {
            is ElicitationAction.Accept -> "accept"
            ElicitationAction.Decline -> "decline"
            ElicitationAction.Cancel -> "cancel"
          }
          // Repeats what it was told, field by field, so a test and a person can see what reached the agent.
          val told = (action as? ElicitationAction.Accept)?.content.orEmpty().entries.joinToString("; ") { (id, value) ->
            "$id = " + when (value) {
              is ElicitationContentValue.StringValue -> value.value
              is ElicitationContentValue.StringArrayValue -> value.value.joinToString(", ")
              is ElicitationContentValue.IntegerValue -> value.value.toString()
              is ElicitationContentValue.NumberValue -> value.value.toString()
              is ElicitationContentValue.BooleanValue -> value.value.toString()
            }
          }
          val next = if (action is ElicitationAction.Accept) listOf(ReplayStep.Send(SessionUpdate.AgentMessageChunk(ContentBlock.Text("You answered: $told")))) else step.unanswered
          if (!play(next)) return false
        }
      }
    }
    return true
  }

  override suspend fun cancel() {
    cancelled = true
  }
}
