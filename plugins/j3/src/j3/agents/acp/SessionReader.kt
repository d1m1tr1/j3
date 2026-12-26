package j3.agents.acp

import com.agentclientprotocol.rpc.JsonRpcError
import com.agentclientprotocol.rpc.JsonRpcErrorCode
import com.agentclientprotocol.rpc.JsonRpcErrorResponse
import com.agentclientprotocol.rpc.JsonRpcMessage
import com.agentclientprotocol.rpc.JsonRpcNotification
import com.agentclientprotocol.rpc.JsonRpcRequest
import com.agentclientprotocol.rpc.JsonRpcResponse
import com.agentclientprotocol.rpc.JsonRpcSuccessResponse
import com.agentclientprotocol.rpc.MethodName
import com.agentclientprotocol.rpc.RequestId
import com.agentclientprotocol.rpc.TransportFrame
import com.agentclientprotocol.transport.Transport
import j3.agents.AgentEnd
import j3.agents.AgentLaunch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** One message of a session as the agent's own record has it. [id] is the agent's; null when it gave none. */
internal data class SaidMessage(val id: String?, val user: Boolean, val text: String)

/** How far a session was read: the agent's [cursor], and the id of the last message, for when the cursor is refused. */
internal data class ReadPlace(val cursor: String?, val lastId: String?)

/** What a read gave: the [messages] in their order, and the [place] from which the next read goes on. */
internal class SessionRead(val messages: List<SaidMessage>, val place: ReadPlace)

/**
 * What j3 says of itself in the greeting, so that an adapter refuses a session that another program has open: Claude's
 * lets a second writer in without it.
 */
internal val WRITER_GUARD: JsonObject = buildJsonObject {
  // The adapters' own key for it, sent to them and never shown.
  putJsonObject("jetbrains") {
    putJsonObject("air") {
      put("version", 1)
      putJsonArray("capabilities") { add("sessionWriterGuard") }
    }
  }
}

/** Whether an agent refused a session as [e] because another program has it open. */
internal fun heldElsewhere(e: Throwable): Boolean =
  text(((e as? com.agentclientprotocol.protocol.JsonRpcException)?.data as? JsonObject)?.get("reason")) == "thread_active_writer"

/**
 * What the reader says it can, always the same: a cursor holds only for a client that declares what the one before it
 * declared. The writer guard is of the reading too, as the trial of 26 December 2026 read with it.
 */
private val READ_CAPABILITIES: JsonElement = buildJsonObject {
  putJsonObject("session") { putJsonObject("cursors") {} }
  put("_meta", WRITER_GUARD)
}

private const val READ_LIMIT_MS = 60_000L
private val LOG: java.util.logging.Logger = java.util.logging.Logger.getLogger("j3.agents.acp")

/**
 * Reads the record of a session without opening it (#30): a connection of its own to the agent's adapter, which is
 * started for the read by [launch] and is stopped when [read] returns; one that outlives its stop is named in the log. It sends the greeting and `_session/read` and
 * nothing else, so it is no writer of the session and touches no connection of a thread.
 */
internal class SessionReader(private val limitMs: Long = READ_LIMIT_MS, private val launch: suspend () -> AgentLaunch) {
  /**
   * The messages of [sessionId], whose folder is [cwd]: all of them, or with [after] those that came after that place.
   * Subagents, tool calls, thoughts and usage are left out. Null when it could not be read whole; the reason is in the log.
   *
   * A refused cursor is no failure: the record is read from the start and cut after the last message of [after]. When
   * the record does not have that message, nobody can say what is new, and nothing is.
   */
  suspend fun read(sessionId: String, cwd: Path, after: ReadPlace? = null): SessionRead? {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var ended: CompletableFuture<AgentEnd>? = null
    return try {
      val read = withTimeoutOrNull(limitMs) {
        val start = launch()
        val transport = startAgentProcess(scope, start.command, cwd, start.env, { ended = it.ended }) {}
        Result.success(ReadTalk(transport).read(sessionId, cwd, after))
      }
      if (read == null) LOG.info("j3 session read: no answer in ${limitMs / 1000} s")
      read?.getOrNull()
    }
    catch (e: Exception) {
      // The caller's own cancel goes on. A cancellation of the closed connection is a failure of the read.
      currentCoroutineContext().ensureActive()
      LOG.info("j3 session read: ${(e as? ReadFailed)?.message ?: errorForLog(e)}")
      null
    }
    finally {
      scope.cancel()
      // The caller starts the agent's program next: the reader is gone by then.
      ended?.let { withContext(NonCancellable + Dispatchers.IO) { waitForEnd(it) } }
    }
  }

  private fun waitForEnd(ended: CompletableFuture<AgentEnd>) {
    try {
      val left = ended.get(STOP_LIMIT_MS, TimeUnit.MILLISECONDS).notEnded.filter { it.isAlive }
      if (left.isNotEmpty()) LOG.info("j3 session read: ${left.size} of the adapter's processes did not end")
    }
    catch (_: TimeoutException) {
      LOG.info("j3 session read: the adapter did not end in time")
    }
  }
}

/** A read that did not come to its end, for a reason that holds nothing of the conversation. */
private class ReadFailed(message: String) : IOException(message)

/** The dialogue of one read. */
private class ReadTalk(private val transport: Transport) {
  private val messages = Channel<JsonRpcMessage>(Channel.UNLIMITED)
  private var asked = 0

  init {
    // In the order of the wire: what is said of a session comes before the answer to its read. A line that is no message is passed over.
    transport.onFrame { frame ->
      when (frame) {
        is TransportFrame.Single -> messages.trySend(frame.message)
        is TransportFrame.Batch -> for (entry in frame.entries) if (entry is TransportFrame.Single) messages.trySend(entry.message)
        else -> {}
      }
    }
    transport.onClose { messages.close() }
  }

