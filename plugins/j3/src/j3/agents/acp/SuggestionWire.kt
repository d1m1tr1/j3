package j3.agents.acp

import com.agentclientprotocol.rpc.JsonRpcMessage
import com.agentclientprotocol.rpc.JsonRpcNotification
import com.agentclientprotocol.rpc.JsonRpcRequest
import com.agentclientprotocol.rpc.TransportFrame
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The most entries of one update that are read, and the most characters of one: more than any suggestion can have. */
private const val ENTRIES_READ = 16
private const val TEXT_READ = 1_000

private const val UPDATE = "prompt_suggestions_update"
private val ACTIVITY = setOf("agent_message_chunk", "agent_thought_chunk", "tool_call", "tool_call_update", "plan")

/**
 * What an agent proposes as the next message, by the draft of the protocol for it. The protocol library knows neither the
 * capability nor the update, so both are handled here, on the frames. An update is no work of the agent: it does not
 * reach the turn that is open, and it opens none.
 */
internal class SuggestionWire {
  /** Whether the agent may be asked for them, looked at as its greeting goes: the user can say no while it starts. */
  @Volatile var wanted: () -> Boolean = { false }

  /** The greeting asked for them. */
  @Volatile var asks = false
    private set

  /** Counts the prompts: a list belongs to the reply of the one before it. */
  @Volatile private var prompts = 0

  /** What came while a prompt was open: it counts only when nothing of the agent comes after it. */
  private var held: List<String>? = null

  private val lists = Channel<j3.agents.Proposal>(Channel.CONFLATED)

  private fun tell(texts: List<String>) {
    val of = prompts
    lists.trySend(j3.agents.Proposal(texts) { prompts == of })
  }

  /** Each list that the agent proposed for the reply that is over, as it came: the texts of the entries that are text only. An empty one withdraws. */
  val news: Flow<j3.agents.Proposal> = lists.receiveAsFlow()

  /** [frame] as it goes to the agent: the greeting says that j3 shows suggestions. */
  fun outgoing(frame: TransportFrame): TransportFrame {
    if (frame !is TransportFrame.Single) return frame
    val message = frame.message as? JsonRpcRequest ?: return frame
    if (message.method.name != "initialize") return frame
    val params = message.params as? JsonObject ?: return frame
    if (!wanted()) return frame
    asks = true
    val told = params["clientCapabilities"] as? JsonObject ?: JsonObject(emptyMap())
    val session = told["session"] as? JsonObject ?: JsonObject(emptyMap())
    val capabilities = JsonObject(told + ("session" to JsonObject(session + ("promptSuggestions" to JsonObject(emptyMap())))))
    return TransportFrame.Single(message.copy(params = JsonObject(params + ("clientCapabilities" to capabilities))))
  }

  /** A prompt goes to the agent: what it proposed before is over. */
  @Synchronized
  fun prompted() {
    prompts++
    held = null
  }

  /** The prompt has its result. */
  @Synchronized
  fun answered() {
    held?.let(::tell)
    held = null
  }

  /** Whether [message], of the session [sessionId], was an update of the suggestions, which nobody else handles. [inPrompt]: a prompt has no result yet. */
  @Synchronized
  fun consumed(message: JsonRpcMessage, sessionId: String?, inPrompt: Boolean): Boolean {
    if (message !is JsonRpcNotification || message.method.name != "session/update") return false
    val params = message.params as? JsonObject ?: return false
    val update = params["update"] as? JsonObject ?: return false
    val kind = (update["sessionUpdate"] as? JsonPrimitive)?.contentOrNull
    val ours = sessionId != null && (params["sessionId"] as? JsonPrimitive)?.contentOrNull == sessionId
    if (kind != UPDATE) {
      if (ours && kind in ACTIVITY) held = null
      return false
    }
    if (!ours || !asks) return true
    // In another form than the draft has now: j3 shows nothing, and nothing else changes.
    val entries = update["suggestions"] as? JsonArray ?: return true
    val texts = entries.take(ENTRIES_READ).mapNotNull(::textOf)
    if (inPrompt) held = texts else tell(texts)
    return true
  }

  /** The words of an [entry] that has text alone; null for any other: with a picture or a file it is not the same message. */
  private fun textOf(entry: JsonElement): String? {
    val blocks = ((entry as? JsonObject)?.get("prompt") as? JsonArray)?.takeIf { it.isNotEmpty() } ?: return null
    val parts = blocks.map { block ->
      val of = block as? JsonObject ?: return null
      if ((of["type"] as? JsonPrimitive)?.contentOrNull != "text") return null
      (of["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    }
    return parts.joinToString("\n").takeIf { it.length <= TEXT_READ }
  }
}
