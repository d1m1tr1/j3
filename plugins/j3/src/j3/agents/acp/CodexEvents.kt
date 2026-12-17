package j3.agents.acp

import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallStatus
import com.agentclientprotocol.model.ToolKind
import com.agentclientprotocol.rpc.JsonRpcNotification
import com.agentclientprotocol.rpc.JsonRpcResponse
import com.agentclientprotocol.rpc.JsonRpcSuccessResponse
import com.agentclientprotocol.rpc.MethodName
import j3.agents.CodexUpdate
import j3.agents.ToolStatus
import j3.threads.CodexBackground
import j3.threads.CodexStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

private val codexJson = Json { ignoreUnknownKeys = true }

/** Read only tool notifications from this session. The SDK still receives all unrelated traffic. */
internal class CodexEvents {
  private val tracker = CodexBackground()
  private var starts = emptyList<CodexStart>()
  private var pendingStarts: CompletableDeferred<Unit>? = null
  private data class Delivery(val ready: CompletableDeferred<Unit>?, val update: CodexUpdate)
  private val deliveries = Channel<Delivery>(200)
  val updates = deliveries.receiveAsFlow().map {
    it.ready?.await()
    it.update
  }

  fun tool(message: JsonRpcNotification, session: String): SessionUpdate? {
    if (message.method != MethodName("session/update")) return null
    val params = message.params as? JsonObject ?: return null
    if (params["sessionId"] != JsonPrimitive(session)) return null
    val update = params["update"] as? JsonObject ?: return null
    val type = (update["sessionUpdate"] as? JsonPrimitive)?.content
    if (type != "tool_call" && type != "tool_call_update") return null
    return try { codexJson.decodeFromJsonElement<SessionUpdate>(update) }
    catch (_: IllegalArgumentException) { null }
  }

  private data class Header(val title: String?, val kind: ToolKind?)
  private val headers = LinkedHashMap<String, Header>()

  /** An update can give the call's input without repeating its title or kind. */
  fun note(update: SessionUpdate, inPrompt: Boolean): Boolean {
    fun read(id: String, title: String?, kind: ToolKind?, status: ToolCallStatus?, input: JsonElement?, first: Boolean): Boolean {
      val before = if (first) null else headers[id]
      val name = title ?: before?.title
      val type = kind ?: before?.kind
      if (id.length <= 256) {
        headers[id] = Header(name?.take(160), type)
        if (headers.size > 200) headers.remove(headers.keys.first())
      }
      val state = when (status) {
        ToolCallStatus.IN_PROGRESS -> ToolStatus.RUNNING
        ToolCallStatus.COMPLETED -> ToolStatus.DONE
        ToolCallStatus.FAILED -> ToolStatus.FAILED
        ToolCallStatus.PENDING -> ToolStatus.PENDING
        null -> null
      }
      val route = tracker.note(codexCall(id, name, type?.name?.lowercase(), state, input, fresh = first), inPrompt)
      if (route.ends.isNotEmpty()) deliveries.trySend(Delivery(pendingStarts, CodexUpdate(route.ends)))
      return route.consume
    }
    return when (update) {
      is SessionUpdate.ToolCall -> read(update.toolCallId.value, update.title, update.kind, update.status, update.rawInput, true)
      is SessionUpdate.ToolCallUpdate -> read(update.toolCallId.value, update.title, update.kind, update.status, update.rawInput, false)
      else -> false
    }
  }

  /** The wire result can precede the SDK reader by several updates. Set ownership here. */
  fun result(message: JsonRpcResponse) {
    val result = (message as? JsonRpcSuccessResponse)?.result as? JsonObject ?: return
    val reason = (result["stopReason"] as? JsonPrimitive)?.content ?: return
    starts = tracker.finish(reason, commands = false)
    if (starts.isNotEmpty()) pendingStarts = CompletableDeferred()
  }

  fun takeStarts() = starts.also { starts = emptyList() }

  fun installed() {
    pendingStarts?.complete(Unit)
    pendingStarts = null
  }

  fun abortPending() {
    tracker.resetTurn()
    if (starts.isNotEmpty()) {
      starts = emptyList()
      installed()
    }
  }

  fun close() {
    abortPending()
    installed()
    deliveries.close()
  }
}
