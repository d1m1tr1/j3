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
import j3.agents.CodexTool
import j3.agents.CodexToolResult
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

/** Output that comes in pieces is read at most this often: its end is cleaned and masked as a whole each time. */
private const val PIECES_MS = 250L

/** The commands whose pieces of output are kept. */
private const val PIECES_KEPT = 64

/** The output of one command that comes in pieces, each added to those before. Only its end is kept. */
private class Pieces {
  private val text = StringBuilder()

  @Synchronized
  fun add(piece: String) {
    text.append(piece)
    // Cut seldom, and by much: not at each piece.
    if (text.length > 4 * TAIL_MAX_BYTES) text.delete(0, text.length - TAIL_MAX_BYTES - 1)
  }

  fun tail(): String? = (commandTail(synchronized(this) { text.substring((text.length - TAIL_MAX_BYTES - 1).coerceAtLeast(0)) }) as? TailRead.Text)?.text
}

/** Read only tool notifications from this session. The SDK still receives all unrelated traffic. */
internal class CodexEvents {
  private val tracker = CodexBackground()
  /** Keep duplicate reports out of later prompts. After reuse a late result has no unique owner. */
  private class ClosedTool(var pending: CodexTool?, var reused: Boolean = false)
  private val closedTools = LinkedHashMap<String, ClosedTool>()
  private var missing = emptyList<CodexTool>()
  private var starts = emptyList<CodexStart>()
  private var pendingStarts: CompletableDeferred<Unit>? = null
  private data class Delivery(val ready: CompletableDeferred<Unit>?, val update: CodexUpdate, val pieces: Pieces? = null) {
    /** With the output as it is when it is read. */
    fun read(): CodexUpdate = if (pieces == null || update.output != null) update else update.copy(output = pieces.tail())
  }
  /** By the id of the call, the one that was used last at the end. A fresh call begins anew. */
  private val pieces = LinkedHashMap<String, Pieces>()
  private val deliveries = ArrayDeque<Delivery>()
  private val available = Channel<Unit>(Channel.CONFLATED)
  private var draining: CompletableDeferred<Unit>? = null

  /** No task runs, and no update waits for its reader or its rows. */
  val quiet: Boolean get() = tracker.nothingRuns && starts.isEmpty() && pendingStarts == null && synchronized(deliveries) { deliveries.isEmpty() && draining == null }

  suspend fun awaitUpdates() {
    synchronized(deliveries) { draining }?.await()
  }