  suspend fun read(sessionId: String, cwd: Path, after: ReadPlace?): SessionRead? {
    transport.start()
    val greeting = ask("initialize", buildJsonObject {
      put("protocolVersion", 1)
      putJsonObject("clientInfo") {
        put("name", "j3")
        put("version", "1")
      }
      put("clientCapabilities", READ_CAPABILITIES)
    }) {}
    if (greeting !is JsonRpcSuccessResponse || !readsSessions(greeting.result)) throw ReadFailed("the agent does not read sessions")
    val cursor = after?.cursor
    if (cursor != null) {
      val said = SaidMessages(sessionId)
      when (val answer = askRead(sessionId, cwd, cursor, said)) {
        is JsonRpcSuccessResponse -> return SessionRead(said.messages(), ReadPlace(cursorOf(answer), said.lastId ?: after.lastId))
        is JsonRpcErrorResponse -> if (!isInvalidCursor(answer)) throw refusal(answer)
      }
      LOG.info("j3 session read: the cursor was refused, reading from the start")
    }
    val said = SaidMessages(sessionId)
    val answer = askRead(sessionId, cwd, null, said)
    if (answer is JsonRpcErrorResponse) throw refusal(answer)
    val place = ReadPlace(cursorOf(answer), said.lastId)
    if (after == null) return SessionRead(said.messages(), place)
    val fresh = after.lastId?.let(said::messagesAfter) ?: throw ReadFailed("the last known message is not in the record")
    return SessionRead(fresh, place)
  }

  private suspend fun askRead(sessionId: String, cwd: Path, cursor: String?, said: SaidMessages): JsonRpcResponse = ask("_session/read", buildJsonObject {
    put("sessionId", sessionId)
    put("cwd", cwd.toString())
    putJsonObject("replayFrom") {
      put("type", if (cursor == null) "start" else "cursor")
      if (cursor != null) put("cursorId", cursor)
    }
  }, said::take)

  /** Asks and waits for the answer. Each `session/update` until then goes to [heard]; what the agent asks is refused, as nobody sees a read. */
  private suspend fun ask(method: String, params: JsonObject, heard: (JsonObject) -> Unit): JsonRpcResponse {
    val own = RequestId.create(++asked)
    transport.send(TransportFrame.Single(JsonRpcRequest(own, MethodName(method), params)))
    for (message in messages) {
      when (message) {
        is JsonRpcNotification -> if (message.method.name == "session/update") (message.params as? JsonObject)?.let(heard)
        is JsonRpcRequest -> transport.send(TransportFrame.Single(JsonRpcErrorResponse(message.id, JsonRpcError(JsonRpcErrorCode.METHOD_NOT_FOUND.code, "Not while a session is read"))))
        is JsonRpcResponse -> if (message.id == own) return message
      }
    }
    throw ReadFailed("the adapter ended before it answered")
  }

  private fun refusal(answer: JsonRpcErrorResponse) = ReadFailed("refused (code ${answer.error.code})")

  private fun isInvalidCursor(answer: JsonRpcErrorResponse) = text((answer.error.data as? JsonObject)?.get("reason")) == "invalid_cursor"

  private fun cursorOf(answer: JsonRpcResponse): String? = text(((answer as? JsonRpcSuccessResponse)?.result as? JsonObject)?.get("cursorId"))

  private fun readsSessions(greeting: JsonElement): Boolean {
    val meta = (greeting as? JsonObject)?.get("_meta") as? JsonObject
    return ((meta?.get("sessionRead") as? JsonObject)?.get("supported") as? JsonPrimitive)?.booleanOrNull == true
  }
}

private fun text(value: JsonElement?): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.ifEmpty { null }

/** The messages of [sessionId], put together from the updates of a read. */
private class SaidMessages(private val sessionId: String) {
  private class Part(val id: String?, val user: Boolean, val text: StringBuilder = StringBuilder())

  private val parts = ArrayList<Part>()

  /** Something else stood between two parts of a message, as a tool call: they are two paragraphs. */
  private var apart = false

  /** The id of the last message that has one, also of a message without text. */
  val lastId: String? get() = parts.lastOrNull { it.id != null }?.id

  fun take(params: JsonObject) {
    if (text(params["sessionId"]) != sessionId) return
    val update = params["update"] as? JsonObject ?: return
    val user = when (text(update["sessionUpdate"])) {
      "user_message_chunk" -> true
      "agent_message_chunk" -> false
      // It marks a place and is nothing of the conversation.
      "cursor_update" -> return
      else -> {
        apart = true
        return
      }
    }
    // Of a subagent that has no session of its own in this record.
    if (claudeMeta(update["_meta"], "parentToolUseId") != null) return
    val id = text(update["messageId"])
    var part = parts.lastOrNull()
    if (part == null || part.id != id || part.user != user) part = Part(id, user).also(parts::add)
    else if (apart && part.text.isNotEmpty()) part.text.append("\n\n")
    apart = false
    val content = update["content"] as? JsonObject
    if (text(content?.get("type")) == "text") part.text.append(text(content?.get("text")).orEmpty())
  }

  fun messages(): List<SaidMessage> = shown(parts)

  /** What came after the message [id]; null when it is not here. */
  fun messagesAfter(id: String): List<SaidMessage>? = parts.indexOfLast { it.id == id }.takeIf { it >= 0 }?.let { shown(parts.drop(it + 1)) }

  private fun shown(parts: List<Part>) = parts.filter { it.text.isNotBlank() }.map { SaidMessage(it.id, it.user, it.text.toString()) }
}
