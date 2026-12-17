package j3.agents.acp

import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallContent
import com.agentclientprotocol.model.ToolCallStatus
import com.agentclientprotocol.model.ToolKind
import com.agentclientprotocol.rpc.JsonRpcNotification
import com.agentclientprotocol.rpc.JsonRpcResponse
import com.agentclientprotocol.rpc.JsonRpcSuccessResponse
import com.agentclientprotocol.rpc.MethodName
import j3.agents.CodexUpdate
import j3.agents.ToolStatus
import j3.sessions.TAIL_MAX_BYTES
import j3.sessions.TailRead
import j3.sessions.commandTail
import j3.threads.CodexBackground
import j3.threads.CodexStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

private val codexJson = Json { ignoreUnknownKeys = true }
private const val DELIVERY_LIMIT = 400

/** Read only tool notifications from this session. The SDK still receives all unrelated traffic. */
internal class CodexEvents {
  private val tracker = CodexBackground()
  private var starts = emptyList<CodexStart>()
  private var pendingStarts: CompletableDeferred<Unit>? = null
  private data class Delivery(val ready: CompletableDeferred<Unit>?, val update: CodexUpdate)
  private val deliveries = ArrayDeque<Delivery>()
  private val available = Channel<Unit>(Channel.CONFLATED)
  private var draining: CompletableDeferred<Unit>? = null

  suspend fun awaitUpdates() {
    synchronized(deliveries) { draining }?.await()
  }

  val updates = flow {
    for (signal in available) {
      while (true) {
        val delivery = synchronized(deliveries) { deliveries.removeFirstOrNull() } ?: break
        try {
          delivery.ready?.await()
          emit(delivery.update)
        }
        finally {
          val done = synchronized(deliveries) {
            if (deliveries.isEmpty()) draining.also { draining = null } else null
          }
          done?.complete(Unit)
        }
      }
    }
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
      // The cached header identifies sparse collaboration calls. It is too short for a command title.
      val call = codexCall(id, if (type == ToolKind.EXECUTE) title else name, type?.name?.lowercase(), state, input, fresh = first)
      val route = tracker.note(call, inPrompt)
      if (route.commandId != null) {
        val (raw, content) = when (update) {
          is SessionUpdate.ToolCall -> update.rawOutput to update.content
          is SessionUpdate.ToolCallUpdate -> update.rawOutput to update.content
          else -> return route.consume
        }
        val code = exitCode(raw)
        val output = lateOutput(content)
        if (route.ends.isNotEmpty() || code != null || output != null) {
          deliver(CodexUpdate(route.ends, route.commandId, code, output, route.generation))
        }
      }
      else if (route.ends.isNotEmpty()) deliver(CodexUpdate(route.ends, generation = route.generation))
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
    // Reserve a place for each running task. One notification can end several children.
    val pending = synchronized(deliveries) { deliveries.sumOf { it.update.ends.size } }
    starts = tracker.finish(reason, capacity = DELIVERY_LIMIT - pending)
    if (starts.isNotEmpty()) pendingStarts = CompletableDeferred()
  }

  fun takeStarts() = starts.also { starts = emptyList() }

  /** ACP output replaces the previous text. Keep one pending update per running command, in wire order. */
  private fun deliver(update: CodexUpdate) {
    synchronized(deliveries) {
      val id = update.commandId
      val old = if (id == null) null else deliveries.lastOrNull {
        it.update.commandId == id && it.update.generation == update.generation && it.update.ends.isEmpty()
      }
      if (old != null) deliveries.remove(old)
      val merged = if (old == null) update else update.copy(
        output = update.output ?: old.update.output, exitCode = update.exitCode ?: old.update.exitCode,
      )
      // Only progress can use a place reserved for an end. Never evict an end.
      if (deliveries.size >= DELIVERY_LIMIT) {
        val progress = deliveries.indexOfFirst { it.update.ends.isEmpty() }
        if (progress >= 0) deliveries.removeAt(progress)
        else if (merged.ends.isEmpty()) return
      }
      if (draining == null) draining = CompletableDeferred()
      deliveries.addLast(Delivery(pendingStarts, merged))
    }
    available.trySend(Unit)
  }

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
    available.close()
  }
}

/** Read from the last block first. Never join all the blocks of a large output in memory. */
private fun lateOutput(content: List<ToolCallContent>?): String? {
  val parts = ArrayDeque<String>()
  var left = TAIL_MAX_BYTES + 1
  for (item in content.orEmpty().asReversed()) {
    val text = ((item as? ToolCallContent.Content)?.content as? ContentBlock.Text)?.text ?: continue
    parts.addFirst(text.takeLast(left))
    left -= text.length + 1
    if (left <= 0) break
  }
  if (parts.isEmpty()) return null
  return (commandTail(parts.joinToString("\n")) as? TailRead.Text)?.text.orEmpty()
}