  val updates = flow {
    var read = 0L
    for (signal in available) {
      while (true) {
        // Before it is taken: what comes meanwhile goes with it. An end waits for no more than this.
        if (synchronized(deliveries) { deliveries.firstOrNull() }?.let { it.pieces != null && it.update.ends.isEmpty() } == true) {
          kotlinx.coroutines.delay(PIECES_MS - (System.nanoTime() / 1_000_000 - read).coerceIn(0, PIECES_MS))
        }
        val delivery = synchronized(deliveries) { deliveries.removeFirstOrNull() } ?: break
        try {
          delivery.ready?.await()
          if (delivery.pieces != null) read = System.nanoTime() / 1_000_000
          emit(delivery.read())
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

  private val reader = CodexCallReader()

  fun note(update: SessionUpdate, inPrompt: Boolean): Boolean {
    val call = reader.readCall(update) ?: return false
    val closed = closedTools[call.id]
    if (closed != null) {
      if (call.fresh) {
        closed.reused = true
        closed.pending = null
      }
      else if (!closed.reused) {
        val pending = closed.pending
        if (pending != null && (call.status == ToolStatus.DONE || call.status == ToolStatus.FAILED)) {
          closed.pending = null
          deliver(CodexUpdate(emptyList(), toolResult = CodexToolResult(pending, call.status)))
        }
        return true
      }
    }
    val route = tracker.note(call, inPrompt)
    val meta = when (update) {
      is SessionUpdate.ToolCall -> update._meta
      is SessionUpdate.ToolCallUpdate -> update._meta
      else -> null
    }
    val piece = outputPiece(meta)
    if (call.fresh) pieces.remove(call.id)
    if (piece != null) {
      val all = pieces.remove(call.id) ?: Pieces()
      all.add(piece)
      pieces[call.id] = all
      if (pieces.size > PIECES_KEPT) pieces.remove(pieces.keys.first())
    }
    if (route.commandId != null) {
      val (raw, content) = when (update) {
        is SessionUpdate.ToolCall -> update.rawOutput to update.content
        is SessionUpdate.ToolCallUpdate -> update.rawOutput to update.content
        else -> return route.consume
      }
      val code = exitCode(raw) ?: terminalExit(meta)
      val output = lateOutput(content) ?: rawCommandTail(raw)
      if (route.ends.isNotEmpty() || code != null || output != null || piece != null) {
        deliver(CodexUpdate(route.ends, route.commandId, code, output, route.generation), if (output == null && (piece != null || route.ends.isNotEmpty())) pieces[call.id] else null)
      }
    }
    else {
      if (route.ends.isNotEmpty()) deliver(CodexUpdate(route.ends, generation = route.generation))
      // It ended in its turn: nobody asks for its output here.
      if (call.status == ToolStatus.DONE || call.status == ToolStatus.FAILED) pieces.remove(call.id)
    }
    return route.consume
  }

  /** The wire result can precede the SDK reader by several updates. Set ownership here. */
  fun result(message: JsonRpcResponse) {
    val result = (message as? JsonRpcSuccessResponse)?.result as? JsonObject ?: return
    val reason = (result["stopReason"] as? JsonPrimitive)?.content ?: return
    // Reserve a place for each running task. One notification can end several children.
    val pending = synchronized(deliveries) { deliveries.sumOf { it.update.ends.size } }
    missing = tracker.missingTools().mapNotNull { id ->
      val pending = if (closedTools.remove(id) == null) CodexTool(id) else null
      closedTools[id] = ClosedTool(pending)
      pending
    }
    while (closedTools.size > DELIVERY_LIMIT) closedTools.remove(closedTools.keys.first())
    starts = tracker.finish(reason, capacity = DELIVERY_LIMIT - pending)
    if (starts.isNotEmpty() || missing.isNotEmpty()) pendingStarts = CompletableDeferred()
  }

  fun takeMissingTools() = missing.also { missing = emptyList() }

  fun takeStarts() = starts.also { starts = emptyList() }

  /** ACP output replaces the previous text. Keep one pending update per running command, in wire order. */
  private fun deliver(update: CodexUpdate, pieces: Pieces? = null) {
    synchronized(deliveries) {
      val id = update.commandId
      val old = if (id == null) null else deliveries.lastOrNull {
        it.update.commandId == id && it.update.generation == update.generation && it.update.ends.isEmpty()
      }
      if (old != null) deliveries.remove(old)
      val merged = if (old == null) update else update.copy(
        output = update.output ?: old.update.output.takeIf { pieces == null }, exitCode = update.exitCode ?: old.update.exitCode,
      )
      // Only progress can use a place reserved for an end. Never evict an end.
      if (deliveries.size >= DELIVERY_LIMIT) {
        val progress = deliveries.indexOfFirst { it.update.ends.isEmpty() }
        if (progress >= 0) deliveries.removeAt(progress)
        else if (merged.ends.isEmpty()) return
      }
      if (draining == null) draining = CompletableDeferred()
      deliveries.addLast(Delivery(pendingStarts, merged, pieces ?: old?.pieces.takeIf { merged.output == null }))
    }
    available.trySend(Unit)
  }

  fun installed() {
    pendingStarts?.complete(Unit)
    pendingStarts = null
  }

  fun abortPending() {
    tracker.resetTurn()
    if (starts.isNotEmpty() || missing.isNotEmpty()) {
      missing = emptyList()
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

private fun JsonElement?.named(name: String): JsonObject? = (this as? JsonObject)?.get(name) as? JsonObject

/**
 * A piece of the output of a command in the [meta] of an update. The adapter sends it so to each client that names no other way,
 * as j3 does, also what a command printed that did not stream: then as one piece with its end.
 */
private fun outputPiece(meta: JsonElement?): String? =
  (meta.named("terminal_output_delta")?.get("data") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }

/** The exit code of a command that shows a terminal: it stands in the [meta], and not in the raw output. Null when it is not known. */
private fun terminalExit(meta: JsonElement?): Int? = exitCode(meta.named("terminal_exit"))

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

/** Some execution updates carry only raw output. Never display the whole payload or arbitrary metadata. */
private fun rawCommandTail(raw: JsonElement?): String? {
  val fields = raw as? JsonObject ?: return null
  fun text(name: String) = (fields[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
  val limit = TAIL_MAX_BYTES + 1
  val combined = text("aggregatedOutput") ?: text("aggregated_output") ?: text("output")
  val output = combined ?: listOfNotNull(text("stdout"), text("stderr")).takeIf { it.isNotEmpty() }
    ?.joinToString("\n") { it.takeLast(limit) } ?: return null
  return (commandTail(output) as? TailRead.Text)?.text.orEmpty()
}


/** Both commands and MCP calls use the execute kind. Only a command can outlive the prompt as a shell task. */
private fun isMcpCall(meta: JsonElement?, input: JsonElement?): Boolean {
  if ((meta as? JsonObject)?.get("is_mcp_tool_call") == JsonPrimitive(true)) return true
  val fields = input as? JsonObject ?: return false
  fun named(key: String): Boolean = (fields[key] as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true
  return "command" !in fields && "arguments" in fields && named("server") && named("tool")
}

private class CodexCallReader {
  /**
   * [mcp]: the call has the marker. One that comes with an update is kept only while the kind is not known, and not for an id
   * that was [reused]: then it can be of the older call.
   */
  private data class Header(val title: String?, val kind: ToolKind?, val mcp: Boolean, val reused: Boolean)
  private val headers = LinkedHashMap<String, Header>()

  /** An update can give the call's input without repeating its title or kind. */
  fun readCall(update: SessionUpdate): j3.threads.SeenCall? {
    fun read(
      id: String, title: String?, kind: ToolKind?, status: ToolCallStatus?, input: JsonElement?, meta: JsonElement?, first: Boolean,
    ): j3.threads.SeenCall {
      val before = if (first) null else headers[id]
      val name = title ?: before?.title
      val type = kind ?: before?.kind
      val marked = isMcpCall(meta, input)
      val reused = if (first) id in headers else before?.reused == true
      val mcp = if (first) marked else before != null && (before.mcp || marked && before.kind == null && !reused)
      if (id.length <= 256) {
        headers[id] = Header(name?.take(160), type, mcp, reused)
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
      return codexCall(id, if (type == ToolKind.EXECUTE) title else name, type?.name?.lowercase(), state, input, fresh = first)
        .copy(mcp = marked || mcp)
    }
    return when (update) {
      is SessionUpdate.ToolCall -> read(update.toolCallId.value, update.title, update.kind, update.status, update.rawInput, update._meta, true)
      is SessionUpdate.ToolCallUpdate -> read(update.toolCallId.value, update.title, update.kind, update.status, update.rawInput, update._meta, false)
      else -> null
    }
  }
}

/** The SDK reader may lag behind the wire result. Follow children in transcript order, without
 * promoting commands or holding up the connection's separate post-turn delivery queue. */
internal class PromptChildren {
  private val reader = CodexCallReader()
  private val tracker = CodexBackground()

  fun attach(update: SessionUpdate, events: List<j3.agents.AgentEvent>) {
    val call = reader.readCall(update) ?: return
    if (call.activity == null && call.collab == null) return
    val live = tracker.note(call, true).live ?: return
    when (val event = events.lastOrNull()) {
      is j3.agents.AgentEvent.ToolCallStarted -> event.liveChildren = live
      is j3.agents.AgentEvent.ToolCallUpdated -> event.liveChildren = live
      else -> Unit
    }
  }
}
