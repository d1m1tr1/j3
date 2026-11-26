package j3.agents.replay

import com.agentclientprotocol.agent.Agent
import com.agentclientprotocol.agent.AgentInfo
import com.agentclientprotocol.agent.AgentSession
import com.agentclientprotocol.agent.AgentSupport
import com.agentclientprotocol.agent.client
import com.agentclientprotocol.client.ClientInfo
import com.agentclientprotocol.common.Event
import com.agentclientprotocol.common.SessionCreationParameters
import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.ModelId
import com.agentclientprotocol.model.ModelInfo
import com.agentclientprotocol.model.PermissionOption
import com.agentclientprotocol.model.PermissionOptionId
import com.agentclientprotocol.model.PermissionOptionKind
import com.agentclientprotocol.model.PromptResponse
import com.agentclientprotocol.model.RequestPermissionOutcome
import com.agentclientprotocol.model.SessionId
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.SetSessionModelResponse
import com.agentclientprotocol.model.StopReason
import com.agentclientprotocol.model.ToolCallId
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

/**
 * An agent that plays recorded turns instead of calling a model, so the chat can be exercised for free.
 * It is a real protocol agent running inside the app: its messages are encoded, sent over an in-memory pipe and
 * decoded by the same [AcpAgentConnection] that talks to real agents.
 */
object ReplayAgent {
  const val FAST = "replay-fast"
  const val SLOW = "replay-slow"

  fun connect(scope: CoroutineScope): AgentConnection = AcpAgentConnection(scope) { connectionScope ->
    val clientToAgent = Channel<String>(Channel.UNLIMITED)
    val agentToClient = Channel<String>(Channel.UNLIMITED)
    val agentTransport = StdioTransport(connectionScope, Dispatchers.IO, clientToAgent.receiveAsFlow(), agentToClient::send, "j3-replay-agent")
    val agentProtocol = Protocol(connectionScope, agentTransport)
    Agent(agentProtocol, ReplaySupport())
    agentProtocol.start()
    StdioTransport(connectionScope, Dispatchers.IO, agentToClient.receiveAsFlow(), clientToAgent::send, "j3-replay-client")
  }
}

private class ReplaySupport : AgentSupport {
  override suspend fun initialize(clientInfo: ClientInfo): AgentInfo = AgentInfo()

  override suspend fun createSession(sessionParameters: SessionCreationParameters): AgentSession =
    ReplaySession(SessionId("replay-" + UUID.randomUUID()))
}

private class ReplaySession(override val sessionId: SessionId) : AgentSession {
  @Volatile
  private var model = ReplayAgent.FAST

  @Volatile
  private var cancelled = false

  override val availableModels: List<ModelInfo> = listOf(
    ModelInfo(ModelId(ReplayAgent.FAST), "Replay Fast"),
    ModelInfo(ModelId(ReplayAgent.SLOW), "Replay Slow"),
  )

  override val defaultModel: ModelId = ModelId(ReplayAgent.FAST)

  override suspend fun setModel(modelId: ModelId, _meta: JsonElement?): SetSessionModelResponse {
    model = modelId.value
    return SetSessionModelResponse()
  }

  override suspend fun prompt(content: List<ContentBlock>, _meta: JsonElement?): Flow<Event> = flow {
    cancelled = false
    val prompt = content.filterIsInstance<ContentBlock.Text>().joinToString(" ") { it.text }
    val finished = play(ReplayScenarios.byPrompt(prompt))
    emit(Event.PromptResponseEvent(PromptResponse(if (finished) StopReason.END_TURN else StopReason.CANCELLED)))
  }

  /** Returns false when the turn was cancelled part-way. */
  private suspend fun FlowCollector<Event>.play(steps: List<ReplayStep>): Boolean {
    for (step in steps) {
      if (cancelled) return false
      if (model == ReplayAgent.SLOW) delay(40)
      when (step) {
        is ReplayStep.Send -> emit(Event.SessionUpdateEvent(step.update))
        is ReplayStep.Ask -> {
          val response = currentCoroutineContext().client.requestPermissions(
            SessionUpdate.ToolCallUpdate(ToolCallId(step.toolCallId), title = step.title),
            listOf(
              PermissionOption(PermissionOptionId("allow"), "Allow", PermissionOptionKind.ALLOW_ONCE),
              PermissionOption(PermissionOptionId("reject"), "Reject", PermissionOptionKind.REJECT_ONCE),
            ),
          )
          val outcome = response.outcome
          val allowed = outcome is RequestPermissionOutcome.Selected && outcome.optionId.value == "allow"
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
