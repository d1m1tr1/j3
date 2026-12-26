package j3.agents.acp

import com.agentclientprotocol.rpc.JsonRpcErrorResponse
import com.agentclientprotocol.rpc.JsonRpcResponse
import com.agentclientprotocol.rpc.JsonRpcSuccessResponse
import com.agentclientprotocol.rpc.RequestId
import j3.agents.SteerOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The name that Antigravity gives of itself, and the first version that takes a second prompt in a turn. */
private const val ANTIGRAVITY = "Antigravity ACP Server"
private const val TAKES_SECOND_FROM = "1.5.0"

/** Whether the agent that calls itself [implementation], by name and version, is known to take a second prompt while one is open (#120). */
internal fun takesSecondPrompt(implementation: Pair<String, String>?): Boolean =
  implementation?.first == ANTIGRAVITY && (j3.agents.compareVersions(implementation.second, TAKES_SECOND_FROM) ?: -1) >= 0

/** The ids of the prompts that j3 writes itself start above this. The protocol library counts its own from 1. */
private const val OWN_IDS = 1_000_000_000

/** What [OpenPrompts.answered] returns for an incoming `session/prompt` response. */
internal sealed interface PromptReply {
  /** Final response closing the turn; handed to the protocol library. */
  data class Final(val response: JsonRpcResponse) : PromptReply
  /** Matched successful intermediate prompt response; swallowed so the turn goes on, and its prompt's tokens can be settled. */
  data class Settled(val result: JsonObject?) : PromptReply
  /** Unknown id or refused second prompt; swallowed without settling any prompt's tokens. */
  data object Ignored : PromptReply
}

/**
 * The prompts of one turn that the agent has not answered (#120). The protocol library knows the first one only, and its answer ends
 * the turn. So the answer to a prompt with another one open is kept from the library, and the last answer gets the id of the first.
 * Each call is made with the lock of the turn held.
 */
internal class OpenPrompts {
  private class Open(val id: RequestId, val taken: CompletableDeferred<SteerOutcome>?)

  private var first: RequestId? = null
  private val open = ArrayList<Open>()
  private var lastId = OWN_IDS

  /** The prompt with [id] opened the turn. */
  fun opened(id: RequestId) {
    over()
    first = id
    open += Open(id, null)
  }

  /** A new prompt for the open turn: its id, and what completes when it is known whether the agent took it. */
  fun add(): Pair<RequestId, CompletableDeferred<SteerOutcome>> {
    val prompt = Open(RequestId.create(++lastId), CompletableDeferred())
    open += prompt
    return prompt.id to prompt.taken!!
  }

  /** The prompt with [id] did not go to the agent. */
  fun notSent(id: RequestId) { open.removeAll { it.id == id } }

  /** Whether [id] is of a prompt that j3 wrote itself, also of a turn that is over. */
  fun isOwn(id: RequestId): Boolean = id is RequestId.IntId && id.value > OWN_IDS

  /**
   * Classifies [answer] for the open turn: [PromptReply.Final] when the turn ends, [PromptReply.Settled] only for a
   * matched successful intermediate prompt response, or [PromptReply.Ignored] for an unknown ID or a refused second prompt.
   */
  fun answered(answer: JsonRpcResponse, stopped: Boolean): PromptReply {
    val at = open.indexOfFirst { it.id == answer.id }
    if (at < 0) return PromptReply.Ignored
    val prompt = open.removeAt(at)
    val good = answer is JsonRpcSuccessResponse
    // A refused second prompt was not taken. Without another prompt, its failure is that of the turn.
    prompt.taken?.complete(if (good) SteerOutcome.INJECTED else if (open.isEmpty()) SteerOutcome.UNKNOWN else SteerOutcome.NO_RUNNING_TURN)
    val cancelled = good && ((answer.result as? JsonObject)?.get("stopReason") as? JsonPrimitive)?.contentOrNull == "cancelled"
    if (open.isNotEmpty() && !(stopped && cancelled)) {
      // The agent answers a prompt as it takes the next one.
      if (at == 0 && good) open.first().taken?.complete(SteerOutcome.INJECTED)
      return if (good) PromptReply.Settled(answer.result as? JsonObject) else PromptReply.Ignored
    }
    val id = first ?: return PromptReply.Ignored
    over()
    val final = when (answer) {
      is JsonRpcSuccessResponse -> answer.copy(id = id)
      is JsonRpcErrorResponse -> answer.copy(id = id)
    }
    return PromptReply.Final(final)
  }

  /** The turn is over, however it ended. What the agent did not say of a message stays not known. */
  fun over() {
    for (prompt in open) prompt.taken?.complete(SteerOutcome.UNKNOWN)
    open.clear()
    first = null
  }
}
