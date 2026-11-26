package j3.agents

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import java.nio.file.Path

/**
 * What an agent tells j3 during a turn, in j3's own terms. The rest of j3 depends on these types and on
 * [AgentConnection] only, so the protocol library behind them can change without touching threads or UI.
 */
sealed interface AgentEvent {
  data class MessageChunk(val text: String) : AgentEvent
  data class ThoughtChunk(val text: String) : AgentEvent
  data class PlanUpdated(val entries: List<PlanEntry>) : AgentEvent
  /** [paths] are the files the tool call names; empty when it names none. */
  data class ToolCallStarted(val id: String, val title: String, val kind: String, val paths: List<String> = emptyList()) : AgentEvent

  /** A null [status] or [title] means "unchanged". */
  data class ToolCallUpdated(
    val id: String, val status: ToolStatus?, val title: String?, val output: String?, val diff: FileDiff?,
    /** Files named by this update, added to the ones already known. */
    val paths: List<String> = emptyList(),
  ) : AgentEvent
  /**
   * [toolKind] and [paths] are what the request itself says it is about, which can differ from what the tool call said
   * when it was announced. Null and empty when the request does not say.
   */
  data class PermissionAsked(
    val requestId: String, val toolCallId: String, val title: String, val choices: List<PermissionChoice>,
    val toolKind: String? = null, val paths: List<String> = emptyList(),
  ) : AgentEvent

  /** [reason] is the protocol's stop reason in lower case: `end_turn`, `cancelled`, `max_tokens`, `refusal`. */
  /** The agent's own report of context use, cost and limits. Not part of the transcript. */
  data class Usage(val usage: j3.usage.ThreadUsage) : AgentEvent
  /** The commands the agent offers from now on, replacing any list sent before. Not part of the transcript. */
  data class CommandsAvailable(val commands: List<AgentCommand>) : AgentEvent
  data class TurnEnded(val reason: String) : AgentEvent
  data class Failed(val message: String) : AgentEvent
}

@Serializable
data class PlanEntry(val text: String, val done: Boolean)

enum class ToolStatus { PENDING, RUNNING, DONE, FAILED }

@Serializable
data class FileDiff(val path: String, val before: String?, val after: String)

/** [once] is false for an answer that also changes what the agent does from now on ("always allow"). */
@Serializable
data class PermissionChoice(val id: String, val label: String, val allows: Boolean, val once: Boolean = true)

data class ModelChoice(val id: String, val label: String)

/** A command of the agent's own, typed as `/name`. [hint] says what to type after it, when the agent says so. */
data class AgentCommand(val name: String, val description: String, val hint: String? = null)

/** [efforts] are the reasoning-effort levels the agent offers, in its own words; empty when it offers none. */
data class SessionInfo(
  val sessionId: String,
  val models: List<ModelChoice>,
  val currentModelId: String?,
  val efforts: List<ModelChoice> = emptyList(),
  val currentEffortId: String? = null,
  /** True when this is an earlier session picked up again, so the agent still has the conversation. */
  val resumed: Boolean = false,
)

/** One live conversation with one agent. Not thread-safe across turns: one [prompt] at a time. */
interface AgentConnection {
  /**
   * Starts the agent's session. With a [resumeSessionId] the agent is asked to pick that earlier session up again;
   * if it cannot, a new session is started instead and [SessionInfo.resumed] is false.
   *
   * [onStatus] may be called with a short line for the user when starting takes a while for a reason worth telling,
   * such as a first-time download.
   */
  suspend fun start(cwd: Path, resumeSessionId: String? = null, onStatus: (String) -> Unit = {}): SessionInfo

  /** The flow completes after [AgentEvent.TurnEnded] or [AgentEvent.Failed]. It never throws for agent or transport errors. */
  fun prompt(text: String): Flow<AgentEvent>

  /** Answers a [AgentEvent.PermissionAsked]. A null [choiceId] means the user dismissed it. */
  suspend fun answerPermission(requestId: String, choiceId: String?)
  suspend fun selectModel(modelId: String)

  suspend fun selectEffort(effortId: String)

  /** Switches the agent to one of its own modes. False when the agent has no such mode or refused the switch. */
  suspend fun selectMode(modeId: String): Boolean
  suspend fun cancel()
  fun close()
}
