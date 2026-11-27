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
import com.agentclientprotocol.model.AgentCapabilities
import com.agentclientprotocol.model.AvailableCommand
import com.agentclientprotocol.model.AvailableCommandInput
import com.agentclientprotocol.model.ContentBlock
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
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.json.JsonElement
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * An agent that plays recorded turns instead of calling a model, so the chat can be exercised for free.
 * It is a real protocol agent running inside the app: its messages are encoded, sent over an in-memory pipe and
 * decoded by the same [AcpAgentConnection] that talks to real agents.
 */
object ReplayAgent {
  /** Sessions this agent still "remembers": session id to the number of prompts it has seen. Lives as long as the app. */
  internal val remembered = ConcurrentHashMap<String, AtomicInteger>()

  /** Makes the agent lose a session, the way a real one does when its history is gone. */
  fun forget(sessionId: String) {
    remembered.remove(sessionId)
  }

  const val FAST = "replay-fast"
  const val SLOW = "replay-slow"

  /** [modelsAsConfigOption] makes the agent offer its models the way Claude's adapter does, as a config option. */
  fun connect(scope: CoroutineScope, modelsAsConfigOption: Boolean = false): AgentConnection = AcpAgentConnection(scope) { connectionScope ->
    val clientToAgent = Channel<String>(Channel.UNLIMITED)
    val agentToClient = Channel<String>(Channel.UNLIMITED)
    val agentTransport = StdioTransport(connectionScope, Dispatchers.IO, clientToAgent.receiveAsFlow(), agentToClient::send, "j3-replay-agent")
    val agentProtocol = Protocol(connectionScope, agentTransport)
    Agent(agentProtocol, ReplaySupport(modelsAsConfigOption))
    agentProtocol.start()
    StdioTransport(connectionScope, Dispatchers.IO, agentToClient.receiveAsFlow(), clientToAgent::send, "j3-replay-client")
  }
}

private class ReplaySupport(private val modelsAsConfigOption: Boolean) : AgentSupport {
  @OptIn(UnstableApi::class)
  override suspend fun initialize(clientInfo: ClientInfo): AgentInfo =
    AgentInfo(capabilities = AgentCapabilities(promptCapabilities = PromptCapabilities(image = true, embeddedContext = true), sessionCapabilities = SessionCapabilities(resume = SessionResumeCapabilities())))

  override suspend fun createSession(sessionParameters: SessionCreationParameters): AgentSession {
    val id = "replay-" + UUID.randomUUID()
    ReplayAgent.remembered[id] = AtomicInteger()
    return ReplaySession(SessionId(id), modelsAsConfigOption, sessionParameters.cwd)
  }

  @UnstableApi
  override suspend fun resumeSession(sessionId: SessionId, sessionParameters: SessionCreationParameters): AgentSession {
    check(ReplayAgent.remembered.containsKey(sessionId.value)) { "Session ${sessionId.value} is not known." }
    return ReplaySession(sessionId, modelsAsConfigOption, sessionParameters.cwd)
  }
}

private class ReplaySession(override val sessionId: SessionId, private val modelsAsConfigOption: Boolean, private val cwd: String) : AgentSession {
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
  override val availableModes: List<SessionMode> = listOf(SessionMode(SessionModeId("auto"), "Auto"), SessionMode(SessionModeId("ask"), "Ask"))

  override val defaultMode: SessionModeId = SessionModeId("auto")

  override suspend fun setMode(modeId: SessionModeId, _meta: JsonElement?): SetSessionModeResponse {
    mode = modeId.value
    return SetSessionModeResponse()
  }

  private val modelInfos = listOf(ModelInfo(ModelId(ReplayAgent.FAST), "Replay Fast"), ModelInfo(ModelId(ReplayAgent.SLOW), "Replay Slow"))

  override val availableModels: List<ModelInfo> = if (modelsAsConfigOption) emptyList() else modelInfos

  override val defaultModel: ModelId = ModelId(ReplayAgent.FAST)

  override suspend fun setModel(modelId: ModelId, _meta: JsonElement?): SetSessionModelResponse {
    model = modelId.value
    return SetSessionModelResponse()
  }

  override val configOptions: List<SessionConfigOption>
    get() = if (!modelsAsConfigOption) emptyList() else listOf(
      SessionConfigOption.Select(
        id = SessionConfigId("model"),
        name = "Model",
        category = SessionConfigOptionCategory.MODEL,
        currentValue = SessionConfigValueId(model),
        options = SessionConfigSelectOptions.Flat(modelInfos.map { SessionConfigSelectOption(SessionConfigValueId(it.modelId.value), it.name) }),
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
    if (configId.value == "model" && value is SessionConfigOptionValue.StringValue) model = value.value
    if (configId.value == "effort" && value is SessionConfigOptionValue.StringValue) effort = value.value
    return SetSessionConfigOptionResponse(configOptions = configOptions)
  }

  override suspend fun prompt(content: List<ContentBlock>, _meta: JsonElement?): Flow<Event> = flow {
    cancelled = false
    val prompt = content.filterIsInstance<ContentBlock.Text>().joinToString(" ") { it.text }
    val seen = ReplayAgent.remembered.getOrPut(sessionId.value) { AtomicInteger() }.incrementAndGet()
    if (prompt.trim() == "count") {
      // Says how many prompts this session has seen, so a test can tell a resumed session from a new one.
      emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text(seen.toString()))))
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
      emit(Event.SessionUpdateEvent(SessionUpdate.UsageUpdate(24_300, 200_000, com.agentclientprotocol.model.Cost(0.42, "USD"), limit)))
      emit(Event.SessionUpdateEvent(SessionUpdate.AgentMessageChunk(ContentBlock.Text("**5-hour limit** — 42%"))))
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
    val finished = play(ReplayScenarios.byPrompt(prompt))
    emit(Event.PromptResponseEvent(PromptResponse(if (finished) StopReason.END_TURN else StopReason.CANCELLED)))
  }

  /** Returns false when the turn was cancelled part-way. */
  private suspend fun FlowCollector<Event>.play(steps: List<ReplayStep>): Boolean {
    for (step in steps) {
      if (cancelled) return false
      if (model == ReplayAgent.SLOW) delay(40)
      when (step) {
        is ReplayStep.Send -> emit(Event.SessionUpdateEvent(absolute(step.update)))
        is ReplayStep.Ask -> {
          val response = currentCoroutineContext().client.requestPermissions(
            SessionUpdate.ToolCallUpdate(
              ToolCallId(step.toolCallId), title = step.title, kind = step.kind,
              locations = step.locations.takeIf { it.isNotEmpty() }?.map { ToolCallLocation(absolute(it)) },
            ),
            listOf(
              // Listed first, as real agents do: j3 must not pick it when approving on the user's behalf.
              PermissionOption(PermissionOptionId("always"), "Always allow", PermissionOptionKind.ALLOW_ALWAYS),
              PermissionOption(PermissionOptionId("allow"), "Allow", PermissionOptionKind.ALLOW_ONCE),
              PermissionOption(PermissionOptionId("reject"), "Reject", PermissionOptionKind.REJECT_ONCE),
            ),
          )
          val outcome = response.outcome
          val allowed = outcome is RequestPermissionOutcome.Selected && outcome.optionId.value in setOf("allow", "always")
          if (!play(if (allowed) step.allowed else step.refused)) return false
        }
      }
    }
    return true
  }

  override suspend fun cancel() {
    cancelled = true
  }
}
